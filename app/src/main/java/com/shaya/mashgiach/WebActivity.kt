package com.shaya.mashgiach

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.GeolocationPermissions
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast

/** The real site, inside the app: for the one-time sign-in, checklists and anything else. */
class WebActivity : Activity() {

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_LOGIN = "login"
    }

    private lateinit var web: WebView
    private val h = Handler(Looper.getMainLooper())
    private var login = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        web = WebView(this)
        setContentView(web)
        SiteSync.setup(web)
        login = intent.getBooleanExtra(EXTRA_LOGIN, false)
        web.webChromeClient = object : WebChromeClient() {
            override fun onGeolocationPermissionsShowPrompt(origin: String, callback: GeolocationPermissions.Callback) {
                callback.invoke(origin, origin.startsWith(Store.BASE), false)
            }
        }
        web.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) {
                if (login) h.postDelayed({ checkLogin() }, 1500)
            }
        }
        val url = intent.getStringExtra(EXTRA_URL) ?: "${Store.BASE}/inspector"
        if (url.startsWith(Store.BASE)) web.loadUrl(url) else finish()
    }

    private var checks = 0

    private fun checkLogin() {
        if (isFinishing) return
        web.evaluateJavascript(Store.HAS_PASSWORD_JS) { pw ->
            if (pw == "true") return@evaluateJavascript // still on the sign-in form; wait for the user
            web.evaluateJavascript(Store.SNAPSHOT_JS) { r ->
                val snap = Store.decodeJsResult(r)
                checks++
                if (snap != null && checks >= 3) {
                    Store.saveSnapshot(this, snap)
                    CookieManager.getInstance().flush()
                    Toast.makeText(this, "מחובר ✓", Toast.LENGTH_SHORT).show()
                    setResult(RESULT_OK)
                    finish()
                } else if (checks < 30) {
                    h.postDelayed({ checkLogin() }, 1000)
                }
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (web.canGoBack()) web.goBack() else super.onBackPressed()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        CookieManager.getInstance().flush()
        web.destroy()
        super.onDestroy()
    }
}
