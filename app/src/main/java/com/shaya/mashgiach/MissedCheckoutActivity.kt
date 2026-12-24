package com.shaya.mashgiach

import android.app.Activity
import android.app.AlertDialog
import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CompletableFuture

/** Manual correction for an earlier visit. No location permission or location service is needed. */
class MissedCheckoutActivity : Activity() {
    companion object {
        const val EXTRA_LOC = "location_id"
        const val EXTRA_LINK = "checkout_link"
        private val dayFormat = DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.ROOT)
        private val timeFormat = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)
    }

    private var loc: String? = null
    private var date = LocalDate.now(ScanApi.zone)
    private var time: LocalTime? = null
    private var request: CompletableFuture<ScanApi.Result?>? = null
    private lateinit var form: LinearLayout
    private lateinit var restaurant: Button
    private lateinit var entry: TextView
    private lateinit var day: Button
    private lateinit var hour: Button
    private lateinit var status: TextView
    private lateinit var send: Button

    private fun dp(n: Int) = (n * resources.displayMetrics.density).toInt()

    private fun label(value: String = "") = TextView(this).apply {
        text = value
        textSize = 16f
        setTextColor(Color.parseColor("#455A64"))
        setPadding(0, dp(8), 0, dp(12))
        form.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    private fun button(value: String = "", click: () -> Unit) = Button(this).apply {
        text = value
        isAllCaps = false
        textSize = 17f
        minHeight = dp(54)
        setOnClickListener { click() }
        form.addView(this, MATCH_PARENT, WRAP_CONTENT)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = intent.getStringExtra(EXTRA_LINK)?.let { CheckoutLink.parse(it) }
        loc = savedInstanceState?.getString(EXTRA_LOC) ?: intent.getStringExtra(EXTRA_LOC)
        if (draft != null) {
            date = draft.exit.toLocalDate()
            time = draft.exit.toLocalTime()
        }
        savedInstanceState?.getString("date")?.let { date = LocalDate.parse(it) }
        savedInstanceState?.getString("time")?.let { time = LocalTime.parse(it) }
        form = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(20), dp(20), dp(20), dp(16))
        }
        setContentView(ScrollView(this).apply { addView(form) })
        label("שכחתי לצאת").apply {
            textSize = 24f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B5E20"))
        }
        label("בחר את המסעדה ואת מועד היציאה בפועל לפי שעון בנגקוק. התיקון יישלח לאישור המנהל ללא מיקום הטלפון.")
        restaurant = button { choose() }
        button("חיפוש לפי קואורדינטות") { coordinates() }
        entry = label()
        day = button {
            DatePickerDialog(this, { _, y, m, d ->
                date = LocalDate.of(y, m + 1, d)
                render()
            }, date.year, date.monthValue - 1, date.dayOfMonth).show()
        }
        hour = button {
            val initial = time ?: LocalTime.now(ScanApi.zone)
            TimePickerDialog(this, { _, h, m ->
                time = LocalTime.of(h, m)
                render()
            }, initial.hour, initial.minute, true).show()
        }
        status = label().apply { setTextColor(Color.parseColor("#B71C1C")) }
        send = button("שליחת תיקון לאישור") { submit() }.apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2E7D32"))
        }
        button("ביטול") { finish() }
        render()
        @Suppress("UNCHECKED_CAST")
        val pending = lastNonConfigurationInstance as? CompletableFuture<ScanApi.Result?>
        if (pending != null) observe(pending)
        else if (draft != null && loc == null) choose(draft.point)
    }

    private fun render() {
        val p = loc?.let { Store.place(this, it) }
        restaurant.text = p?.let { titleFor(it) } ?: "בחירת מסעדה"
        val start = p?.let { MissedCheckout.entry(it) }
        entry.text = if (start != null) "כניסה אחרונה · ${start.format(dayFormat)}  ${start.format(timeFormat)}" else ""
        day.text = "תאריך יציאה · ${date.format(dayFormat)}"
        hour.text = time?.let { "שעת יציאה · ${it.format(timeFormat)}" } ?: "בחירת שעת יציאה"
        status.text = if (p != null && time != null) {
            MissedCheckout.error(p, date.atTime(time), LocalDateTime.now(ScanApi.zone))
        } else ""
        send.isEnabled = p != null && time != null && status.text.isNullOrBlank()
        send.alpha = if (send.isEnabled) 1f else 0.45f
    }

    private fun titleFor(p: Store.Place) = listOfNotNull(p.name, p.city).joinToString(" · ")

    private fun choose(point: MissedCheckout.Point? = null) {
        val places = Store.visiblePlaces(this)
        val rows = if (point == null) {
            places.sortedWith(compareByDescending<Store.Place> { it.lastType == "entry" }.thenBy { it.name })
                .map { it to titleFor(it) }
        } else {
            places.mapNotNull { p ->
                if (p.lat == null || p.lng == null) return@mapNotNull null
                val distance = FloatArray(1)
                Location.distanceBetween(point.lat, point.lng, p.lat, p.lng, distance)
                p to Math.round(distance[0])
            }.sortedBy { it.second }.map { (p, meters) -> p to "${titleFor(p)} · $meters מ׳" }
        }
        if (rows.isEmpty()) {
            status.text = if (point == null) "אין מסעדות ברשימה. נסה לרענן את הרשימה במסך הראשי."
                else "אין מסעדות עם מיקום שמור. אפשר לבחור מסעדה לפי שם."
            return
        }
        AlertDialog.Builder(this)
            .setTitle(if (point == null) "בחירת מסעדה" else "מרחק מהנקודה שהזנת")
            .setItems(rows.map { it.second }.toTypedArray()) { _, i ->
                loc = rows[i].first.id
                render()
            }
            .setNegativeButton("ביטול", null).show()
    }

    private fun coordinates() {
        val input = EditText(this).apply {
            hint = "13.7563, 100.5018"
            setSingleLine()
            textDirection = View.TEXT_DIRECTION_LTR
        }
        val dialog = AlertDialog.Builder(this).setTitle("מיקום המסעדה")
            .setMessage("הדבק קו רוחב וקו אורך מופרדים בפסיק. הנקודה תשמש רק לחיפוש מסעדה בטלפון.")
            .setView(input)
            .setNegativeButton("ביטול", null)
            .setPositiveButton("חיפוש", null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val point = MissedCheckout.point(input.text.toString())
            if (point == null) {
                input.error = "הזן קו רוחב בין ‎-90 ל־90 וקו אורך בין ‎-180 ל־180."
            } else {
                dialog.dismiss()
                choose(point)
            }
        }
    }

    private fun submit() {
        if (request != null) return
        val p = loc?.let { Store.place(this, it) } ?: return render()
        val exit = date.atTime(time ?: return)
        val error = MissedCheckout.error(p, exit, LocalDateTime.now(ScanApi.zone))
        if (error != null) { status.text = error; return }
        val cookie = CookieManager.getInstance().getCookie(Store.BASE).orEmpty()
        if (cookie.isEmpty()) { login(); return }
        val ua = WebSettings.getDefaultUserAgent(this)
        val app = applicationContext
        observe(CompletableFuture.supplyAsync { ScanApi.correctExit(app, p, exit, cookie, ua) })
    }

    private fun login() {
        status.text = "צריך להתחבר מחדש. לאחר ההתחברות אפשר לשלוח שוב."
        startActivity(Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_LOGIN, true))
    }

    private fun observe(pending: CompletableFuture<ScanApi.Result?>) {
        request = pending
        for (i in 0 until form.childCount) form.getChildAt(i).isEnabled = false
        send.text = "שולח…"
        status.text = ""
        pending.whenComplete { result, _ ->
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                request = null
                for (i in 0 until form.childCount) form.getChildAt(i).isEnabled = true
                send.text = "שליחת תיקון לאישור"
                when {
                    result == null -> status.text = "לא התקבל אישור מהשרת. בדוק את החיבור ואת מצב הביקור לפני שליחה חוזרת."
                    result.auth -> login()
                    result.correctionAccepted -> {
                        Toast.makeText(this, "תיקון היציאה נשלח וממתין לאישור המנהל.", Toast.LENGTH_LONG).show()
                        finish()
                    }
                    else -> status.text = result.json?.optString("error")?.ifBlank { null }
                        ?: "התיקון לא נשלח (שגיאה ${result.code})."
                }
            }
        }
    }

    override fun onRetainNonConfigurationInstance(): Any? = request

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out)
        out.putString(EXTRA_LOC, loc)
        out.putString("date", date.toString())
        out.putString("time", time?.toString())
    }
}
