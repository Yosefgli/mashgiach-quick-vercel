package com.shaya.mashgiach

import android.Manifest
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.google.android.gms.location.LocationServices

/**
 * Location permissions and clean-up. The old 150 m "forgot to exit" circle and the 2-minute
 * positions are replaced by AutoExit; this only removes what older versions left registered.
 */
object Geo {
    fun hasBackground(c: Context): Boolean =
        Build.VERSION.SDK_INT < 29 ||
            c.checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    fun canUse(c: Context): Boolean =
        c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            hasBackground(c)

    private fun flags() = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)

    fun unwatch(c: Context, id: String) {
        c.getSystemService(NotificationManager::class.java).cancel(reminderId(id))
    }

    /** Remove old circles and 2-minute positions, then keep the automatic exit in step. */
    fun sync(c: Context) {
        try {
            LocationServices.getGeofencingClient(c)
                .removeGeofences(PendingIntent.getBroadcast(c, 0, Intent(c, GeofenceReceiver::class.java), flags()))
            LocationServices.getFusedLocationProviderClient(c)
                .removeLocationUpdates(PendingIntent.getBroadcast(c, 1, Intent(c, LocationPing::class.java), flags()))
        } catch (e: Exception) { }
        AutoExit.reconcile(c)
    }

    fun reminderId(id: String) = 50_000 + (id.hashCode() and 0xFFFF)
}

/** Left from older versions; does nothing now. */
class LocationPing : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {}
}

/** Left from older versions; does nothing now. */
class GeofenceReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {}
}
