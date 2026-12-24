package com.shaya.mashgiach

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Both the scan service and the manual correction dialog use the site's session. */
internal object ScanApi {
    val zone: ZoneId = ZoneId.of("Asia/Bangkok")
    private val exitFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm", Locale.ROOT)

    class Result(val code: Int, val json: JSONObject?, val auth: Boolean) {
        val correctionAccepted: Boolean
            get() = code == 204 || (code in 200..299 && json != null &&
                json.isNull("error") && json.optBoolean("success", true))
    }

    fun correctionBody(id: String, exit: LocalDateTime): JSONObject =
        JSONObject()
            .put("location_id", id)
            .put("correction_type", "missed_checkout")
            .put("est_entry", JSONObject.NULL)
            .put("est_exit", exit.format(exitFormat))
            .put("note", JSONObject.NULL)

    /** A correction goes to the manager. It has no device position or GPS accuracy. */
    fun correctExit(c: Context, place: Store.Place, exit: LocalDateTime, cookie: String, ua: String): Result? {
        val result = try {
            post(correctionBody(place.id, exit), cookie, ua, "${Store.BASE}/api/inspector/scan-correction")
        } catch (e: IOException) { return null }
        // Don't close a newer visit that arrived while this request was in flight.
        val latest = Store.place(c, place.id)
        if (result.correctionAccepted && latest != null && latest.lastAt == place.lastAt &&
            latest.lastType == place.lastType) {
            Store.markVisit(c, place.id, "exit")
            Geo.unwatch(c, place.id)
            AutoExit.disarm(c, place.id)
        }
        return result
    }

    fun post(body: JSONObject, cookie: String, ua: String, url: String = Store.SCAN_URL): Result {
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.requestMethod = "POST"
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Origin", Store.BASE)
            conn.setRequestProperty("Referer", "${Store.BASE}/inspector")
            conn.setRequestProperty("User-Agent", ua)
            if (cookie.isNotEmpty()) conn.setRequestProperty("Cookie", cookie)
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            saveCookies(conn.headerFields["Set-Cookie"] ?: conn.headerFields["set-cookie"])
            val stream = if (code < 400) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() } ?: ""
            val json = try { JSONObject(text) } catch (e: Exception) { null }
            val auth = code in 300..399 || code == 401 || (json == null && code in 400..499)
            return Result(code, json, auth)
        } finally {
            conn.disconnect()
        }
    }

    private fun saveCookies(list: List<String>?) {
        if (list.isNullOrEmpty()) return
        Handler(Looper.getMainLooper()).post {
            val cm = CookieManager.getInstance()
            for (c in list) cm.setCookie(Store.BASE, c)
            cm.flush()
        }
    }
}
