package com.shaya.mashgiach

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.time.LocalDateTime

class MissedCheckoutTest {
    private val place = Store.Place(
        "42", 42, "test", null, null, null, "entry", "2026-11-05T16:35:25Z", false
    )
    private val now = LocalDateTime.parse("2026-11-06T15:00")
    private val link = "mashgiachquick://visit/missed-checkout?at=2026-11-06T15%3A00"

    @Test fun browserLinkPrefillsOnlyTimeAndOptionalSearchPoint() {
        assertEquals(CheckoutLink(now, null), CheckoutLink.parse(link))
        assertEquals(CheckoutLink(now, MissedCheckout.Point(13.76, 100.5)),
            CheckoutLink.parse("$link&point=13.76%2C100.5"))
    }

    @Test fun browserCannotChooseAnIdOrTriggerAScan() {
        for (extra in listOf("&id=42", "&action=exit", "&at=2026-11-06T12:00", "&point=1%2C200", "#other")) {
            assertNull(CheckoutLink.parse(link + extra))
        }
        assertNull(CheckoutLink.parse(link.replace("visit/", "other/")))
        assertNull(CheckoutLink.parse(link.replace("15%3A00", "30:00")))
        assertNull(CheckoutLink.parse(link.replace("2026-11-06", "2026-11-31")))
        assertNull(CheckoutLink.parse(link.replace("15%3A00", "%")))
    }

    @Test fun pastedCoordinates() {
        val point = MissedCheckout.Point(13.76, 100.5)
        assertEquals(point, MissedCheckout.point(" 13.76, 100.5 "))
        assertEquals(point, MissedCheckout.point("13.76 100.5"))
        assertEquals(MissedCheckout.Point(-1.3, -50.0), MissedCheckout.point("-1.3,-50"))
    }

    @Test fun invalidCoordinatesAreRejected() {
        for (raw in listOf("", "13.7", "13,1,1", "x,y", "NaN,10", "91,10", "20,-181")) {
            assertNull(raw, MissedCheckout.point(raw))
        }
    }

    @Test fun supportsYesterdayAndCrossingMidnightAfterQuickButtonExpires() {
        assertEquals(LocalDateTime.parse("2026-11-05T23:35"), MissedCheckout.entry(place))
        assertNull(MissedCheckout.error(place, LocalDateTime.parse("2026-11-05T23:50"), now))
        assertNull(MissedCheckout.error(place, LocalDateTime.parse("2026-11-06T00:15"), now))
    }

    @Test fun invalidExitTimeOrRepeatCheckoutIsBlocked() {
        assertNotNull(MissedCheckout.error(place, LocalDateTime.parse("2026-11-05T23:34"), now))
        assertNotNull(MissedCheckout.error(place, now.plusMinutes(1), now))
        assertNotNull(MissedCheckout.error(place.copy(lastType = "exit"), now, now))
    }

    @Test fun payloadIncludesOnlyTheCorrectionFields() {
        val body = ScanApi.correctionBody(place.id, now)
        assertEquals(setOf("location_id", "correction_type", "est_entry", "est_exit", "note"),
            body.keys().asSequence().toSet())
        assertEquals("42", body.getString("location_id"))
        assertEquals("missed_checkout", body.getString("correction_type"))
        assertEquals("2026-11-06T15:00", body.getString("est_exit"))
        assertTrue(body.isNull("est_entry"))
        assertTrue(body.isNull("note"))
    }

    @Test fun onlyConfirmedCorrectionsCloseTheVisit() {
        assertTrue(ScanApi.Result(201, JSONObject().put("success", true), false).correctionAccepted)
        assertTrue(ScanApi.Result(204, null, false).correctionAccepted)
        assertFalse(ScanApi.Result(200, JSONObject().put("success", false), false).correctionAccepted)
        assertFalse(ScanApi.Result(200, JSONObject().put("error", "failed"), false).correctionAccepted)
        assertFalse(ScanApi.Result(200, null, false).correctionAccepted)
        assertFalse(ScanApi.Result(401, null, true).correctionAccepted)
        assertFalse(ScanApi.Result(500, JSONObject(), false).correctionAccepted)
    }
}
