package com.shaya.mashgiach

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebSettings
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.Tasks
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Takes the phone's real location, then sends the same request the site sends
 * (POST /api/inspector/scan). The server does its own GPS check, as with the site.
 */
class ScanService : Service() {

    companion object {
        const val EXTRA_ID = "id"
        const val EXTRA_ACTION = "action"
        const val EXTRA_FAR_OK = "far_ok"
        const val EXTRA_AUTO = "auto"

        fun startAuto(c: Context, id: String) {
            c.startForegroundService(
                Intent(c, ScanService::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_ACTION, "exit").putExtra(EXTRA_AUTO, true)
            )
        }
        const val ACTION_FLUSH = "flush"
        const val CHANNEL = "scan"
        private const val FG_ID = 1
        private const val GPS_MAX_ACCURACY_M = 300f
        private const val FRESH_MS = 60_000L

        fun start(c: Context, id: String, action: String, farOk: Boolean = false) {
            val i = Intent(c, ScanService::class.java).putExtra(EXTRA_ID, id).putExtra(EXTRA_ACTION, action)
                .putExtra(EXTRA_FAR_OK, farOk)
            c.startForegroundService(i)
        }

        fun flush(c: Context) {
            if (Store.queue(c).length() == 0) return
            c.startForegroundService(Intent(c, ScanService::class.java).setAction(ACTION_FLUSH))
        }

        fun ensureChannel(c: Context) {
            val nm = c.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "כניסה ויציאה", NotificationManager.IMPORTANCE_HIGH)
                )
            }
        }
    }

    private val running = AtomicInteger(0)
    private val autoIds = java.util.Collections.synchronizedSet(HashSet<String>())
    private val main = Handler(Looper.getMainLooper())

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        ensureChannel(this)
        val fg = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("שולח…")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(FG_ID, fg, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        } else {
            startForeground(FG_ID, fg)
        }

        val cookie = CookieManager.getInstance().getCookie(Store.BASE) ?: ""
        val ua = try { WebSettings.getDefaultUserAgent(this) } catch (e: Exception) { "Android" }
        val id = intent?.getStringExtra(EXTRA_ID)
        val action = intent?.getStringExtra(EXTRA_ACTION)
        val isFlush = intent?.action == ACTION_FLUSH
        val farOk = intent?.getBooleanExtra(EXTRA_FAR_OK, false) ?: false
        val auto = intent?.getBooleanExtra(EXTRA_AUTO, false) ?: false
        if (auto) autoIds.add(id ?: "")

        running.incrementAndGet()
        thread {
            try {
                flushQueue(cookie, ua)
                if (!isFlush && id != null && action != null) scan(id, action, cookie, ua, farOk)
            } catch (e: Exception) {
                notifyResult("משהו השתבש", e.message ?: e.toString(), null)
            } finally {
                main.post {
                    if (running.decrementAndGet() <= 0) {
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    // ---------------------------------------------------------------- scan

    private fun scan(id: String, action: String, cookie: String, ua: String, farOk: Boolean) {
        val tappedAt = java.time.ZonedDateTime.now()
        val place = Store.place(this, id)
        val name = place?.name ?: "המסעדה"
        val what = if (action == "entry") "הכניסה" else "היציאה"
        if (place == null) {
            notifyResult("$what לא נרשמה", "המסעדה לא ברשימה. פתח את האפליקציה לרענון.", openApp())
            return
        }
        if (place.lat == null || place.lng == null) {
            notifyResult("$what ל$name לא נרשמה", "למסעדה אין מיקום במערכת.", openApp())
            return
        }

        val loc = readLocation()
        if (loc == null) {
            notifyResult(
                "$what ל$name לא נרשמה",
                "לא התקבל מיקום מהטלפון. ודא שהמיקום פועל ושהאפליקציה מורשית, ונסה שוב.",
                openApp()
            )
            return
        }
        if (loc.hasAccuracy() && loc.accuracy > GPS_MAX_ACCURACY_M) {
            notifyResult("$what ל$name לא נרשמה", "המיקום לא מדויק מספיק. נסה שוב בעוד כמה שניות.", openApp())
            return
        }
        // Same distance rule the site applies before it offers a place.
        val d = FloatArray(1)
        Location.distanceBetween(loc.latitude, loc.longitude, place.lat, place.lng, d)
        val dist = Math.round(d[0])
        val acc = if (loc.hasAccuracy()) loc.accuracy else 0f
        if (dist > 100 + minOf(acc, 50f)) {
            if (action == "exit") {
                // His choice: an exit away from the place goes as the site's exit correction
                // with the real press time and no location. Nothing about the location is faked.
                sendCorrection(place, tappedAt, cookie, ua)
            } else {
                notifyResult("$what ל$name לא נרשמה", "אתה כ-$dist מטר מהמסעדה. צריך להיות במקום.", openApp())
            }
            return
        }

        // The real spot of this press; for an entry it becomes the centre of the automatic exit.
        Store.prefs(this).edit().putString("fix:${place.id}", "${loc.latitude},${loc.longitude}").apply()

        // Exactly the fields the site sends when online.
        val body = JSONObject()
            .put("location_id", place.idRaw)
            .put("expected_action", action)
            .put("lat", loc.latitude)
            .put("lng", loc.longitude)
            .put("accuracy", if (loc.hasAccuracy()) loc.accuracy.toDouble() else JSONObject.NULL)
            .put("gps_error", JSONObject.NULL)

        val res = try {
            ScanApi.post(body, cookie, ua)
        } catch (e: IOException) {
            // No signal: keep it on the phone and send later with the tap time, like the site.
            val q = Store.queue(this)
            q.put(
                JSONObject()
                    .put("location_id", place.idRaw)
                    .put("location_name", name)
                    .put("action", action)
                    .put("lat", loc.latitude)
                    .put("lng", loc.longitude)
                    .put("accuracy", if (loc.hasAccuracy()) loc.accuracy.toDouble() else JSONObject.NULL)
                    .put("client_ref", UUID.randomUUID().toString())
                    .put("tapped_at", OffsetDateTime.now().toString())
            )
            Store.setQueue(this, q)
            notifyResult("$what ל$name נשמרה בטלפון", "אין קליטה. תישלח עם השעה הנכונה כשתהיה קליטה.", openApp())
            return
        }
        handleResult(res, place, action, tappedAt, cookie, ua)
    }

    private fun handleResult(
        res: ScanApi.Result, place: Store.Place, action: String,
        tappedAt: java.time.ZonedDateTime, cookie: String, ua: String
    ) {
        val name = place.name
        val what = if (action == "entry") "הכניסה" else "היציאה"
        if (res.auth) {
            notifyResult("$what ל$name לא נרשמה", "צריך להתחבר מחדש. לחץ כאן.", openLogin())
            return
        }
        val j = res.json
        if (j == null) {
            notifyResult("$what ל$name לא נרשמה", "השרת החזיר תשובה לא צפויה (${res.code}).", openApp())
            return
        }
        if (j.optBoolean("success")) {
            val type = j.optString("action_type", action)
            Store.markVisit(this, place.id, type)
            if (type == "entry") Checklist.noteEntry(this, place.id)
            if (type == "entry") {
                val fix = Store.prefs(this).getString("fix:${place.id}", null)?.split(",")
                    ?.let { try { doubleArrayOf(it[0].toDouble(), it[1].toDouble()) } catch (e: Exception) { null } }
                AutoExit.arm(this, place, fix)
            } else {
                AutoExit.disarm(this, place.id)
            }
            Geo.unwatch(this, place.id)
            val time = OffsetDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
            val wasAuto = type == "exit" && autoIds.remove(place.id)
            val title = if (type == "entry") "כניסה ל$name נרשמה ✓" else if (wasAuto) "יציאה אוטומטית מ$name נרשמה ✓" else "יציאה מ$name נרשמה ✓"
            val visitId = j.opt("visit_log_id")
            if (type == "exit" && j.optBoolean("has_checklist") && visitId != null && visitId != JSONObject.NULL) {
                val v = visitId.toString()
                val i = Intent(this, ChecklistActivity::class.java)
                    .putExtra(ChecklistActivity.EXTRA_VISIT, v)
                    .putExtra(ChecklistActivity.EXTRA_LOC, place.id)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                notifyResult("$title  $time", "יש צ'קליסט למלא. לחץ כאן.", pi(i), 0, ChecklistActivity.notifId(v))
            } else if (type == "entry") {
                notifyResult("$title  $time", null, openWeb("${Store.BASE}/inspector/location/${place.id}"), 10_000)
            } else {
                notifyResult("$title  $time", null, openApp(), 10_000)
            }
            return
        }
        val code = j.optString("code", "error")
        // His choice: an exit refused by the 2-minute rule goes as the site's visit correction
        // ("forgot to press exit"), with the real time he pressed and no note. The manager approves it.
        if ((code == "too_soon" || code == "too_far") && action == "exit") {
            sendCorrection(place, tappedAt, cookie, ua)
            return
        }
        val dist = if (j.has("distance") && !j.isNull("distance")) j.optInt("distance") else null
        notifyResult("$what ל$name לא נרשמה", errorText(code, dist), openApp())
    }

    private fun sendCorrection(place: Store.Place, tappedAt: java.time.ZonedDateTime, cookie: String, ua: String) {
        val local = tappedAt.withZoneSameInstant(ScanApi.zone).toLocalDateTime()
        val shown = local.format(DateTimeFormatter.ofPattern("HH:mm"))
        val r = ScanApi.correctExit(this, place, local, cookie, ua)
        when {
            r == null -> notifyResult("היציאה מ${place.name} לא נרשמה", "לא התקבל אישור לשליחת התיקון. בדוק את החיבור ואת מצב הביקור.", openApp())
            r.auth -> notifyResult("היציאה מ${place.name} לא נרשמה", "צריך להתחבר מחדש. לחץ כאן.", openLogin())
            r.correctionAccepted -> {
                notifyResult("נשלח תיקון יציאה מ${place.name} · $shown", "ממתין לאישור המנהל.", openApp(), 10_000)
            }
            else -> notifyResult(
                "תיקון היציאה מ${place.name} לא נשלח",
                r.json?.optString("error")?.ifBlank { null } ?: "שגיאה ${r.code}", openApp()
            )
        }
    }

    private fun errorText(code: String, dist: Int?): String = when (code) {
        "no_gps" -> "לא התקבל מיקום מהטלפון. ודא שהמיקום פועל ונסה שוב."
        "low_accuracy" -> "המיקום לא מדויק מספיק. המתן כמה שניות ונסה שוב."
        "too_far" -> "אתה נמצא ${if (dist != null) "כ-$dist מטר" else "רחוק"} מהמסעדה. צריך להיות במקום."
        "location_no_coords" -> "למסעדה אין מיקום במערכת."
        "state_changed" -> "המצב כבר השתנה (כניסה או יציאה נרשמה קודם). פתח את האפליקציה לרענון ונסה שוב."
        else -> "שגיאה: $code"
    }

    // ---------------------------------------------------------------- queue

    private fun flushQueue(cookie: String, ua: String) {
        val q = Store.queue(this)
        if (q.length() == 0) return
        val left = JSONArray()
        var stop = false
        for (i in 0 until q.length()) {
            val o = q.getJSONObject(i)
            if (stop) { left.put(o); continue }
            val body = JSONObject()
                .put("location_id", o.get("location_id"))
                .put("expected_action", o.optString("action"))
                .put("lat", o.optDouble("lat"))
                .put("lng", o.optDouble("lng"))
                .put("accuracy", o.opt("accuracy") ?: JSONObject.NULL)
                .put("client_ref", o.optString("client_ref"))
                .put("client_tapped_at", o.optString("tapped_at"))
                .put("client_sent_at", OffsetDateTime.now().toString())
            val res = try { ScanApi.post(body, cookie, ua) } catch (e: IOException) { null }
            if (res == null || res.auth) { stop = true; left.put(o); continue }
            val id = o.get("location_id").toString()
            val p = Store.place(this, id)
            val tapped = try { java.time.OffsetDateTime.parse(o.optString("tapped_at")).toZonedDateTime() } catch (e: Exception) { java.time.ZonedDateTime.now() }
            if (p != null) handleResult(res, p, o.optString("action"), tapped, cookie, ua)
        }
        Store.setQueue(this, left)
    }

    // ---------------------------------------------------------------- location

    private fun readLocation(): Location? {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) return null
        val fused = LocationServices.getFusedLocationProviderClient(this)
        try {
            val last = Tasks.await(fused.lastLocation, 3, TimeUnit.SECONDS)
            if (last != null) {
                val age = (SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos) / 1_000_000
                if (age in 0..FRESH_MS && (!last.hasAccuracy() || last.accuracy <= 100f)) return last
            }
        } catch (e: Exception) { /* fall through to a fresh fix */ }
        return try {
            val req = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(0)
                .setDurationMillis(15_000)
                .build()
            val cts = CancellationTokenSource()
            Tasks.await(fused.getCurrentLocation(req, cts.token), 16, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------- notifications

    private val notifId = AtomicInteger(100)

    private fun notifyResult(title: String, text: String?, tap: PendingIntent?, vanishMs: Long = 0, fixedId: Int? = null) {
        val nm = getSystemService(NotificationManager::class.java)
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle(title)
            .setAutoCancel(true)
        if (text != null) b.setContentText(text).setStyle(Notification.BigTextStyle().bigText(text))
        if (tap != null) b.setContentIntent(tap)
        if (vanishMs > 0) b.setTimeoutAfter(vanishMs)
        nm.notify(fixedId ?: (notifId.incrementAndGet() + (System.currentTimeMillis() % 100000).toInt()), b.build())
    }

    private fun pi(i: Intent): PendingIntent = PendingIntent.getActivity(
        this, (System.nanoTime() % Int.MAX_VALUE).toInt(), i,
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    private fun openApp() = pi(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    private fun openLogin() = pi(
        Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_LOGIN, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
    private fun openWeb(url: String) = pi(
        Intent(this, WebActivity::class.java).putExtra(WebActivity.EXTRA_URL, url)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    )
}
