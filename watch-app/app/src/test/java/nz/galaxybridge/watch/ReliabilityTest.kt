package nz.galaxybridge.watch

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReliabilityTest {
    @Test fun reconnectBacksOffThenGoesToBackground() {
        val p = ReconnectPolicy(fastWindowMs = 300_000, baseDelayMs = 2_000, maxDelayMs = 60_000)
        val delays = mutableListOf<Long>()
        var now = 0L
        repeat(6) {
            val s = p.onDisconnected(now)!!
            assertFalse(s.autoConnect)
            delays += s.delayMs
            now += s.delayMs + 30_000 // a direct attempt times out after ~30 s
        }
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 32_000L, 60_000L), delays)
        // Past five minutes: one background connect, and further callbacks don't pile up attempts.
        val bg = p.onDisconnected(now + 300_000)!!
        assertTrue(bg.autoConnect)
        assertEquals(ReconnectPolicy.Mode.BACKGROUND, p.mode)
        assertNull(p.onDisconnected(now + 400_000))
        assertTrue(p.onBackgroundFailed().autoConnect)
        // Back in range: the next drop starts fast again.
        p.onConnected()
        assertEquals(2_000L, p.onDisconnected(1_000_000)!!.delayMs)
    }

    @Test fun priorityFollowsBursts() {
        val p = LinkPriority(burstBytes = 8_000, windowMs = 2_000, quietMs = 10_000)
        assertNull(p.note(0, 500)) // notifications: stay balanced
        assertNull(p.note(1_000, 500))
        assertEquals(true, p.note(1_500, 8_000)) // a photo or camera frame
        assertNull(p.note(2_000, 4_000)) // still high
        assertNull(p.update(5_000))
        assertEquals(false, p.update(12_000)) // ten quiet seconds after the last burst
        assertFalse(p.high)
        // Small messages spread out never trip it.
        for (t in 20_000L..60_000L step 1_000) assertNull(p.note(t, 300))
    }

    @Test fun versionCompare() {
        assertTrue(Updater.isNewer("1.2.0", "1.1.0"))
        assertTrue(Updater.isNewer("v1.10.0", "1.9.9"))
        assertTrue(Updater.isNewer("2", "1.9"))
        assertFalse(Updater.isNewer("1.1.0", "1.1.0"))
        assertFalse(Updater.isNewer("1.1", "1.1.0"))
        assertFalse(Updater.isNewer("1.0.9", "1.1.0"))
        assertFalse(Updater.isNewer("1.2.0-beta", "1.2.0"))
    }

    private fun asset(name: String, url: String = "https://github.com/codemastervy/galaxy-bridge/releases/download/v1.2.0/$name") =
        JSONObject().put("name", name).put("browser_download_url", url).put("size", 1234)

    @Test fun picksTheWatchApkFromARelease() {
        val json = JSONObject().put("tag_name", "v1.2.0").put("assets", JSONArray()
            .put(asset("WearOSBridge-1.2.0-unsigned.ipa"))
            .put(asset("WearOSBridge-1.2.0.apk"))
            .put(asset("SHA256SUMS.txt")))
        val r = Updater.parseRelease(json)!!
        assertEquals("1.2.0", r.version)
        assertEquals("WearOSBridge-1.2.0.apk", r.apkName)
        assertTrue(r.sumsUrl!!.endsWith("SHA256SUMS.txt"))
    }

    @Test fun ignoresAssetsHostedElsewhere() {
        val json = JSONObject().put("assets", JSONArray()
            .put(asset("WearOSBridge-9.9.9.apk", "https://evil.example/WearOSBridge-9.9.9.apk")))
        assertNull(Updater.parseRelease(json))
        assertNull(Updater.parseRelease(JSONObject()))
    }

    @Test fun checksums() {
        val hex = "a".repeat(64)
        val sums = "$hex  WearOSBridge-1.2.0.apk\n${"b".repeat(64)} *WearOSBridge-1.2.0-unsigned.ipa\nnot a line"
        assertEquals(hex, Updater.checksumFor(sums, "WearOSBridge-1.2.0.apk"))
        assertEquals("b".repeat(64), Updater.checksumFor(sums, "WearOSBridge-1.2.0-unsigned.ipa"))
        assertNull(Updater.checksumFor(sums, "other.apk"))
        assertNull(Updater.checksumFor("zz  WearOSBridge-1.2.0.apk", "WearOSBridge-1.2.0.apk"))
    }
}
