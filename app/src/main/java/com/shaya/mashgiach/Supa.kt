package com.shaya.mashgiach

import android.content.Context
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder

/**
 * Reads the checklist items the same way the site does: from the site's own database
 * (its public key, which the site's pages carry) with the user's own sign-in from this app.
 * Read-only.
 */
object Supa {
    private const val DEFAULT_URL = "https://avgzxdfweopkmdldkivc.supabase.co"

    class Session(val token: String, val uid: String?, val expMs: Long)

    /** The site's sign-in cookie (sb-...-auth-token, possibly split in parts). */
    fun session(cookie: String): Session? {
        val parts = cookie.split(";").map { it.trim() }
            .filter { it.startsWith("sb-") && it.contains("-auth-token") && it.contains("=") }
            .sortedBy { it.substringBefore("=") }
        if (parts.isEmpty()) return null
        var raw = parts.joinToString("") { URLDecoder.decode(it.substringAfter("="), "UTF-8") }
        if (raw.startsWith("base64-")) {
            raw = try {
                String(Base64.decode(raw.removePrefix("base64-"), Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING))
            } catch (e: Exception) { return null }
        }
        return try {
            val o = JSONObject(raw)
            val tok = o.optString("access_token").ifBlank { return null }
            val exp = o.optLong("expires_at", 0) * 1000
            Session(tok, o.optJSONObject("user")?.optString("id"), exp)
        } catch (e: Exception) { null }
    }

    fun isFresh(s: Session?) = s != null && (s.expMs == 0L || s.expMs - System.currentTimeMillis() > 60_000)

    private fun httpGet(url: String, headers: Map<String, String>): Pair<Int, String> {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 10_000; c.readTimeout = 15_000
            for ((k, v) in headers) c.setRequestProperty(k, v)
            val code = c.responseCode
            val s = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to s
        } finally { c.disconnect() }
    }

    /** Finds the site's public database key in its own scripts once, then keeps it. */
    fun ensureKey(ctx: Context, cookie: String, ua: String): Boolean {
        val p = Store.prefs(ctx)
        if (p.getString("sb_key", null) != null) return true
        val h = mapOf("Cookie" to cookie, "User-Agent" to ua)
        val (_, html) = httpGet("${Store.BASE}/inspector", h)
        val srcs = Regex("src=\"(/_next/static/chunks/[^\"]+?\\.js[^\"]*)\"").findAll(html).map { it.groupValues[1] }.toList()
        var key: String? = null
        var url: String? = null
        for (s in srcs) {
            val js = try { httpGet(Store.BASE + s.replace("&amp;", "&"), mapOf("User-Agent" to ua)).second } catch (e: Exception) { continue }
            if (url == null) Regex("https://[a-z0-9]{20}\\.supabase\\.co").find(js)?.let { url = it.value }
            Regex("sb_publishable_[A-Za-z0-9_-]{10,}").find(js)?.let { key = it.value }
            if (key == null) for (m in Regex("eyJ[A-Za-z0-9_-]{10,}\\.eyJ[A-Za-z0-9_-]{20,}\\.[A-Za-z0-9_-]{20,}").findAll(js)) {
                val payload = try {
                    JSONObject(String(Base64.decode(m.value.split(".")[1], Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)))
                } catch (e: Exception) { null } ?: continue
                if (payload.optString("role") == "anon") {
                    key = m.value
                    if (url == null && payload.has("ref")) url = "https://${payload.getString("ref")}.supabase.co"
                    break
                }
            }
            if (key != null && url != null) break
        }
        if (key == null) return false
        p.edit().putString("sb_key", key).putString("sb_url", url ?: DEFAULT_URL).apply()
        return true
    }

    fun get(ctx: Context, session: Session, pathAndQuery: String): JSONArray? {
        val p = Store.prefs(ctx)
        val key = p.getString("sb_key", null) ?: return null
        val base = p.getString("sb_url", DEFAULT_URL)!!
        val (code, body) = httpGet(
            "$base/rest/v1/$pathAndQuery",
            mapOf("apikey" to key, "Authorization" to "Bearer ${session.token}", "Accept" to "application/json")
        )
        if (code >= 400) return null
        return try { JSONArray(body) } catch (e: Exception) { null }
    }
}
