package com.shaya.mashgiach

import android.content.Context
import org.json.JSONArray
import kotlin.math.cos
import kotlin.math.hypot

/** Building outline per restaurant (his taps on the map), and distance math in metres. */
object Fence {
    fun get(c: Context, loc: String): List<DoubleArray>? {
        val s = Store.prefs(c).getString("fence:$loc", null) ?: return null
        return try {
            val a = JSONArray(s)
            val out = (0 until a.length()).map { val p = a.getJSONArray(it); doubleArrayOf(p.getDouble(0), p.getDouble(1)) }
            if (out.size >= 3) out else null
        } catch (e: Exception) { null }
    }

    fun set(c: Context, loc: String, json: String?) {
        val e = Store.prefs(c).edit()
        if (json == null) e.remove("fence:$loc") else e.putString("fence:$loc", json)
        e.apply()
    }

    fun has(c: Context, loc: String) = get(c, loc) != null

    /** Metres outside the outline (0 when inside). */
    fun outside(poly: List<DoubleArray>, lat: Double, lng: Double): Double {
        val lat0 = poly[0][0]
        val kx = 111_320.0 * cos(Math.toRadians(lat0))
        val ky = 110_540.0
        val pts = poly.map { doubleArrayOf((it[1] - poly[0][1]) * kx, (it[0] - lat0) * ky) }
        val x = (lng - poly[0][1]) * kx
        val y = (lat - lat0) * ky
        var inside = false
        var best = Double.MAX_VALUE
        var j = pts.size - 1
        for (i in pts.indices) {
            val (xi, yi) = pts[i][0] to pts[i][1]
            val (xj, yj) = pts[j][0] to pts[j][1]
            if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) inside = !inside
            val dx = xj - xi; val dy = yj - yi
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (((x - xi) * dx + (y - yi) * dy) / len2).coerceIn(0.0, 1.0)
            best = minOf(best, hypot(x - (xi + t * dx), y - (yi + t * dy)))
            j = i
        }
        return if (inside) 0.0 else best
    }
}
