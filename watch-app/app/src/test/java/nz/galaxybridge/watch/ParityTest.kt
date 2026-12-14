package nz.galaxybridge.watch

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Features ported for parity with galaxios: units, rest timer, app icons, iPhone battery, phone switch. */
class ParityTest {
    // --- Units ---

    @Test fun kilometresAndMiles() {
        assertEquals("5.00 km", Units.formatDistance(5000.0, miles = false))
        assertEquals("1.00 mi", Units.formatDistance(1609.344, miles = true))
        assertEquals(3.107, Units.distance(5000.0, miles = true), 0.001)
        assertEquals("0.00 km", Units.formatDistance(-3.0, miles = false))
    }

    @Test fun pace() {
        // 5 km in 25 min = 5:00 /km = 8:03 /mi
        assertEquals("5:00 /km", Units.formatPace(1500.0, 5000.0, miles = false))
        assertEquals("8:03 /mi", Units.formatPace(1500.0, 5000.0, miles = true))
        assertEquals("-- /km", Units.formatPace(60.0, 0.0, miles = false))
        assertEquals("-- /km", Units.formatPace(0.0, 1000.0, miles = false))
        // Standing still for an hour over 20 m is not a pace.
        assertEquals("-- /km", Units.formatPace(6000.0, 20.0, miles = false))
    }

    // --- Rest timer ---

    @Test fun restTimerState() {
        val s = RestTimer.State().start(now = 1_000, sec = 90)
        assertTrue(s.running)
        assertEquals(90, s.remainingSec(1_000))
        assertEquals(1, s.remainingSec(90_500))
        assertEquals(0, s.remainingSec(91_000))
        assertFalse(s.finished(90_999))
        assertTrue(s.finished(91_000))
        assertEquals(90, s.lastSec)
        val stopped = s.cancel()
        assertFalse(stopped.running)
        assertEquals(90, stopped.lastSec)
        val again = stopped.repeat(now = 200_000)
        assertEquals(200_000 + 90_000L, again.endAt)
    }

    @Test fun restTimerClampsLength() {
        assertEquals(RestTimer.MIN_SEC, RestTimer.State().start(0, 1).lengthSec)
        assertEquals(RestTimer.MAX_SEC, RestTimer.State().start(0, 99_999).lengthSec)
        assertFalse(RestTimer.isValidLength(0))
        assertTrue(RestTimer.isValidLength(120))
        assertFalse(RestTimer.isValidLength(RestTimer.MAX_SEC + 1))
    }

    @Test fun restTimerMessageIsAccepted() {
        val m = PhoneMessage.decode(JSONObject().put("t", "restTimer").put("sec", 90).toString().toByteArray())
        assertTrue(m is PhoneMessage.Raw && m.type == "restTimer")
    }

    // --- App icons ---

    @Test fun bundleIds() {
        assertTrue(AppIcons.isBundleId("com.apple.MobileSMS"))
        assertTrue(AppIcons.isBundleId("net.whatsapp.WhatsApp"))
        assertTrue(AppIcons.isBundleId("com.burbn.instagram"))
        assertFalse(AppIcons.isBundleId(""))
        assertFalse(AppIcons.isBundleId("noDots"))
        assertFalse(AppIcons.isBundleId("../../etc/passwd"))
        assertFalse(AppIcons.isBundleId("com.evil/../x"))
        assertFalse(AppIcons.isBundleId("a." + "b".repeat(200)))
    }

    @Test fun iconLookupBackoff() {
        val day = AppIcons.RETRY_AFTER_MS
        assertTrue(AppIcons.shouldRequest(now = 10 * day, failedAt = 0, askedAt = 0))
        assertFalse(AppIcons.shouldRequest(now = 10 * day, failedAt = 10 * day - 1000, askedAt = 0))
        assertTrue(AppIcons.shouldRequest(now = 10 * day, failedAt = 9 * day, askedAt = 0))
        // Asked a minute ago and no answer yet: don't ask for every notification.
        assertFalse(AppIcons.shouldRequest(now = 10 * day, failedAt = 0, askedAt = 10 * day - 60_000))
    }

    @Test fun iconMessageIsAccepted() {
        val m = PhoneMessage.decode(JSONObject().put("t", "appIcon").put("app", "com.a.b").put("png", "AA==").toString().toByteArray())
        assertTrue(m is PhoneMessage.Raw && m.type == "appIcon")
    }

    // --- iPhone battery without the app ---

    @Test fun chargingInferredFromRisingLevel() {
        val i = PhoneBattery.Inference()
        assertEquals(false, i.add(0, 50))
        assertEquals(true, i.add(60_000, 51))
        // Same level a bit later: still charging (slow charge).
        assertEquals(true, i.add(120_000, 51))
        // A drop means unplugged.
        assertEquals(false, i.add(180_000, 50))
        // No new reading for a long time: stop claiming charging.
        i.add(240_000, 52)
        assertTrue(i.charging(240_000))
        assertFalse(i.charging(240_000 + PhoneBattery.CHARGING_HOLD_MS + 1))
        assertNull(i.add(0, 101))
    }

    @Test fun appReportWinsWhileFresh() {
        PhoneBattery.inference.reset()
        PhoneBattery.appReported(now = 1_000_000)
        assertNull(PhoneBattery.fromService(40, now = 1_000_000 + 60_000))
        val m = PhoneBattery.fromService(41, now = 1_000_000 + PhoneBattery.APP_REPORT_FRESH_MS + 1)
        assertNotNull(m)
        assertEquals(41, m!!.percent)
        assertTrue(m.charging)
        PhoneBattery.lastAppReport = 0
        PhoneBattery.inference.reset()
    }

    // --- Settings ---

    @Test fun newSettingsAreValidated() {
        assertTrue(WatchSettings.isValid(WatchSettings.PHONE_MODE, 1))
        assertTrue(WatchSettings.isValid(WatchSettings.UNITS, 0))
        assertFalse(WatchSettings.isValid(WatchSettings.UNITS, 2))
        assertFalse(WatchSettings.isValid(WatchSettings.PHONE_MODE, -1))
        val ok = PhoneMessage.decode("""{"t":"set","key":"units","value":1}""".toByteArray())
        assertEquals(PhoneMessage.Set("units", 1), ok)
        assertNull(PhoneMessage.decode("""{"t":"set","key":"phone","value":7}""".toByteArray()))
    }
}
