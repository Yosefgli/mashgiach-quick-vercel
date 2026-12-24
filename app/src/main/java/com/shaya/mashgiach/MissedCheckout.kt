package com.shaya.mashgiach

import java.time.Instant
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

internal object MissedCheckout {
    data class Point(val lat: Double, val lng: Double)

    /** Pasted map coordinates are only used to sort the restaurant picker on this device. */
    fun point(text: String): Point? {
        val parts = text.trim().split(Regex("""\s*,\s*|\s+"""))
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull() ?: return null
        val lng = parts[1].toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lng !in -180.0..180.0) return null
        return Point(lat, lng)
    }

    // A dead phone may come back online after the 12-hour quick-button window.
    fun entry(place: Store.Place): LocalDateTime? {
        if (place.lastType != "entry") return null
        val millis = place.lastAt?.let { Store.parseTime(it) } ?: return null
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ScanApi.zone)
            .truncatedTo(ChronoUnit.MINUTES)
    }

    fun error(place: Store.Place, exit: LocalDateTime, now: LocalDateTime): String? {
        val start = entry(place)
        return when {
            exit > now -> "שעת היציאה לא יכולה להיות בעתיד."
            start != null && exit < start -> "שעת היציאה קודמת לכניסה. בדוק את התאריך והשעה."
            place.lastType == "exit" -> "כבר רשומה יציאה במסעדה הזאת. אפשר לרענן את הרשימה במסך הראשי."
            else -> null
        }
    }
}
