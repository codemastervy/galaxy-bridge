package nz.galaxybridge.watch

import java.util.UUID

/**
 * The iPhone's battery when the iPhone app isn't reporting it. iOS shares its level with a
 * bonded accessory through the standard Battery Service, but not whether it's charging, so
 * charging is inferred from the level going up. The iPhone app's own report ("phone" message)
 * always wins while it's fresh.
 */
object PhoneBattery {
    val SERVICE: UUID = UUID.fromString("0000180f-0000-1000-8000-00805f9b34fb")
    val LEVEL: UUID = UUID.fromString("00002a19-0000-1000-8000-00805f9b34fb")

    /** An app report older than this is treated as stale. */
    const val APP_REPORT_FRESH_MS = 15 * 60_000L
    /** A rise is only trusted as "charging" for this long without a further reading. */
    const val CHARGING_HOLD_MS = 20 * 60_000L

    data class Reading(val at: Long, val pct: Int)

    /**
     * Keeps the last few readings and decides whether the phone is charging: the newest reading is
     * higher than an earlier one, there's been no drop since, and the rise is recent.
     */
    class Inference(private val max: Int = 6) {
        private val readings = ArrayDeque<Reading>()

        fun add(at: Long, pct: Int): Boolean? {
            if (pct !in 0..100) return null
            if (readings.lastOrNull()?.pct == pct) {
                // Same level: keep the old timestamp so a slow charge still counts as rising.
                return charging(at)
            }
            readings.addLast(Reading(at, pct))
            while (readings.size > max) readings.removeFirst()
            return charging(at)
        }

        fun charging(now: Long): Boolean {
            if (readings.size < 2) return false
            val last = readings.last()
            val prev = readings[readings.size - 2]
            if (last.pct <= prev.pct) return false
            if (last.pct == 100) return now - last.at < CHARGING_HOLD_MS * 3
            return now - last.at < CHARGING_HOLD_MS
        }

        fun reset() = readings.clear()
    }

    val inference = Inference()
    @Volatile var lastAppReport = 0L

    fun appReported(now: Long = System.currentTimeMillis()) { lastAppReport = now }

    /** Returns the message to apply, or null when the app's own report is still fresh. */
    fun fromService(pct: Int, now: Long = System.currentTimeMillis()): PhoneMessage.PhoneBattery? {
        if (pct !in 0..100) return null
        val charging = inference.add(now, pct) ?: return null
        if (now - lastAppReport < APP_REPORT_FRESH_MS) return null
        return PhoneMessage.PhoneBattery(pct, charging)
    }
}
