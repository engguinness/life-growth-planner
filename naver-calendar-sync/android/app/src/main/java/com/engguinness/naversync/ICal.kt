package com.engguinness.naversync

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/** iCalendar 시각. millis 는 UTC 기준, 종일 일정은 해당 날짜 UTC 자정. */
data class ICalTime(val allDay: Boolean, val millis: Long)

data class VEvent(
    val uid: String,
    val summary: String,
    val description: String,
    val location: String,
    val status: String,
    val start: ICalTime,
    val end: ICalTime?,
    val durationSec: Long?,
    val rrule: String?,
    val exdates: List<ICalTime>,
    val recurrenceId: ICalTime?,
)

/** 네이버 CalDAV 응답을 읽기 위한 최소 iCalendar 파서. */
object ICal {
    private val KST: ZoneId = ZoneId.of("Asia/Seoul")
    private val DATE = DateTimeFormatter.BASIC_ISO_DATE
    private val DATETIME = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss")

    private data class Prop(val name: String, val params: Map<String, String>, val value: String)

    fun parse(text: String): List<VEvent> {
        val out = mutableListOf<VEvent>()
        var props: MutableList<Prop>? = null
        var nested = 0
        for (line in unfold(text)) {
            if (line.isBlank()) continue
            val upper = line.uppercase()
            when {
                upper == "BEGIN:VEVENT" && props == null -> { props = mutableListOf(); nested = 0 }
                props == null -> Unit
                upper.startsWith("BEGIN:") -> nested++
                upper.startsWith("END:") -> {
                    if (nested == 0 && upper == "END:VEVENT") {
                        build(props)?.let { out += it }
                        props = null
                    } else nested--
                }
                nested == 0 -> parseProp(line)?.let { props.add(it) }
            }
        }
        return out
    }

    private fun unfold(text: String): List<String> {
        val result = mutableListOf<String>()
        for (raw in text.replace("\r\n", "\n").replace("\r", "\n").split("\n")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && result.isNotEmpty()) {
                result[result.size - 1] = result.last() + raw.substring(1)
            } else result += raw
        }
        return result
    }

    private fun parseProp(line: String): Prop? {
        var inQuote = false
        var colon = -1
        for ((i, c) in line.withIndex()) {
            if (c == '"') inQuote = !inQuote
            if (c == ':' && !inQuote) { colon = i; break }
        }
        if (colon < 0) return null
        val head = line.substring(0, colon)
        val value = line.substring(colon + 1)
        val parts = splitOutsideQuotes(head, ';')
        val params = mutableMapOf<String, String>()
        for (p in parts.drop(1)) {
            val eq = p.indexOf('=')
            if (eq > 0) params[p.substring(0, eq).uppercase()] = p.substring(eq + 1).trim('"')
        }
        return Prop(parts[0].uppercase(), params, value)
    }

    private fun splitOutsideQuotes(s: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val sb = StringBuilder()
        var inQuote = false
        for (c in s) {
            if (c == '"') inQuote = !inQuote
            if (c == sep && !inQuote) { out += sb.toString(); sb.clear() } else sb.append(c)
        }
        out += sb.toString()
        return out
    }

    private fun unescape(v: String): String =
        v.replace("\\n", "\n").replace("\\N", "\n").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

    private fun zone(tzid: String?): ZoneId =
        try { if (tzid.isNullOrBlank()) KST else ZoneId.of(tzid) } catch (e: Exception) { KST }

    private fun time(value: String, params: Map<String, String>): ICalTime? = try {
        val v = value.trim()
        if (params["VALUE"]?.uppercase() == "DATE" || v.length == 8) {
            ICalTime(true, LocalDate.parse(v.take(8), DATE).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        } else if (v.endsWith("Z")) {
            ICalTime(false, LocalDateTime.parse(v.dropLast(1), DATETIME).toInstant(ZoneOffset.UTC).toEpochMilli())
        } else {
            ICalTime(false, LocalDateTime.parse(v.take(15), DATETIME).atZone(zone(params["TZID"])).toInstant().toEpochMilli())
        }
    } catch (e: Exception) { null }

    /** RFC 5545 DURATION → 초 */
    private fun durationSec(v: String): Long? {
        val m = Regex("""([+-])?P(?:(\d+)W)?(?:(\d+)D)?(?:T(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?)?""").matchEntire(v.trim()) ?: return null
        fun g(i: Int) = m.groupValues[i].toLongOrNull() ?: 0L
        val total = g(2) * 604800 + g(3) * 86400 + g(4) * 3600 + g(5) * 60 + g(6)
        return if (m.groupValues[1] == "-") -total else total
    }

    private fun build(props: List<Prop>): VEvent? {
        fun first(name: String) = props.firstOrNull { it.name == name }
        val startProp = first("DTSTART") ?: return null
        val start = time(startProp.value, startProp.params) ?: return null
        val end = first("DTEND")?.let { time(it.value, it.params) }
        val exdates = props.filter { it.name == "EXDATE" }.flatMap { p ->
            p.value.split(",").mapNotNull { time(it, p.params) }
        }
        return VEvent(
            uid = first("UID")?.value?.trim().orEmpty(),
            summary = unescape(first("SUMMARY")?.value.orEmpty()).trim(),
            description = unescape(first("DESCRIPTION")?.value.orEmpty()).trim(),
            location = unescape(first("LOCATION")?.value.orEmpty()).trim(),
            status = first("STATUS")?.value?.trim()?.uppercase().orEmpty(),
            start = start,
            end = end,
            durationSec = first("DURATION")?.let { durationSec(it.value) },
            rrule = first("RRULE")?.value?.trim()?.takeIf { it.isNotEmpty() },
            exdates = exdates,
            recurrenceId = first("RECURRENCE-ID")?.let { time(it.value, it.params) },
        )
    }
}
