package com.shaya.mashgiach

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient

/**
 * Loads the site's inspector page in a hidden WebView. The site refreshes the
 * sign-in and writes its places snapshot to localStorage; we copy that snapshot.
 */
class SiteSync(private val ctx: Context, private val web: WebView, private val done: (Outcome) -> Unit) {

    enum class Outcome { OK, NEED_LOGIN, FAILED }

    private val h = Handler(Looper.getMainLooper())
    private var finished = false
    private var tries = 0
    private var lastSnap: String? = null

    @SuppressLint("SetJavaScriptEnabled")
    fun start() {
        setup(web)
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                tries = 0
                h.removeCallbacksAndMessages(null)
                h.postDelayed({ poll() }, 1500)
            }
        }
        web.loadUrl("${Store.BASE}/inspector")
        h.postDelayed({ finish(if (lastSnap != null) Outcome.OK else Outcome.FAILED) }, 25_000)
    }

    private fun poll() {
        if (finished) return
        web.evaluateJavascript(Store.HAS_PASSWORD_JS) { pw ->
            if (pw == "true") { finish(Outcome.NEED_LOGIN); return@evaluateJavascript }
            web.evaluateJavascript(Store.SNAPSHOT_JS) { r ->
                val snap = Store.decodeJsResult(r)
                if (snap != null) lastSnap = snap
                tries++
                // Give the page a few seconds to fetch fresh data and rewrite its snapshot.
                if (tries >= 4 && lastSnap != null) finish(Outcome.OK)
                else if (tries >= 12) finish(if (lastSnap != null) Outcome.OK else Outcome.FAILED)
                else h.postDelayed({ poll() }, 1000)
            }
        }
    }

    private fun finish(o: Outcome) {
        if (finished) return
        finished = true
        h.removeCallbacksAndMessages(null)
        lastSnap?.let { try { Store.saveSnapshot(ctx, it) } catch (e: Exception) {} }
        CookieManager.getInstance().flush()
        done(o)
    }

    companion object {
        @SuppressLint("SetJavaScriptEnabled")
        fun setup(w: WebView) {
            w.settings.javaScriptEnabled = true
            w.settings.domStorageEnabled = true
            w.settings.setGeolocationEnabled(true)
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(w, true)
        }
    }
}
