package com.shaya.mashgiach

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import java.net.URI
import java.net.URLDecoder
import java.time.LocalDateTime

/** A link may prefill a time and a search point only. The user chooses the restaurant in the app. */
internal data class CheckoutLink(val exit: LocalDateTime, val point: MissedCheckout.Point?) {
    companion object {
        fun parse(raw: String): CheckoutLink? {
            if (raw.length > 256) return null
            return try {
                val uri = URI(raw)
                if (uri.scheme != "mashgiachquick" || uri.rawAuthority != "visit" ||
                    uri.rawPath != "/missed-checkout" || uri.rawFragment != null) return null
                val fields = mutableMapOf<String, String>()
                for (pair in (uri.rawQuery ?: return null).split('&')) {
                    val key = pair.substringBefore('=')
                    if (key !in setOf("at", "point") || key in fields) return null
                    fields[key] = URLDecoder.decode(pair.substringAfter('=', ""), "UTF-8")
                }
                val at = fields["at"] ?: return null
                if (!at.matches(Regex("""\d{4}-\d{2}-\d{2}T\d{2}:\d{2}"""))) return null
                val point = fields["point"]?.let { MissedCheckout.point(it) ?: return null }
                CheckoutLink(LocalDateTime.parse(at), point)
            } catch (_: IllegalArgumentException) { null }
              catch (_: java.time.DateTimeException) { null }
              catch (_: java.net.URISyntaxException) { null }
        }
    }
}

/** Browser entry point. Never forward external extras or start ScanService from a link. */
class CheckoutLinkActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val link = intent.dataString
        if (intent.action != Intent.ACTION_VIEW || link == null || CheckoutLink.parse(link) == null) {
            Toast.makeText(this, "קישור לא תקין. יש לבחור שוב מועד יציאה.", Toast.LENGTH_LONG).show()
            finish()
            return
        }
        if (savedInstanceState != null) return
        if (Store.hasPlaces(this)) openForm()
        else startActivityForResult(Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_LOGIN, true), 1)
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 1 && resultCode == RESULT_OK && Store.hasPlaces(this)) openForm()
        else finish()
    }

    private fun openForm() {
        startActivity(Intent(this, MissedCheckoutActivity::class.java)
            .putExtra(MissedCheckoutActivity.EXTRA_LINK, intent.dataString))
        finish()
    }
}
