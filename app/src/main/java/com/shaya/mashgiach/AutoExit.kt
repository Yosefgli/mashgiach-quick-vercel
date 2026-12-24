package com.shaya.mashgiach

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import com.google.android.gms.location.ActivityRecognition
import com.google.android.gms.location.ActivityTransition
import com.google.android.gms.location.ActivityTransitionRequest
import com.google.android.gms.location.ActivityTransitionResult
import com.google.android.gms.location.DetectedActivity
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority

/**
 * Automatic exit while a visit is open. Standing still: no location at all. When the phone
 * notices he starts moving, precise GPS runs every ~2 s, and a normal exit (his real location)
 * is sent as soon as he is clearly outside the restaurant, early enough to still be in the
 * range the site accepts. Only the latest open visit is watched.
 */
object AutoExit {
    private const val NO_FENCE_RADIUS_M = 35f
    const val SERVER_RANGE_M = 100f

    fun armedId(c: Context): String? = Store.prefs(c).getString("auto_id", null)

    fun hasActivityPermission(c: Context) = Build.VERSION.SDK_INT < 29 ||
        c.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun canRun(c: Context) =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            Geo.hasBackground(c) && hasActivityPermission(c)

    /** Called after a confirmed entry. The entry's own fix is the centre when there is no fence. */
    fun arm(c: Context, p: Store.Place, entryFix: DoubleArray?) {
        val e = Store.prefs(c).edit().putString("auto_id", p.id)
        if (entryFix != null) e.putString("auto_center", "${entryFix[0]},${entryFix[1]}") else e.remove("auto_center")
        e.apply()
        register(c)
    }

    fun disarm(c: Context, id: String? = null) {
        val cur = armedId(c) ?: return
        if (id != null && id != cur) return
        Store.prefs(c).edit().remove("auto_id").remove("auto_center").apply()
        unregister(c)
        c.stopService(Intent(c, AutoExitService::class.java))
    }

    /** Keep it in step with what is open now (after a sync, on app open). */
    fun reconcile(c: Context) {
        val id = armedId(c) ?: return
        val p = Store.place(c, id)
        if (p == null || !p.isInside()) disarm(c) else register(c)
    }

    fun center(c: Context): DoubleArray? = Store.prefs(c).getString("auto_center", null)?.split(",")?.let {
        try { doubleArrayOf(it[0].toDouble(), it[1].toDouble()) } catch (e: Exception) { null }
    }

    private fun pi(c: Context): PendingIntent = PendingIntent.getBroadcast(
        c, 3, Intent(c, ActivityReceiver::class.java),
        PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
    )

    @SuppressLint("MissingPermission")
    private fun register(c: Context) {
        if (!canRun(c)) return
        val types = listOf(
            DetectedActivity.WALKING, DetectedActivity.ON_FOOT, DetectedActivity.RUNNING,
            DetectedActivity.ON_BICYCLE, DetectedActivity.IN_VEHICLE
        )
        val list = ArrayList<ActivityTransition>()
        for (t in types) list.add(
            ActivityTransition.Builder().setActivityType(t)
                .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build()
        )
        list.add(ActivityTransition.Builder().setActivityType(DetectedActivity.STILL)
            .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_ENTER).build())
        list.add(ActivityTransition.Builder().setActivityType(DetectedActivity.STILL)
            .setActivityTransition(ActivityTransition.ACTIVITY_TRANSITION_EXIT).build())
        try {
            ActivityRecognition.getClient(c).requestActivityTransitionUpdates(ActivityTransitionRequest(list), pi(c))
        } catch (e: Exception) { }
    }

    @SuppressLint("MissingPermission")
    private fun unregister(c: Context) {
        try { ActivityRecognition.getClient(c).removeActivityTransitionUpdates(pi(c)) } catch (e: Exception) { }
    }

    /**
     * How far past the line he is, in metres (<= 0 means still inside). With a fence: metres
     * outside the outline minus 10. Without: metres from the entry spot minus 35.
     */
    fun beyond(c: Context, p: Store.Place, l: Location): Double? {
        val poly = Fence.get(c, p.id)
        if (poly != null) return Fence.outside(poly, l.latitude, l.longitude) - 10.0
        val ctr = center(c) ?: return null
        val d = FloatArray(1)
        Location.distanceBetween(ctr[0], ctr[1], l.latitude, l.longitude, d)
        return (d[0] - NO_FENCE_RADIUS_M).toDouble()
    }

    /** Metres to the site's own limit around the registered point. */
    fun toServerLimit(p: Store.Place, l: Location): Double? {
        if (p.lat == null || p.lng == null) return null
        val d = FloatArray(1)
        Location.distanceBetween(p.lat, p.lng, l.latitude, l.longitude, d)
        val acc = if (l.hasAccuracy()) l.accuracy else 0f
        return (SERVER_RANGE_M + minOf(acc, 50f) - d[0]).toDouble()
    }
}

class ActivityReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        if (!ActivityTransitionResult.hasResult(intent)) return
        val res = ActivityTransitionResult.extractResult(intent) ?: return
        val id = AutoExit.armedId(c) ?: return
        val last = res.transitionEvents.lastOrNull() ?: return
        val still = last.activityType == DetectedActivity.STILL &&
            last.transitionType == ActivityTransition.ACTIVITY_TRANSITION_ENTER
        val i = Intent(c, AutoExitService::class.java)
        if (still) {
            i.action = AutoExitService.ACTION_STILL
            try { c.startService(i) } catch (e: Exception) { }
        } else {
            val p = Store.place(c, id)
            if (p == null || !p.isInside()) { AutoExit.disarm(c); return }
            val fast = last.activityType == DetectedActivity.IN_VEHICLE || last.activityType == DetectedActivity.ON_BICYCLE
            i.action = AutoExitService.ACTION_MOVING
            i.putExtra("fast", fast)
            try { c.startForegroundService(i) } catch (e: Exception) { }
        }
    }
}

class AutoExitService : Service() {
    companion object {
        const val ACTION_MOVING = "moving"
        const val ACTION_STILL = "still"
        private const val CHANNEL = "auto_watch"
        private const val FG_ID = 4
    }

    private val h = Handler(Looper.getMainLooper())
    private var started = 0L
    private var pending = 0
    private var fired = false
    private var running = false

    private val cb = object : LocationCallback() {
        override fun onLocationResult(r: LocationResult) {
            for (l in r.locations) check(l)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "מעקב יציאה", NotificationManager.IMPORTANCE_MIN))
        if (intent?.action == ACTION_STILL) {
            if (!running) { stopSelf(); return START_NOT_STICKY }
            // Standing again: slow down, and stop if he stays inside.
            h.postDelayed({ if (!fired) finish() }, 20_000)
            return START_NOT_STICKY
        }
        val id = AutoExit.armedId(this)
        val p = id?.let { Store.place(this, it) }
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notif)
            .setContentTitle("בודק יציאה מ${p?.name ?: "המסעדה"}")
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(FG_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(FG_ID, n)
        if (p == null || !p.isInside()) { finish(); return START_NOT_STICKY }
        h.removeCallbacksAndMessages(null)
        if (!running) start(fast = intent?.getBooleanExtra("fast", false) == true)
        return START_NOT_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun start(fast: Boolean) {
        running = true
        started = System.currentTimeMillis()
        val req = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, if (fast) 1_000 else 2_000)
            .setMinUpdateIntervalMillis(1_000)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            LocationServices.getFusedLocationProviderClient(this).requestLocationUpdates(req, cb, Looper.getMainLooper())
        } catch (e: Exception) { finish(); return }
        // Walking around inside for a while: check less often after a minute, give up after five.
        h.postDelayed({ if (!fired) slow() }, 60_000)
        h.postDelayed({ if (!fired) finish() }, 5 * 60_000)
    }

    @SuppressLint("MissingPermission")
    private fun slow() {
        val c = LocationServices.getFusedLocationProviderClient(this)
        try {
            c.removeLocationUpdates(cb)
            c.requestLocationUpdates(
                LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 8_000).setMinUpdateIntervalMillis(4_000).build(),
                cb, Looper.getMainLooper()
            )
        } catch (e: Exception) { }
    }

    private fun check(l: Location) {
        if (fired) return
        val id = AutoExit.armedId(this) ?: run { finish(); return }
        val p = Store.place(this, id) ?: run { finish(); return }
        if (!p.isInside()) { finish(); return }
        val acc = if (l.hasAccuracy()) l.accuracy.toDouble() else 99.0
        if (acc > 25) return // indoor jumps: ignore
        val past = AutoExit.beyond(this, p, l) ?: return
        val limit = AutoExit.toServerLimit(p, l) ?: 999.0
        val clear = past >= acc && acc <= 15      // clearly outside, one fix is enough
        val maybe = past > 0                       // outside, but within the fix's error
        val nearLimit = past > -10 && limit < 25   // about to leave the range the site accepts
        if (clear || nearLimit) { fire(p); return }
        if (maybe) { pending++; if (pending >= 2) fire(p) } else pending = 0
    }

    private fun fire(p: Store.Place) {
        fired = true
        ScanService.startAuto(this, p.id)
        finish()
    }

    private fun finish() {
        running = false
        h.removeCallbacksAndMessages(null)
        try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(cb) } catch (e: Exception) { }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null)
        try { LocationServices.getFusedLocationProviderClient(this).removeLocationUpdates(cb) } catch (e: Exception) { }
        super.onDestroy()
    }
}
