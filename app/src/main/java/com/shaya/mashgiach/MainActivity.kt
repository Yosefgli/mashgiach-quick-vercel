package com.shaya.mashgiach

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import com.google.android.gms.location.LocationServices

class MainActivity : Activity() {

    private lateinit var list: LinearLayout
    private lateinit var status: TextView
    private lateinit var title: TextView
    private lateinit var hidden: WebView
    private var lastLoc: Location? = null
    private var deciding = false
    private var showAll = false
    private var frozenOrder: List<String>? = null
    private var modeNote: String? = null
    private var openSeq = 0
    private lateinit var modeText: TextView
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private var syncing = false
    private lateinit var bgBanner: Button

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    @SuppressLint("SetTextI18n")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ScanService.ensureChannel(this)

        val root = FrameLayout(this)
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
            setPadding(dp(16), dp(24), dp(16), dp(16))
            setBackgroundColor(Color.parseColor("#F5F5F5"))
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        title = TextView(this).apply {
            textSize = 22f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(Color.parseColor("#1B5E20"))
            text = "כניסה מהירה"
        }
        top.addView(title, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val menu = Button(this).apply {
            text = "⋮"
            textSize = 20f
            setBackgroundColor(Color.TRANSPARENT)
            setOnClickListener { showMenu() }
        }
        top.addView(menu, LinearLayout.LayoutParams(dp(56), dp(48)))
        col.addView(top)

        status = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.GRAY)
            setPadding(0, dp(4), 0, dp(12))
        }
        col.addView(status)

        modeText = TextView(this).apply {
            textSize = 13f
            setTextColor(Color.parseColor("#455A64"))
            setPadding(0, 0, 0, dp(8))
        }
        col.addView(modeText)

        bgBanner = Button(this).apply {
            text = "ליציאה אוטומטית: לחץ ובחר מיקום \"לאפשר כל הזמן\""
            textSize = 15f
            isAllCaps = false
            setOnClickListener { askBackground() }
        }
        col.addView(bgBanner, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(8) })

        list = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }
        val scroll = ScrollView(this)
        scroll.addView(list)
        col.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))

        // Hidden page of the real site, used only to refresh sign-in and the places list.
        hidden = WebView(this)
        hidden.alpha = 0f
        root.addView(hidden, FrameLayout.LayoutParams(dp(1), dp(1)))
        root.addView(col, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        setContentView(root)

        askPermissions()
        render()
        ScanService.flush(this)
        if (!Store.hasPlaces(this)) openLogin() else sync()
    }

    override fun onResume() {
        super.onResume()
        decideAndRender()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 7) { render(); updateShortcuts(); Geo.sync(this) }
    }

    private fun askPermissions() {
        val need = ArrayList<String>()
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            need += Manifest.permission.ACCESS_FINE_LOCATION
            need += Manifest.permission.ACCESS_COARSE_LOCATION
        }
        if (Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED
        ) need += Manifest.permission.ACTIVITY_RECOGNITION
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) need += Manifest.permission.POST_NOTIFICATIONS
        if (need.isNotEmpty()) requestPermissions(need.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        decideAndRender()
        if (Geo.canUse(this)) Geo.sync(this)
    }

    private fun askBackground() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            askPermissions(); return
        }
        if (Build.VERSION.SDK_INT >= 29) requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), 2)
    }

    /**
     * Each time the app opens: take the phone's cached position once (never waits for GPS).
     * If it is from the last minute, show only the places in range. The list is drawn once
     * per open, so it never moves under the finger.
     */
    @SuppressLint("MissingPermission")
    private fun decideAndRender() {
        showAll = false
        lastLoc = null
        frozenOrder = null
        modeNote = null
        val seq = ++openSeq
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            modeNote = "אין הרשאת מיקום, מוצגות כל המסעדות"
            render(); return
        }
        deciding = true
        list.removeAllViews()
        val done = Runnable { if (deciding) { deciding = false; afterDecision(seq) } }
        ui.postDelayed(done, 250)
        try {
            LocationServices.getFusedLocationProviderClient(this).lastLocation.addOnCompleteListener { t ->
                val l = if (t.isSuccessful) t.result else null
                if (deciding) {
                    if (l != null) {
                        val age = (android.os.SystemClock.elapsedRealtimeNanos() - l.elapsedRealtimeNanos) / 1_000_000
                        // For choosing what to show, a position up to 3 minutes old is fine
                        // (the tap itself still uses one from the last minute or a fresh one).
                        if (age in 0..180_000 && (!l.hasAccuracy() || l.accuracy <= 150f)) lastLoc = l
                    }
                    ui.removeCallbacks(done)
                    deciding = false
                    afterDecision(seq)
                }
            }
        } catch (e: Exception) { ui.removeCallbacks(done); deciding = false; afterDecision(seq) }
    }

    /**
     * With a recent location: only nearby places. Without one: the whole list at once, and a
     * fresh fix in the background that only adds distances and marks; the buttons keep their
     * places, so nothing moves. The fresh fix also makes the next open show only nearby places.
     */
    @SuppressLint("MissingPermission")
    private fun afterDecision(seq: Int) {
        if (lastLoc != null) {
            val anyNear = Store.visiblePlaces(this).any { inRange(it) || it.isInside() }
            modeNote = if (anyNear) "מוצגות רק מסעדות עד 100 מטר ממך" else "אין מסעדה עד 100 מטר ממך, מוצגות כולן"
            render()
            return
        }
        // Whole list for this open, so a late location never changes which buttons are shown.
        showAll = true
        modeNote = "אין מיקום עדכני, מוצגות כל המסעדות · מאתר מיקום…"
        render()
        try {
            val req = com.google.android.gms.location.CurrentLocationRequest.Builder()
                .setPriority(com.google.android.gms.location.Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(0)
                .setDurationMillis(10_000)
                .build()
            LocationServices.getFusedLocationProviderClient(this)
                .getCurrentLocation(req, com.google.android.gms.tasks.CancellationTokenSource().token)
                .addOnCompleteListener { t ->
                    if (seq != openSeq || isFinishing) return@addOnCompleteListener
                    val l = if (t.isSuccessful) t.result else null
                    if (l != null) {
                        lastLoc = l
                        // His choice: once the location is in, shrink to the nearby places.
                        val anyNear = Store.visiblePlaces(this).any { inRange(it) || it.isInside() }
                        showAll = !anyNear
                        frozenOrder = null
                        modeNote = if (anyNear) "מוצגות רק מסעדות עד 100 מטר ממך" else "אין מסעדה עד 100 מטר ממך, מוצגות כולן"
                    } else {
                        modeNote = "לא נמצא מיקום, מוצגות כל המסעדות"
                    }
                    render()
                }
        } catch (e: Exception) { }
    }

    private fun inRange(p: Store.Place): Boolean {
        val d = distanceTo(p) ?: return false
        val acc = lastLoc?.let { if (it.hasAccuracy()) it.accuracy else 0f } ?: 0f
        return d <= 100 + minOf(acc, 50f)
    }

    private fun sync() {
        if (syncing) return
        syncing = true
        status.text = statusLine("מרענן…")
        SiteSync(this, hidden) { o ->
            syncing = false
            when (o) {
                SiteSync.Outcome.OK -> { render(); updateShortcuts(); Geo.sync(this) }
                SiteSync.Outcome.NEED_LOGIN -> { status.text = "צריך להתחבר מחדש"; render(); openLogin() }
                SiteSync.Outcome.FAILED -> status.text = statusLine("לא הצלחתי לרענן עכשיו (הרשימה השמורה בתוקף)")
            }
        }.start()
    }

    private fun statusLine(extra: String? = null): String {
        val name = Store.inspectorName(this)
        val q = Store.queue(this).length()
        val parts = ArrayList<String>()
        if (name != null) parts += name
        if (q > 0) parts += "$q ממתינות לשליחה"
        if (extra != null) parts += extra
        return parts.joinToString(" · ")
    }

    private fun openLogin() {
        startActivityForResult(Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_LOGIN, true), 7)
    }

    private fun distanceTo(p: Store.Place): Int? {
        val l = lastLoc ?: return null
        if (p.lat == null || p.lng == null) return null
        val d = FloatArray(1)
        Location.distanceBetween(l.latitude, l.longitude, p.lat, p.lng, d)
        return Math.round(d[0])
    }

    @SuppressLint("SetTextI18n")
    private fun render() {
        if (!syncing) status.text = statusLine()
        modeText.text = modeNote ?: ""
        modeText.visibility = if (modeNote == null) View.GONE else View.VISIBLE
        bgBanner.visibility = if (Geo.hasBackground(this)) View.GONE else View.VISIBLE
        if (deciding) return
        list.removeAllViews()
        val all = Store.visiblePlaces(this)
        // Near list: places in range, plus any open visit so an exit is always one tap away.
        val near = if (lastLoc != null) all.filter { inRange(it) || it.isInside() } else emptyList()
        val filtered = !showAll && near.isNotEmpty()
        val places = if (filtered) near else all
        if (places.isEmpty() && Store.places(this).isEmpty()) {
            val b = bigButton("התחברות למערכת", "#455A64")
            b.setOnClickListener { openLogin() }
            list.addView(b)
            return
        }
        val frozen = frozenOrder
        val sorted = if (frozen != null && frozen.isNotEmpty()) {
            // Same order as already on screen; anything new goes at the end.
            val byId = places.associateBy { it.id }
            frozen.mapNotNull { byId[it] } + places.filter { it.id !in frozen }
        } else {
            places.sortedWith(
                compareBy<Store.Place>({ if (it.isInside()) 0 else 1 }, { distanceTo(it) ?: Int.MAX_VALUE }, { it.name })
            )
        }
        frozenOrder = sorted.map { it.id }
        for (p in sorted) {
            val action = p.nextAction()
            val d = distanceTo(p)
            val here = d != null && inRange(p)
            val label = (if (action == "entry") "כניסה" else "יציאה") +
                (if (d != null) "  ·  ${if (d < 1000) "$d מ'" else "%.1f ק\"מ".format(d / 1000.0)}" else "") +
                (if (here && !filtered) "  ✓" else "")
            val b = bigButton("${p.name}\n$label", if (action == "entry") "#2E7D32" else "#E65100")
            Icons.forName(p.name)?.let { res ->
                getDrawable(res)?.let { d ->
                    val sz = dp(52)
                    d.setBounds(0, 0, sz, sz)
                    b.setCompoundDrawablesRelative(d, null, null, null)
                    b.compoundDrawablePadding = dp(8)
                    b.setPadding(dp(16), 0, dp(16), 0)
                }
            }
            b.setOnClickListener { tap(p, action) }
            b.setOnLongClickListener { placeMenu(p); true }
            list.addView(b)
        }
        if (filtered && all.size > places.size) {
            val more = Button(this).apply {
                text = "הצג את כל המסעדות (${all.size})"
                textSize = 14f
                isAllCaps = false
                setBackgroundColor(Color.TRANSPARENT)
                setTextColor(Color.parseColor("#455A64"))
                setOnClickListener { showAll = true; frozenOrder = null; modeNote = "מוצגות כל המסעדות"; render() }
            }
            list.addView(more, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
    }

    private fun bigButton(text: String, color: String): Button = Button(this).apply {
        this.text = text
        textSize = 20f
        isAllCaps = false
        setTextColor(Color.WHITE)
        background = GradientDrawable().apply {
            cornerRadius = dp(14).toFloat()
            setColor(Color.parseColor(color))
        }
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, dp(84)).apply { bottomMargin = dp(10) }
    }

    private fun tap(p: Store.Place, action: String) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "צריך הרשאת מיקום", Toast.LENGTH_SHORT).show()
            askPermissions()
            return
        }
        ScanService.start(this, p.id, action)
        Toast.makeText(this, (if (action == "entry") "כניסה ל" else "יציאה מ") + p.name + "…", Toast.LENGTH_SHORT).show()
        moveTaskToBack(true)
    }

    private fun placeMenu(p: Store.Place) {
        val other = if (p.nextAction() == "entry") "exit" else "entry"
        val items = arrayOf(
            "כפתור על מסך הבית",
            if (other == "entry") "לרשום כניסה במקום יציאה" else "לרשום יציאה במקום כניסה",
            "לפתוח את דף המסעדה באתר",
            "להסתיר מהרשימה",
            "הגדרות צ'קליסט למסעדה הזאת",
            if (Fence.has(this, p.id)) "גדר סביב המסעדה ✓" else "גדר סביב המסעדה",
            "שכחתי לצאת"
        )
        AlertDialog.Builder(this).setTitle(p.name).setItems(items) { _, which ->
            when (which) {
                0 -> pinShortcut(p)
                1 -> tap(p, other)
                2 -> startActivity(
                    Intent(this, WebActivity::class.java)
                        .putExtra(WebActivity.EXTRA_URL, "${Store.BASE}/inspector/location/${p.id}")
                )
                3 -> { Store.setHidden(this, p.id, true); render(); updateShortcuts() }
                4 -> startActivity(Intent(this, ChecklistSettingsActivity::class.java).putExtra(ChecklistSettingsActivity.EXTRA_LOC, p.id))
                5 -> startActivity(Intent(this, FenceActivity::class.java).putExtra(FenceActivity.EXTRA_LOC, p.id))
                6 -> missedCheckout(p.id)
            }
        }.show()
    }

    private fun shortcutFor(p: Store.Place): ShortcutInfoCompat =
        ShortcutInfoCompat.Builder(this, "loc_${p.id}")
            .setShortLabel(p.name.take(24))
            .setLongLabel(p.name)
            .setIcon(IconCompat.createWithResource(this, R.mipmap.ic_launcher))
            .setIntent(
                Intent(this, ShortcutActivity::class.java)
                    .setAction(Intent.ACTION_VIEW)
                    .putExtra("id", p.id)
            )
            .build()

    private fun pinShortcut(p: Store.Place) {
        if (!ShortcutManagerCompat.isRequestPinShortcutSupported(this)) {
            Toast.makeText(this, "מסך הבית לא תומך בזה", Toast.LENGTH_SHORT).show()
            return
        }
        ShortcutManagerCompat.requestPinShortcut(this, shortcutFor(p), null)
    }

    /** Long-press on the app icon shows the nearest places too. */
    private fun updateShortcuts() {
        try {
            val max = ShortcutManagerCompat.getMaxShortcutCountPerActivity(this).coerceAtMost(4)
            val ps = Store.visiblePlaces(this).sortedBy { distanceTo(it) ?: Int.MAX_VALUE }.take(max)
            ShortcutManagerCompat.setDynamicShortcuts(this, ps.map { shortcutFor(it) })
        } catch (e: Exception) { }
    }

    private fun missedCheckout(id: String? = null) {
        startActivity(Intent(this, MissedCheckoutActivity::class.java).putExtra(MissedCheckoutActivity.EXTRA_LOC, id))
    }

    private fun showMenu() {
        val items = arrayOf("רענון הרשימה", "הגדרות צ'קליסט", "מסעדות מוסתרות", "לפתוח את האתר", "שכחתי לצאת", "התנתקות")
        AlertDialog.Builder(this).setItems(items) { _, which ->
            when (which) {
                0 -> sync()
                1 -> startActivity(Intent(this, ChecklistSettingsActivity::class.java))
                2 -> showHidden()
                3 -> startActivity(Intent(this, WebActivity::class.java))
                4 -> missedCheckout()
                5 -> AlertDialog.Builder(this)
                    .setMessage("להתנתק ולמחוק את הרשימה מהטלפון?")
                    .setPositiveButton("כן") { _, _ -> logout() }
                    .setNegativeButton("לא", null).show()
            }
        }.show()
    }

    private fun showHidden() {
        val hidden = Store.hiddenPlaces(this)
        if (hidden.isEmpty()) {
            Toast.makeText(this, "אין מסעדות מוסתרות", Toast.LENGTH_SHORT).show()
            return
        }
        val names = hidden.map { it.name }.toTypedArray()
        AlertDialog.Builder(this).setTitle("לחץ כדי להחזיר לרשימה").setItems(names) { _, which ->
            Store.setHidden(this, hidden[which].id, false); render(); updateShortcuts()
        }.show()
    }

    private fun logout() {
        CookieManager.getInstance().removeAllCookies(null)
        CookieManager.getInstance().flush()
        WebStorage.getInstance().deleteAllData()
        Store.clearAll(this)
        ShortcutManagerCompat.removeAllDynamicShortcuts(this)
        render()
        openLogin()
    }
}
