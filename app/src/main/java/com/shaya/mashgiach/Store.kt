package com.shaya.mashgiach

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.time.OffsetDateTime

/** Local cache of the inspector's places, kept from the site's own snapshot. */
object Store {
    const val BASE = "https://mashgiach.tkpapps.com"
    const val SCAN_URL = "$BASE/api/inspector/scan"
    private const val PAIRING_MS = 12L * 60 * 60 * 1000 // same 12h window the site uses

    data class Place(
        val id: String,
        val idRaw: Any,
        val name: String,
        val city: String?,
        val lat: Double?,
        val lng: Double?,
        val lastType: String?,
        val lastAt: String?,
        val lastAutoClosed: Boolean,
    ) {
        /** Same rule as the site: an entry, not auto-closed, under 12 hours old. */
        fun isInside(now: Long = System.currentTimeMillis()): Boolean {
            if (lastType != "entry" || lastAutoClosed || lastAt == null) return false
            val t = parseTime(lastAt) ?: return false
            return now - t <= PAIRING_MS
        }

        fun nextAction(): String = if (isInside()) "exit" else "entry"
    }

    fun prefs(c: Context): SharedPreferences =
        c.getSharedPreferences("mq", Context.MODE_PRIVATE)

    fun parseTime(s: String): Long? = try {
        OffsetDateTime.parse(s).toInstant().toEpochMilli()
    } catch (e: Exception) {
        try { java.time.Instant.parse(s).toEpochMilli() } catch (e2: Exception) { null }
    }

    fun hasPlaces(c: Context) = prefs(c).getString("snapshot", null) != null

    fun inspectorName(c: Context): String? =
        prefs(c).getString("snapshot", null)?.let {
            try { JSONObject(it).optString("name").ifBlank { null } } catch (e: Exception) { null }
        }

    /** Save the snapshot the site wrote, keeping any newer visit we recorded ourselves. */
    fun saveSnapshot(c: Context, json: String) {
        val fresh = JSONObject(json)
        val marks = localMarks(c)
        val locs = fresh.optJSONArray("locations") ?: JSONArray()
        for (i in 0 until locs.length()) {
            val o = locs.getJSONObject(i)
            val id = o.opt("id")?.toString() ?: continue
            val mark = marks.optJSONObject(id) ?: continue
            val snapAt = o.optJSONObject("lastVisit")?.optString("created_at")?.let { parseTime(it) } ?: 0L
            val markAt = parseTime(mark.optString("created_at")) ?: 0L
            if (markAt > snapAt) o.put("lastVisit", mark)
        }
        prefs(c).edit().putString("snapshot", fresh.toString())
            .putLong("synced_at", System.currentTimeMillis()).apply()
    }

    private fun localMarks(c: Context): JSONObject =
        try { JSONObject(prefs(c).getString("marks", "{}")!!) } catch (e: Exception) { JSONObject() }

    /** After the server confirms, remember the visit so the next tap toggles. */
    fun markVisit(c: Context, id: String, type: String) {
        val now = OffsetDateTime.now().toString()
        val visit = JSONObject().put("action_type", type).put("created_at", now)
        val marks = localMarks(c).put(id, visit)
        val e = prefs(c).edit().putString("marks", marks.toString())
        prefs(c).getString("snapshot", null)?.let { s ->
            val snap = JSONObject(s)
            val locs = snap.optJSONArray("locations")
            if (locs != null) for (i in 0 until locs.length()) {
                val o = locs.getJSONObject(i)
                if (o.opt("id")?.toString() == id) o.put("lastVisit", visit)
            }
            e.putString("snapshot", snap.toString())
        }
        e.apply()
    }

    fun places(c: Context): List<Place> {
        val s = prefs(c).getString("snapshot", null) ?: return emptyList()
        val locs = try { JSONObject(s).optJSONArray("locations") } catch (e: Exception) { null }
            ?: return emptyList()
        val out = ArrayList<Place>()
        for (i in 0 until locs.length()) {
            val o = locs.optJSONObject(i) ?: continue
            val status = o.optString("status", "active")
            if (status.isNotEmpty() && status != "active") continue
            val idRaw = o.opt("id") ?: continue
            val lv = o.optJSONObject("lastVisit")
            out.add(
                Place(
                    id = idRaw.toString(),
                    idRaw = idRaw,
                    name = o.optString("name", "?"),
                    city = o.optString("city").ifBlank { null },
                    lat = num(o, "lat"),
                    lng = num(o, "lng"),
                    lastType = lv?.optString("action_type")?.ifBlank { null },
                    lastAt = lv?.optString("created_at")?.ifBlank { null },
                    lastAutoClosed = lv != null && !lv.isNull("auto_closed_at") && lv.has("auto_closed_at"),
                )
            )
        }
        return out
    }

    fun place(c: Context, id: String) = places(c).firstOrNull { it.id == id }

    // ---- places he chose to hide from the quick list (Chabad places hidden by default) ----
    private fun idSet(c: Context, key: String): MutableSet<String> =
        HashSet(prefs(c).getStringSet(key, emptySet()) ?: emptySet())

    private fun hiddenByDefault(name: String): Boolean {
        val n = name.replace("\"", "").replace("״", "").replace("'", "")
        return n.contains("חבד") || n.contains("chabad", ignoreCase = true)
    }

    /** Chabad places never show anywhere in this app (his choice). */
    fun isChabad(p: Place) = hiddenByDefault(p.name)

    fun isHidden(c: Context, p: Place): Boolean = isChabad(p) || idSet(c, "hidden").contains(p.id)

    fun visiblePlaces(c: Context): List<Place> = places(c).filter { !isHidden(c, it) }

    /** Places he hid himself and can bring back (never the Chabad ones). */
    fun hiddenPlaces(c: Context): List<Place> = places(c).filter { !isChabad(it) && idSet(c, "hidden").contains(it.id) }

    fun setHidden(c: Context, id: String, hidden: Boolean) {
        val h = idSet(c, "hidden"); val sh = idSet(c, "shown")
        if (hidden) { h.add(id); sh.remove(id) } else { h.remove(id); sh.add(id) }
        prefs(c).edit().putStringSet("hidden", h).putStringSet("shown", sh).apply()
    }

    private fun num(o: JSONObject, k: String): Double? {
        if (!o.has(k) || o.isNull(k)) return null
        val v = o.opt(k)
        return when (v) {
            is Number -> v.toDouble()
            is String -> v.toDoubleOrNull()
            else -> null
        }
    }

    // ---- queue for taps made with no signal (sent later, like the site does) ----
    fun queue(c: Context): JSONArray =
        try { JSONArray(prefs(c).getString("queue", "[]")!!) } catch (e: Exception) { JSONArray() }

    fun setQueue(c: Context, a: JSONArray) {
        prefs(c).edit().putString("queue", a.toString()).apply()
    }

    fun clearAll(c: Context) {
        prefs(c).edit().clear().apply()
    }

    /** JS run inside the site's page: finds the places snapshot the site keeps in localStorage. */
    const val SNAPSHOT_JS = """(function(){
  var best=null;
  for(var i=0;i<localStorage.length;i++){
    var k=localStorage.key(i);
    try{
      var v=JSON.parse(localStorage.getItem(k));
      if(v&&Array.isArray(v.locations)&&v.locations.length&&v.locations[0]&&v.locations[0].id!==undefined){best=JSON.stringify(v);}
    }catch(e){}
  }
  return best;
})()"""

    const val HAS_PASSWORD_JS = "(function(){return !!document.querySelector('input[type=password]');})()"

    /** evaluateJavascript returns a JSON literal; turn it into a plain string or null. */
    fun decodeJsResult(r: String?): String? {
        if (r == null || r == "null" || r.isBlank()) return null
        return try { JSONArray("[$r]").optString(0, null) } catch (e: Exception) { null }
    }
}
