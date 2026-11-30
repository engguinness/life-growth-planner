package com.engguinness.naversync

import android.util.Xml
import okhttp3.Credentials
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.xmlpull.v1.XmlPullParser
import java.io.StringReader
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class NaverAuthException : Exception("네이버 로그인 실패: 아이디 또는 앱 비밀번호를 확인하세요")

data class NaverCalendar(val name: String, val url: String)

/** 네이버 캘린더 CalDAV 읽기 전용 클라이언트 */
class CalDav(user: String, password: String) {
    private val base = "https://caldav.calendar.naver.com/"
    private val auth = Credentials.basic(user, password)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()
    private val xml = "application/xml; charset=utf-8".toMediaType()

    private class Response(val href: String) {
        val props = mutableMapOf<String, String>()
        var isCalendar = false
        val data = StringBuilder()
    }

    private fun send(method: String, url: String, depth: String, body: String): String {
        val req = Request.Builder().url(url)
            .header("Authorization", auth)
            .header("Depth", depth)
            .method(method, body.toRequestBody(xml))
            .build()
        client.newCall(req).execute().use { resp ->
            if (resp.code == 401 || resp.code == 403) throw NaverAuthException()
            if (resp.code !in 200..299) throw Exception("네이버 서버 응답 오류 (${resp.code})")
            return resp.body?.string().orEmpty()
        }
    }

    private fun resolve(href: String, against: String): String = against.toHttpUrl().resolve(href).toString()

    private fun parse(text: String): List<Response> {
        val out = mutableListOf<Response>()
        val parser = Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
        parser.setInput(StringReader(text))
        val stack = ArrayList<String>()
        var current: Response? = null
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> {
                    val name = parser.name
                    if (name == "response") current = Response("")
                    if (name == "calendar" && stack.lastOrNull() == "resourcetype") current?.isCalendar = true
                    stack += name
                }
                XmlPullParser.TEXT -> {
                    val r = current
                    val top = stack.lastOrNull()
                    if (r != null && top != null) {
                        val parent = stack.getOrNull(stack.size - 2)
                        when {
                            top == "href" && parent == "response" -> r.props["@href"] = (r.props["@href"] ?: "") + parser.text.trim()
                            top == "href" && parent != null -> r.props[parent] = (r.props[parent] ?: "") + parser.text.trim()
                            top == "calendar-data" -> r.data.append(parser.text)
                            else -> r.props[top] = (r.props[top] ?: "") + parser.text
                        }
                    }
                }
                XmlPullParser.END_TAG -> {
                    if (parser.name == "response" && current != null) { out += current; current = null }
                    if (stack.isNotEmpty()) stack.removeAt(stack.size - 1)
                }
            }
            event = parser.next()
        }
        return out
    }

    private fun findHref(url: String, prop: String, key: String): String? {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav"><d:prop>$prop</d:prop></d:propfind>"""
        val href = parse(send("PROPFIND", url, "0", body)).firstNotNullOfOrNull { it.props[key]?.takeIf(String::isNotBlank) }
        return href?.let { resolve(it, url) }
    }

    fun calendars(): List<NaverCalendar> {
        val principal = findHref(base, "<d:current-user-principal/>", "current-user-principal") ?: base
        val home = findHref(principal, "<c:calendar-home-set/>", "calendar-home-set") ?: principal
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <d:propfind xmlns:d="DAV:"><d:prop><d:displayname/><d:resourcetype/></d:prop></d:propfind>"""
        return parse(send("PROPFIND", home, "1", body))
            .filter { it.isCalendar }
            .map {
                val url = resolve(it.props["@href"].orEmpty(), home)
                NaverCalendar(it.props["displayname"]?.trim().takeUnless { n -> n.isNullOrEmpty() } ?: url, url)
            }
    }

    private val stamp = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

    /** 기간에 걸친 일정(반복 일정 포함)의 iCalendar 원문 목록 */
    fun events(calendarUrl: String, fromMillis: Long, toMillis: Long): List<String> {
        val body = """<?xml version="1.0" encoding="utf-8"?>
            <c:calendar-query xmlns:d="DAV:" xmlns:c="urn:ietf:params:xml:ns:caldav">
              <d:prop><c:calendar-data/></d:prop>
              <c:filter><c:comp-filter name="VCALENDAR"><c:comp-filter name="VEVENT">
                <c:time-range start="${stamp.format(Instant.ofEpochMilli(fromMillis))}" end="${stamp.format(Instant.ofEpochMilli(toMillis))}"/>
              </c:comp-filter></c:comp-filter></c:filter>
            </c:calendar-query>"""
        return parse(send("REPORT", calendarUrl, "1", body)).map { it.data.toString() }.filter { it.isNotBlank() }
    }
}
