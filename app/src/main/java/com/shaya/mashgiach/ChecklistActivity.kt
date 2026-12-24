package com.shaya.mashgiach

import android.app.Activity
import android.app.AlertDialog
import android.app.NotificationManager
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

/** Short exit checklist: only the items he set for this visit; sent to the same place as the site. */
class ChecklistActivity : Activity() {

    companion object {
        const val EXTRA_VISIT = "visit_log_id"
        const val EXTRA_LOC = "location_id"
        fun notifId(visit: String) = 70_000 + (visit.hashCode() and 0xFFFF)

        /** Gets a fresh sign-in, refreshing it through the site page if needed. Calls back on the UI thread. */
        fun withSession(a: Activity, web: WebView, cb: (Supa.Session?, String, String) -> Unit) {
            val ua = try { WebSettings.getDefaultUserAgent(a) } catch (e: Exception) { "Android" }
            val cookie = CookieManager.getInstance().getCookie(Store.BASE) ?: ""
            val s = Supa.session(cookie)
            if (Supa.isFresh(s)) { cb(s, cookie, ua); return }
            SiteSync(a, web) { _ ->
                val c2 = CookieManager.getInstance().getCookie(Store.BASE) ?: ""
                cb(Supa.session(c2), c2, ua)
            }.start()
        }
    }

    private lateinit var visitId: String
    private lateinit var locId: String
    private var place: Store.Place? = null
    private lateinit var list: LinearLayout
    private lateinit var head: TextView
    private lateinit var hidden: WebView
    private var items: List<Checklist.Item> = emptyList()
    private var visitNo = 1
    private var showAll = false
    private val checked = LinkedHashSet<String>()
    private val notes = HashMap<String, String>()
    private var cookie = ""
    private var ua = "Android"
    private var sending = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        visitId = intent.getStringExtra(EXTRA_VISIT) ?: run { finish(); return }
        locId = intent.getStringExtra(EXTRA_LOC) ?: run { finish(); return }
        place = Store.place(this, locId)

        val root = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(24), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#F5F5F5"))
        }
        head = TextView(this).apply {
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B5E20"))
            text = "צ'קליסט · ${place?.name ?: ""}"
        }
        col.addView(head)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val scroll = ScrollView(this); scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        val send = Button(this).apply {
            text = "שליחה"
            textSize = 20f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.parseColor("#2E7D32"))
            setOnClickListener { submit(null) }
        }
        col.addView(send, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)))
        hidden = WebView(this); hidden.alpha = 0f
        root.addView(hidden, FrameLayout.LayoutParams(dp(1), dp(1)))
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        // Show the saved list at once, then refresh it and the visit number from the system.
        items = Checklist.cachedItems(this, locId)
        visitNo = maxOf(1, Checklist.localVisitNumber(this, locId))
        render()
        load()
    }

    private fun load() {
        val p = place ?: return
        withSession(this, hidden) { s, c, u ->
            cookie = c; ua = u
            if (s == null) { if (items.isEmpty()) note("צריך להתחבר מחדש, או למלא באתר"); return@withSession }
            thread {
                Supa.ensureKey(this, c, u)
                val fresh = try { Checklist.fetchItems(this, s, locId, p.idRaw) } catch (e: Exception) { null }
                val n = try { Checklist.fetchVisitNumber(this, s, p.idRaw) } catch (e: Exception) { null }
                runOnUiThread {
                    if (fresh != null) items = fresh
                    if (n != null && n > 0) visitNo = n
                    if (items.isEmpty()) note("לא הצלחתי לטעון את הסעיפים. אפשר למלא באתר.")
                    render()
                }
            }
        }
    }

    private fun note(t: String) {
        list.removeAllViews()
        list.addView(TextView(this).apply { text = t; textSize = 16f; setPadding(0, dp(16), 0, dp(16)) })
        list.addView(Button(this).apply { text = "לפתוח את הצ'קליסט באתר"; isAllCaps = false; setOnClickListener { openSite() } })
    }

    private fun render() {
        if (items.isEmpty()) return
        list.removeAllViews()
        head.text = "צ'קליסט · ${place?.name ?: ""} · ביקור $visitNo"
        val shown = items.filter { showAll || Checklist.shows(this, locId, it, visitNo) || checked.contains(it.id) }
        val regular = shown.filter { it.frequency != "weekly" }
        val weekly = shown.filter { it.frequency == "weekly" }
        for (i in regular) list.addView(row(i))
        if (weekly.isNotEmpty()) {
            list.addView(TextView(this).apply {
                text = "שבועי"; textSize = 15f; setTypeface(typeface, Typeface.BOLD); setPadding(0, dp(14), 0, dp(4))
            })
            for (i in weekly) list.addView(row(i))
        }
        val hiddenCount = items.size - shown.size
        if (shown.isEmpty()) list.addView(TextView(this).apply {
            text = "אין סעיפים לביקור הזה לפי ההגדרות שלך."; textSize = 16f; setPadding(0, dp(12), 0, dp(12))
        })
        if (hiddenCount > 0) list.addView(Button(this).apply {
            text = "הצג את כל הסעיפים ($hiddenCount מוסתרים)"; isAllCaps = false; textSize = 14f
            setBackgroundColor(Color.TRANSPARENT); setTextColor(Color.parseColor("#455A64"))
            setOnClickListener { showAll = true; render() }
        })
    }

    private fun row(i: Checklist.Item): View {
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL; setPadding(0, dp(4), 0, dp(4)) }
        val note = EditText(this).apply {
            hint = "הערה (אופציונלי)"
            inputType = InputType.TYPE_CLASS_TEXT
            setText(notes[i.id] ?: "")
            visibility = if (checked.contains(i.id)) View.VISIBLE else View.GONE
            addTextChangedListener(object : android.text.TextWatcher {
                override fun afterTextChanged(e: android.text.Editable?) { notes[i.id] = e?.toString() ?: "" }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            })
        }
        val cb = CheckBox(this).apply {
            text = i.name
            textSize = 18f
            isChecked = checked.contains(i.id)
            minHeight = dp(52)
            setOnCheckedChangeListener { _, on ->
                if (on) checked.add(i.id) else checked.remove(i.id)
                note.visibility = if (on) View.VISIBLE else View.GONE
            }
        }
        box.addView(cb, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        box.addView(note, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return box
    }

    /** Same request as the site's form: only the ticked items. */
    private fun submit(skipReason: String?) {
        if (sending) return
        sending = true
        val checks = JSONArray()
        for (i in items) if (checked.contains(i.id)) {
            val n = notes[i.id]?.trim()
            checks.put(
                JSONObject().put("checklist_item_id", i.idRaw).put("item_name", i.name)
                    .put("note", if (n.isNullOrEmpty()) JSONObject.NULL else n)
                    .put("frequency", i.frequency ?: JSONObject.NULL)
            )
        }
        // The site sends both ids as text (they come from its page address).
        val body = JSONObject().put("visit_log_id", visitId).put("location_id", locId)
            .put("checks", checks).put("proof_skip_reason", skipReason ?: JSONObject.NULL)
        if (cookie.isEmpty()) cookie = CookieManager.getInstance().getCookie(Store.BASE) ?: ""
        val ck = cookie; val u = ua
        thread {
            val res = try { post(body, ck, u) } catch (e: Exception) { null }
            runOnUiThread {
                sending = false
                if (res == null) { Toast.makeText(this, "אין חיבור לשרת. נסה שוב.", Toast.LENGTH_LONG).show(); return@runOnUiThread }
                val (code, j) = res
                when {
                    code in 200..299 && j?.optBoolean("success") == true -> {
                        val onceDone = items.filter { checked.contains(it.id) && Checklist.rule(this, locId, it.id).once }.map { it.id }
                        Checklist.markDone(this, locId, onceDone)
                        getSystemService(NotificationManager::class.java).cancel(notifId(visitId))
                        Toast.makeText(this, "הצ'קליסט נשלח ✓", Toast.LENGTH_SHORT).show()
                        finish()
                    }
                    j?.optString("code") == "proof_required" -> {
                        AlertDialog.Builder(this).setMessage("המערכת מבקשת תמונת הוכחה. למלא באתר?")
                            .setPositiveButton("לאתר") { _, _ -> openSite() }
                            .setNegativeButton("ביטול", null).show()
                    }
                    code == 401 || code in 300..399 -> {
                        Toast.makeText(this, "צריך להתחבר מחדש", Toast.LENGTH_LONG).show()
                        startActivity(Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_LOGIN, true))
                    }
                    else -> Toast.makeText(this, "לא נשלח: " + (j?.optString("error")?.ifBlank { null } ?: "שגיאה $code"), Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun post(body: JSONObject, cookie: String, ua: String): Pair<Int, JSONObject?> {
        val c = URL("${Store.BASE}/api/inspector/exit-form").openConnection() as HttpURLConnection
        try {
            c.instanceFollowRedirects = false
            c.requestMethod = "POST"; c.doOutput = true
            c.connectTimeout = 10_000; c.readTimeout = 20_000
            c.setRequestProperty("Content-Type", "application/json")
            c.setRequestProperty("Accept", "application/json")
            c.setRequestProperty("Origin", Store.BASE)
            c.setRequestProperty("Referer", "${Store.BASE}/inspector/checklist")
            c.setRequestProperty("User-Agent", ua)
            if (cookie.isNotEmpty()) c.setRequestProperty("Cookie", cookie)
            c.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = c.responseCode
            val t = (if (code < 400) c.inputStream else c.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            return code to (try { JSONObject(t) } catch (e: Exception) { null })
        } finally { c.disconnect() }
    }

    private fun openSite() {
        startActivity(
            Intent(this, WebActivity::class.java).putExtra(
                WebActivity.EXTRA_URL,
                "${Store.BASE}/inspector/checklist?visit_log_id=$visitId&location_id=$locId"
            )
        )
        finish()
    }

    override fun onDestroy() {
        hidden.destroy()
        super.onDestroy()
    }
}
