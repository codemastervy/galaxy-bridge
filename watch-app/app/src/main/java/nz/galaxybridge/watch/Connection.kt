package nz.galaxybridge.watch

/**
 * When to reconnect to the iPhone after the link drops. For the first few minutes the watch
 * retries directly with growing gaps (2 s, 4 s, 8 s … up to a minute), which finds a phone that
 * just stepped out of range quickly. After that it switches to a single low-power background
 * connect (autoConnect) that the Bluetooth controller keeps open until the iPhone is back, so it
 * never gives up but costs almost nothing while waiting.
 */
class ReconnectPolicy(
    val fastWindowMs: Long = 5 * 60_000L,
    val baseDelayMs: Long = 2_000L,
    val maxDelayMs: Long = 60_000L,
) {
    enum class Mode { CONNECTED, FAST, BACKGROUND }
    data class Step(val delayMs: Long, val autoConnect: Boolean)

    var mode = Mode.CONNECTED
        private set
    private var since = 0L
    private var attempts = 0

    /** The link went down (or a direct connect attempt failed). Returns what to do next, or null to keep waiting. */
    fun onDisconnected(now: Long): Step? {
        when (mode) {
            Mode.CONNECTED -> { mode = Mode.FAST; since = now; attempts = 0 }
            Mode.BACKGROUND -> return null // the background connect is still pending; leave it alone
            Mode.FAST -> Unit
        }
        if (now - since >= fastWindowMs) {
            mode = Mode.BACKGROUND
            return Step(0, autoConnect = true)
        }
        val delay = minOf(maxDelayMs, baseDelayMs shl minOf(attempts, 20))
        attempts++
        return Step(delay, autoConnect = false)
    }

    /** The background connect itself failed (e.g. Bluetooth restarted): start it again after a pause. */
    fun onBackgroundFailed(): Step = Step(maxDelayMs, autoConnect = true)

    fun onConnected() { mode = Mode.CONNECTED; attempts = 0; since = 0 }
}

/**
 * Picks the BLE connection priority from how much is moving over the link. Idle (notifications,
 * health batches) runs at balanced; a burst such as the camera preview, a photo, an APK or music
 * going over the link switches to high, and it drops back after ten quiet seconds.
 */
class LinkPriority(
    val burstBytes: Long = 8 * 1024,
    val windowMs: Long = 2_000,
    val quietMs: Long = 10_000,
) {
    var high = false
        private set
    private val recent = ArrayDeque<Pair<Long, Int>>()
    private var lastBusy = 0L

    /** Records traffic. Returns the new state when it changes, else null. Called from several threads. */
    @Synchronized
    fun note(now: Long, bytes: Int): Boolean? {
        recent.addLast(now to bytes)
        while (recent.isNotEmpty() && now - recent.first().first > windowMs) recent.removeFirst()
        val sum = recent.sumOf { it.second.toLong() }
        if (sum >= burstBytes) lastBusy = now
        return update(now)
    }

    /** Call periodically (or on the quiet timer) to drop back to balanced. */
    @Synchronized
    fun update(now: Long): Boolean? {
        val want = lastBusy > 0 && now - lastBusy < quietMs
        if (want == high) return null
        high = want
        return high
    }
}
