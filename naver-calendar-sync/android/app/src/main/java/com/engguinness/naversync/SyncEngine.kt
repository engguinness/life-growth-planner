package com.engguinness.naversync

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeFormatterBuilder

data class DeviceCalendar(val id: Long, val name: String, val account: String)

/** 저장된 설정 (앱 전용 저장소에만 보관) */
class Prefs(context: Context) {
    private val sp = context.getSharedPreferences("naver_sync", Context.MODE_PRIVATE)

    var naverId: String
        get() = sp.getString("naver_id", "").orEmpty()
        set(v) = sp.edit().putString("naver_id", v).apply()
    var naverPassword: String
        get() = sp.getString("naver_pw", "").orEmpty()
        set(v) = sp.edit().putString("naver_pw", v).apply()
    var targetCalendarId: Long
        get() = sp.getLong("target_cal", -1L)
        set(v) = sp.edit().putLong("target_cal", v).apply()
    var autoSync: Boolean
        get() = sp.getBoolean("auto_sync", false)
        set(v) = sp.edit().putBoolean("auto_sync", v).apply()
    var lastLog: String
        get() = sp.getString("last_log", "").orEmpty()
        set(v) = sp.edit().putString("last_log", v).apply()

    var naverCalendars: List<NaverCalendar>
        get() {
            val arr = JSONArray(sp.getString("naver_cals", "[]"))
            return (0 until arr.length()).map { arr.getJSONObject(it).let { o -> NaverCalendar(o.getString("n"), o.getString("u")) } }
        }
        set(v) = sp.edit().putString("naver_cals", JSONArray(v.map { JSONObject().put("n", it.name).put("u", it.url) }).toString()).apply()

    /** 동기화에서 뺄 네이버 캘린더 URL (기본은 전부 동기화) */
    var excludedUrls: Set<String>
        get() = sp.getStringSet("excluded", emptySet()) ?: emptySet()
        set(v) = sp.edit().putStringSet("excluded", v).apply()

    fun mapping(calId: Long): JSONObject = JSONObject(sp.getString("map_$calId", "{}"))
    fun saveMapping(calId: Long, m: JSONObject) = sp.edit().putString("map_$calId", m.toString()).apply()
}

class SyncEngine(private val context: Context) {
    private val prefs = Prefs(context)
    private val resolver = context.contentResolver

    companion object {
        private val EXDATE_FMT: DateTimeFormatter =
            DateTimeFormatterBuilder().appendPattern("yyyyMMdd'T'HHmmss'Z'").toFormatter().withZone(ZoneOffset.UTC)
        private const val DAY_MS = 86_400_000L
        const val DAYS_BACK = 60L
        const val DAYS_AHEAD = 365L

        fun hasCalendarPermission(context: Context) =
            context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
                context.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
    }

    /** 폰에 등록된 캘린더 중 일정을 쓸 수 있는 것 (구글 계정 캘린더 포함) */
    fun writableCalendars(): List<DeviceCalendar> {
        val out = mutableListOf<DeviceCalendar>()
        resolver.query(
            Calendars.CONTENT_URI,
            arrayOf(Calendars._ID, Calendars.CALENDAR_DISPLAY_NAME, Calendars.ACCOUNT_NAME, Calendars.CALENDAR_ACCESS_LEVEL),
            null, null, Calendars.ACCOUNT_NAME + ", " + Calendars.CALENDAR_DISPLAY_NAME,
        )?.use { c ->
            while (c.moveToNext()) {
                if (c.getInt(3) >= Calendars.CAL_ACCESS_CONTRIBUTOR) {
                    out += DeviceCalendar(c.getLong(0), c.getString(1) ?: "(이름 없음)", c.getString(2) ?: "")
                }
            }
        }
        return out
    }

    fun loadNaverCalendars(): List<NaverCalendar> {
        val cals = CalDav(prefs.naverId, prefs.naverPassword).calendars()
        prefs.naverCalendars = cals
        return cals
    }

    private data class Wanted(val values: ContentValues, val hash: String, val start: Long, val title: String)

    private fun toValues(ev: VEvent, calId: Long, exdates: List<ICalTime>, forceSingle: Boolean): ContentValues {
        val v = ContentValues()
        v.put(Events.CALENDAR_ID, calId)
        v.put(Events.TITLE, ev.summary.ifEmpty { "(제목 없음)" })
        v.put(Events.DESCRIPTION, ev.description)
        v.put(Events.EVENT_LOCATION, ev.location)
        v.put(Events.DTSTART, ev.start.millis)
        v.put(Events.ALL_DAY, if (ev.start.allDay) 1 else 0)
        v.put(Events.EVENT_TIMEZONE, if (ev.start.allDay) "UTC" else "Asia/Seoul")

        var lengthMs = when {
            ev.end != null -> ev.end.millis - ev.start.millis
            ev.durationSec != null -> ev.durationSec * 1000
            ev.start.allDay -> DAY_MS
            else -> 0L
        }
        if (ev.start.allDay && lengthMs < DAY_MS) lengthMs = DAY_MS
        if (lengthMs < 0) lengthMs = 0

        val rrule = if (forceSingle) null else ev.rrule
        if (rrule != null) {
            v.put(Events.RRULE, rrule)
            v.put(Events.DURATION, if (ev.start.allDay) "P${lengthMs / DAY_MS}D" else "P${lengthMs / 1000}S")
            v.putNull(Events.DTEND)
            val ex = exdates.map { EXDATE_FMT.format(Instant.ofEpochMilli(it.millis)) }.distinct()
            if (ex.isNotEmpty()) v.put(Events.EXDATE, ex.joinToString(",")) else v.putNull(Events.EXDATE)
        } else {
            v.put(Events.DTEND, ev.start.millis + lengthMs)
            v.putNull(Events.RRULE)
            v.putNull(Events.DURATION)
            v.putNull(Events.EXDATE)
        }
        return v
    }

    private fun hashOf(v: ContentValues): String =
        v.keySet().filter { it != Events.CALENDAR_ID }.sorted().joinToString("\u0001") { "$it=${v.get(it)}" }.hashCode().toString()

    /** 한 번 동기화. 진행 상황은 log 로 전달, 마지막 요약 문자열 반환 */
    fun run(log: (String) -> Unit): String {
        if (!hasCalendarPermission(context)) throw Exception("캘린더 권한이 없습니다. 앱에서 권한을 허용해 주세요.")
        if (prefs.naverId.isBlank() || prefs.naverPassword.isBlank()) throw Exception("네이버 아이디와 앱 비밀번호를 먼저 저장하세요.")
        val calId = prefs.targetCalendarId
        if (calId < 0 || writableCalendars().none { it.id == calId }) throw Exception("일정을 넣을 구글 캘린더를 선택하세요.")

        val dav = CalDav(prefs.naverId, prefs.naverPassword)
        log("네이버 캘린더 접속 중…")
        val all = dav.calendars()
        prefs.naverCalendars = all
        val excluded = prefs.excludedUrls
        val targets = all.filter { it.url !in excluded }
        if (targets.isEmpty()) throw Exception("동기화할 네이버 캘린더가 선택되지 않았습니다.")

        val now = System.currentTimeMillis()
        val from = now - DAYS_BACK * DAY_MS
        val to = now + DAYS_AHEAD * DAY_MS

        val wanted = linkedMapOf<String, Wanted>()
        for (cal in targets) {
            val raw = dav.events(cal.url, from, to) { log("  [${cal.name}] $it") }
            val events = raw.flatMap { ICal.parse(it) }
                .filter { it.rrule != null || (it.end?.millis ?: it.start.millis) >= from && it.start.millis <= to }
            val byUid = events.groupBy { it.uid }
            var count = 0
            for ((uid, group) in byUid) {
                val master = group.firstOrNull { it.recurrenceId == null }
                val overrides = group.filter { it.recurrenceId != null }
                if (master != null && master.status != "CANCELLED") {
                    val ex = master.exdates + overrides.mapNotNull { it.recurrenceId }
                    val v = toValues(master, calId, ex, forceSingle = false)
                    wanted["${cal.url}|$uid"] = Wanted(v, hashOf(v), master.start.millis, master.summary)
                    count++
                }
                for (o in overrides) {
                    if (o.status == "CANCELLED") continue
                    val v = toValues(o, calId, emptyList(), forceSingle = true)
                    wanted["${cal.url}|$uid|${o.recurrenceId!!.millis}"] = Wanted(v, hashOf(v), o.start.millis, o.summary)
                    count++
                }
            }
            log("[${cal.name}] 일정 ${count}건 읽음 (원본 ${raw.size}개)")
        }

        val map = prefs.mapping(calId)
        var created = 0; var updated = 0; var deleted = 0; var same = 0

        for ((key, w) in wanted) {
            val old = map.optJSONObject(key)
            if (old != null && old.optString("h") == w.hash) { same++; continue }
            var id = old?.optLong("id", -1L) ?: -1L
            val rows = if (id > 0) resolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, id), w.values, null, null) else 0
            if (rows > 0) {
                updated++; log("~ 수정: ${w.title}")
            } else {
                id = resolver.insert(Events.CONTENT_URI, w.values)?.let { ContentUris.parseId(it) } ?: -1L
                if (id < 0) { log("! 추가 실패: ${w.title}"); continue }
                created++; log("+ 추가: ${w.title}")
            }
            map.put(key, JSONObject().put("id", id).put("h", w.hash).put("s", w.start))
        }

        val stale = map.keys().asSequence().toList().filter { it !in wanted }
        for (key in stale) {
            val old = map.getJSONObject(key)
            // 동기화 기간보다 오래된 일정은 지우지 않고 그대로 둠
            if (old.optLong("s") < from) continue
            resolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, old.getLong("id")), null, null)
            map.remove(key)
            deleted++; log("- 삭제")
        }
        prefs.saveMapping(calId, map)

        return "동기화 완료: 추가 $created · 수정 $updated · 삭제 $deleted · 변경없음 $same"
    }
}
