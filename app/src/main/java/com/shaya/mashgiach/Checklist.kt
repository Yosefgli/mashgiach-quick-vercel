package com.shaya.mashgiach

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * His own checklist settings, kept on the phone: for each restaurant and item, on which
 * visits of the day it shows (1, 2, 3+), and whether it is a once-a-day item.
 * The day starts at 07:00 Bangkok time.
 */
object Checklist {
    private val ZONE = ZoneId.of("Asia/Bangkok")

    data class Item(val id: String, val idRaw: Any, val name: String, val frequency: String?)
    data class Rule(val visits: Set<Int>, val once: Boolean)

    fun dayStart(): ZonedDateTime {
        val now = ZonedDateTime.now(ZONE)
        var start = now.withHour(7).withMinute(0).withSecond(0).withNano(0)
        if (now.isBefore(start)) start = start.minusDays(1)
        return start
    }

    fun dayKey(): String = dayStart().toLocalDate().toString()

    // ---- items, cached per restaurant ----
    fun cachedItems(c: Context, loc: String): List<Item> =
        parseItems(Store.prefs(c).getString("items:$loc", null))

    private fun parseItems(s: String?): List<Item> {
        if (s == null) return emptyList()
        val a = try { JSONArray(s) } catch (e: Exception) { return emptyList() }
        val out = ArrayList<Item>()
        for (i in 0 until a.length()) {
            val o = a.optJSONObject(i) ?: continue
            val idRaw = o.opt("id") ?: continue
            out.add(Item(idRaw.toString(), idRaw, o.optString("name", "?"), o.optString("frequency").ifBlank { null }))
        }
        return out
    }

    /** Same query as the site: this restaurant's active items, or the general list if it has none. */
    fun fetchItems(c: Context, s: Supa.Session, loc: String, locRaw: Any): List<Item>? {
        val idq = URLEncoder.encode(locRaw.toString(), "UTF-8")
        var a = Supa.get(c, s, "checklist_items?select=*&active=eq.true&location_id=eq.$idq&order=sort_order") ?: return null
        if (a.length() == 0) a = Supa.get(c, s, "checklist_items?select=*&active=eq.true&location_id=is.null&order=sort_order") ?: return null
        Store.prefs(c).edit().putString("items:$loc", a.toString()).apply()
        return parseItems(a.toString())
    }

    /** Entries today at this restaurant (from 07:00), counted by the system; null if it can't be read. */
    fun fetchVisitNumber(c: Context, s: Supa.Session, locRaw: Any): Int? {
        val since = URLEncoder.encode(dayStart().toOffsetDateTime().toString(), "UTF-8")
        val idq = URLEncoder.encode(locRaw.toString(), "UTF-8")
        val uid = s.uid?.let { "&inspector_id=eq." + URLEncoder.encode(it, "UTF-8") } ?: ""
        val a = Supa.get(
            c, s,
            "visit_logs?select=id&action_type=eq.entry&location_id=eq.$idq&created_at=gte.$since" +
                "&internal_status=in.(success,gps_mismatch)$uid"
        ) ?: return null
        return a.length()
    }

    // ---- local count of entries made from this app, as a fallback ----
    fun noteEntry(c: Context, loc: String) {
        val k = "entries:$loc:${dayKey()}"
        val p = Store.prefs(c)
        p.edit().putInt(k, p.getInt(k, 0) + 1).apply()
    }

    fun localVisitNumber(c: Context, loc: String) = Store.prefs(c).getInt("entries:$loc:${dayKey()}", 0)

    // ---- rules ----
    private fun rulesJson(c: Context, loc: String): JSONObject =
        try { JSONObject(Store.prefs(c).getString("rules:$loc", "{}")!!) } catch (e: Exception) { JSONObject() }

    fun rule(c: Context, loc: String, item: String): Rule {
        val o = rulesJson(c, loc).optJSONObject(item) ?: return Rule(setOf(1, 2, 3), false)
        val v = o.optJSONArray("v")
        val set = HashSet<Int>()
        if (v != null) for (i in 0 until v.length()) set.add(v.optInt(i))
        return Rule(set, o.optBoolean("once"))
    }

    fun setRule(c: Context, loc: String, item: String, r: Rule) {
        val all = rulesJson(c, loc)
        all.put(item, JSONObject().put("v", JSONArray(r.visits.sorted())).put("once", r.once))
        Store.prefs(c).edit().putString("rules:$loc", all.toString()).apply()
    }

    fun hasRules(c: Context, loc: String) = rulesJson(c, loc).length() > 0

    // ---- once-a-day items already ticked today ----
    private fun doneSet(c: Context, loc: String): MutableSet<String> =
        HashSet(Store.prefs(c).getStringSet("once:$loc:${dayKey()}", emptySet()) ?: emptySet())

    fun doneToday(c: Context, loc: String, item: String) = doneSet(c, loc).contains(item)

    fun markDone(c: Context, loc: String, items: Collection<String>) {
        val s = doneSet(c, loc); s.addAll(items)
        Store.prefs(c).edit().putStringSet("once:$loc:${dayKey()}", s).apply()
    }

    /** Should this item show on this visit? */
    fun shows(c: Context, loc: String, item: Item, visitNo: Int): Boolean {
        val r = rule(c, loc, item.id)
        if (r.once && doneToday(c, loc, item.id)) return false
        return r.visits.contains(visitNo.coerceIn(1, 3))
    }
}
