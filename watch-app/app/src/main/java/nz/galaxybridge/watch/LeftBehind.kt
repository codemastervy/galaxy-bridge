package nz.galaxybridge.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.os.BatteryManager
import android.os.VibrationEffect

/**
 * "Did you leave your iPhone behind?" A buzz on the watch when the iPhone has been out of reach for
 * a while. Off unless turned on (WatchSettings.LEFT_BEHIND). Quiet when it wouldn't help: on the
 * charger, asleep, with an Android phone, or when the link was only up for a moment.
 */
object LeftBehind {
    /** Short drops are normal in Bluetooth; most reconnect within this time. */
    const val WAIT_MS = 45_000L
    const val MIN_CONNECTED_MS = 2 * 60_000L
    private const val CHANNEL = "leftBehind"
    private const val NOTIFY_ID = 7_402

    fun shouldAlert(on: Boolean, androidMode: Boolean, charging: Boolean, asleep: Boolean, connectedForMs: Long) =
        on && !androidMode && !charging && !asleep && connectedForMs >= MIN_CONNECTED_MS

    /** Called [WAIT_MS] after the link dropped, if it is still down. */
    fun check(c: Context, connectedForMs: Long) {
        val charging = c.getSystemService(BatteryManager::class.java)?.isCharging == true
        if (!shouldAlert(WatchSettings.enabled(c, WatchSettings.LEFT_BEHIND), WatchSettings.androidMode(c), charging,
                SleepTracker.isAsleep(c), connectedForMs)) return
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "iPhone left behind", NotificationManager.IMPORTANCE_HIGH)
            .apply { enableVibration(false) }) // buzzed below, so it feels different from a message
        nm.notify(NOTIFY_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_iphone)
            .setContentTitle("iPhone out of reach")
            .setContentText("Did you leave it behind?")
            .setAutoCancel(true)
            .build())
        // Do Not Disturb and silent mean silent.
        if (nm.currentInterruptionFilter <= NotificationManager.INTERRUPTION_FILTER_ALL) {
            c.vibrator().vibrate(VibrationEffect.createWaveform(longArrayOf(0, 300, 150, 300), -1))
        }
    }

    fun clear(c: Context) = c.getSystemService(NotificationManager::class.java).cancel(NOTIFY_ID)
}
