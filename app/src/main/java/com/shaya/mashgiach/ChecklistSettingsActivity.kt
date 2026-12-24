package com.shaya.mashgiach

import android.app.Activity
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.WebView
import android.widget.Button
import android.widget.CheckBox
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.concurrent.thread

/** Per restaurant: which checklist items show on visit 1, 2, 3+ of the day, and once-a-day items. */
class ChecklistSettingsActivity : Activity() {

    companion object { const val EXTRA_LOC = "location_id" }

    private lateinit var list: LinearLayout
    private lateinit var title: TextView
    private lateinit var hidden: WebView
    private var locId: String? = null

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(24), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#F5F5F5"))
        }
        title = TextView(this).apply {
            textSize = 20f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.parseColor("#1B5E20"))
        }
        col.addView(title)
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
        val sc = ScrollView(this); sc.addView(list)
        col.addView(sc, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        hidden = WebView(this); hidden.alpha = 0f
        root.addView(hidden, FrameLayout.LayoutParams(dp(1), dp(1)))
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        locId = intent.getStringExtra(EXTRA_LOC)
        if (locId == null) showPlaces() else showItems(locId!!)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (locId != null && intent.getStringExtra(EXTRA_LOC) == null) { locId = null; showPlaces() }
        else super.onBackPressed()
    }

    private fun showPlaces() {
        title.text = "הגדרות צ'קליסט"
        list.removeAllViews()
        list.addView(TextView(this).apply {
            text = "בחר מסעדה. היום מתחיל ב-07:00."; textSize = 14f; setTextColor(Color.GRAY); setPadding(0, dp(4), 0, dp(12))
        })
        for (p in Store.visiblePlaces(this).sortedBy { it.name }) {
            list.addView(Button(this).apply {
                text = p.name + if (Checklist.hasRules(this@ChecklistSettingsActivity, p.id)) "  ✓" else ""
                textSize = 18f; isAllCaps = false
                setOnClickListener { locId = p.id; showItems(p.id) }
            }, LinearLayout.LayoutParams(MATCH_PARENT, dp(64)).apply { bottomMargin = dp(8) })
        }
    }

    private fun showItems(loc: String) {
        val p = Store.place(this, loc)
        title.text = "צ'קליסט · ${p?.name ?: ""}"
        val cached = Checklist.cachedItems(this, loc)
        if (cached.isNotEmpty()) drawItems(loc, cached) else {
            list.removeAllViews()
            list.addView(TextView(this).apply { text = "טוען סעיפים…"; textSize = 16f; setPadding(0, dp(12), 0, 0) })
        }
        if (p == null) return
        ChecklistActivity.withSession(this, hidden) { s, c, u ->
            if (s == null) {
                if (cached.isEmpty()) msg("צריך להתחבר מחדש באפליקציה.")
                return@withSession
            }
            thread {
                Supa.ensureKey(this, c, u)
                val fresh = try { Checklist.fetchItems(this, s, loc, p.idRaw) } catch (e: Exception) { null }
                runOnUiThread {
                    if (locId != loc) return@runOnUiThread
                    if (fresh != null && fresh.isNotEmpty()) drawItems(loc, fresh)
                    else if (cached.isEmpty()) msg("לא הצלחתי לטעון את הסעיפים.")
                }
            }
        }
    }

    private fun msg(t: String) {
        list.removeAllViews()
        list.addView(TextView(this).apply { text = t; textSize = 16f; setPadding(0, dp(12), 0, 0) })
    }

    private fun drawItems(loc: String, items: List<Checklist.Item>) {
        list.removeAllViews()
        list.addView(TextView(this).apply {
            text = "סמן באיזה ביקור ביום כל סעיף יופיע. \"פעם ביום\": אחרי שסימנת אותו היום, הוא לא יופיע שוב עד מחר."
            textSize = 14f; setTextColor(Color.GRAY); setPadding(0, dp(4), 0, dp(12))
        })
        for (i in items) {
            val r = Checklist.rule(this, loc, i.id)
            val card = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL
                setPadding(dp(12), dp(10), dp(12), dp(10)); setBackgroundColor(Color.WHITE)
            }
            card.addView(TextView(this).apply {
                text = i.name + if (i.frequency == "weekly") "  (שבועי)" else ""
                textSize = 17f; setTypeface(typeface, Typeface.BOLD)
            })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; layoutDirection = View.LAYOUT_DIRECTION_RTL }
            val v1 = box("ביקור 1", r.visits.contains(1))
            val v2 = box("ביקור 2", r.visits.contains(2))
            val v3 = box("3 ומעלה", r.visits.contains(3))
            val once = box("פעם ביום", r.once)
            val save = {
                val set = HashSet<Int>()
                if (v1.isChecked) set.add(1); if (v2.isChecked) set.add(2); if (v3.isChecked) set.add(3)
                Checklist.setRule(this, loc, i.id, Checklist.Rule(set, once.isChecked))
            }
            for (b in listOf(v1, v2, v3, once)) {
                b.setOnCheckedChangeListener { _, _ -> save() }
                row.addView(b, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            }
            card.addView(row)
            list.addView(card, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })
        }
    }

    private fun box(t: String, on: Boolean) = CheckBox(this).apply { text = t; textSize = 13f; isChecked = on }

    override fun onDestroy() { hidden.destroy(); super.onDestroy() }
}
