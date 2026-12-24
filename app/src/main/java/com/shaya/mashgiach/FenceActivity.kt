package com.shaya.mashgiach

import android.annotation.SuppressLint
import android.app.Activity
import android.os.Bundle
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.widget.Toast
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import org.json.JSONArray
import org.json.JSONObject

/** Satellite map: he taps the corners of the restaurant's building once; saved on the phone. */
class FenceActivity : Activity() {

    companion object { const val EXTRA_LOC = "location_id" }

    private lateinit var web: WebView
    private lateinit var loc: String

    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loc = intent.getStringExtra(EXTRA_LOC) ?: run { finish(); return }
        val p = Store.place(this, loc) ?: run { finish(); return }
        title = p.name
        web = WebView(this)
        web.settings.javaScriptEnabled = true
        web.settings.allowFileAccess = true
        web.addJavascriptInterface(Bridge(p), "Android")
        setContentView(web)
        web.loadUrl("file:///android_asset/fence.html")
    }

    inner class Bridge(private val p: Store.Place) {
        @JavascriptInterface
        fun initial(): String {
            val o = JSONObject().put("lat", p.lat ?: 0.0).put("lng", p.lng ?: 0.0)
            Fence.get(this@FenceActivity, loc)?.let { pts ->
                val a = JSONArray(); for (q in pts) a.put(JSONArray().put(q[0]).put(q[1])); o.put("fence", a)
            }
            return o.toString()
        }

        @JavascriptInterface
        fun save(json: String) {
            runOnUiThread {
                val a = try { JSONArray(json) } catch (e: Exception) { JSONArray() }
                if (a.length() in 1..2) {
                    Toast.makeText(this@FenceActivity, "צריך לפחות 3 פינות", Toast.LENGTH_SHORT).show()
                    return@runOnUiThread
                }
                Fence.set(this@FenceActivity, loc, if (a.length() == 0) null else json)
                Toast.makeText(this@FenceActivity, if (a.length() == 0) "הגדר נמחקה" else "הגדר נשמרה ✓", Toast.LENGTH_SHORT).show()
                finish()
            }
        }

        @SuppressLint("MissingPermission")
        @JavascriptInterface
        fun locate() {
            runOnUiThread {
                try {
                    LocationServices.getFusedLocationProviderClient(this@FenceActivity)
                        .getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, CancellationTokenSource().token)
                        .addOnSuccessListener { l ->
                            if (l != null && !isFinishing) web.evaluateJavascript(
                                "showMe(${l.latitude},${l.longitude},${if (l.hasAccuracy()) l.accuracy else 10f})", null
                            )
                        }
                } catch (e: Exception) { }
            }
        }
    }

    override fun onDestroy() { if (::web.isInitialized) web.destroy(); super.onDestroy() }
}
