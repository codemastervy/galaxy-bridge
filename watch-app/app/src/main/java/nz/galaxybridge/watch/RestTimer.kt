package nz.galaxybridge.watch

import android.app.Activity
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import androidx.wear.tiles.TileBuilders
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject

/**
 * Gym rest timer: pick a rest length, get a strong buzz when it ends. The end time is kept in
 * prefs and an exact alarm fires the buzz, so it survives the app closing and the watch dozing.
 */
object RestTimer {
    val PRESETS = listOf(60, 90, 120, 180)
    const val MIN_SEC = 5
    const val MAX_SEC = 30 * 60
    private const val CHANNEL = "restTimer"
    private const val NOTIFY_ID = 7_401 // 7_301 to 7_303 are the safety alerts' (SafetyMonitor.kt)
    const val ACTION_DONE = "nz.galaxybridge.watch.REST_DONE"
    const val ACTION_REPEAT = "nz.galaxybridge.watch.REST_REPEAT"

    /** Pure timer state, kept in prefs. [endAt] is wall-clock ms; 0 when not running. */
    data class State(val endAt: Long = 0, val lengthSec: Int = 0, val lastSec: Int = 90) {
        val running get() = endAt > 0
        fun remainingSec(now: Long): Int = if (!running) 0 else ((endAt - now + 999) / 1000).toInt().coerceAtLeast(0)
        fun start(now: Long, sec: Int): State {
            val s = sec.coerceIn(MIN_SEC, MAX_SEC)
            return State(endAt = now + s * 1000L, lengthSec = s, lastSec = s)
        }
        fun repeat(now: Long) = start(now, lastSec)
        fun cancel() = copy(endAt = 0, lengthSec = 0)
        fun finished(now: Long) = running && now >= endAt
    }

    fun isValidLength(sec: Int) = sec in MIN_SEC..MAX_SEC

    val state = MutableStateFlow(State())

    private fun prefs(c: Context) = c.getSharedPreferences("restTimer", Context.MODE_PRIVATE)

    fun load(c: Context): State {
        val p = prefs(c)
        val s = State(p.getLong("endAt", 0), p.getInt("len", 0), p.getInt("last", 90).coerceIn(MIN_SEC, MAX_SEC))
        state.value = s
        return s
    }

    private fun save(c: Context, s: State) {
        prefs(c).edit().putLong("endAt", s.endAt).putInt("len", s.lengthSec).putInt("last", s.lastSec).apply()
        state.value = s
        Tiles.refresh(c)
    }

    fun start(c: Context, sec: Int) {
        val s = load(c).start(System.currentTimeMillis(), sec)
        save(c, s)
        schedule(c, s)
        c.getSystemService(NotificationManager::class.java).cancel(NOTIFY_ID)
    }

    fun repeat(c: Context) = start(c, load(c).lastSec)

    /** After a reboot alarms are gone: re-arm a running timer, or buzz now if it ended meanwhile. */
    fun restore(c: Context) {
        val s = load(c)
        if (!s.running) return
        if (s.finished(System.currentTimeMillis())) fire(c) else schedule(c, s)
    }

    fun cancel(c: Context) {
        save(c, load(c).cancel())
        c.getSystemService(AlarmManager::class.java).cancel(alarmIntent(c))
        c.getSystemService(NotificationManager::class.java).cancel(NOTIFY_ID)
    }

    /** "restTimer" from the iPhone: {sec} starts, {cancel:true} stops. */
    fun fromPhone(c: Context, j: JSONObject) {
        if (j.optBoolean("cancel", false)) return cancel(c)
        val sec = j.optInt("sec", -1)
        if (isValidLength(sec)) start(c, sec)
    }

    /** Whether exact alarms are allowed; without it the buzz may come up to a minute late. */
    fun canBeExact(c: Context) =
        Build.VERSION.SDK_INT < 31 || c.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()

    private fun alarmIntent(c: Context) = PendingIntent.getBroadcast(c, 0,
        Intent(ACTION_DONE).setClass(c, RestTimerReceiver::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun schedule(c: Context, s: State) {
        val am = c.getSystemService(AlarmManager::class.java)
        val pi = alarmIntent(c)
        val elapsedAt = SystemClock.elapsedRealtime() + (s.endAt - System.currentTimeMillis()).coerceAtLeast(0)
        runCatching {
            if (canBeExact(c)) am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedAt, pi)
            else am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedAt, pi)
        }.onFailure { am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, elapsedAt, pi) }
    }

    /** Called by the alarm: strong buzz plus a notification with Repeat. */
    fun fire(c: Context) {
        val s = load(c)
        if (!s.running) return
        save(c, s.cancel())
        c.vibrator().vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 700, 250, 700, 250, 1000), intArrayOf(0, 255, 0, 255, 0, 255), -1))
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Rest timer", NotificationManager.IMPORTANCE_HIGH).apply {
            enableVibration(false) // we buzz ourselves, harder than a notification would
        })
        val repeat = PendingIntent.getBroadcast(c, 1, Intent(ACTION_REPEAT).setClass(c, RestTimerReceiver::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val open = PendingIntent.getActivity(c, 2, Intent(c, RestTimerActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(NOTIFY_ID, Notification.Builder(c, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_iphone)
            .setContentTitle("Rest over")
            .setContentText("Next set")
            .setCategory(Notification.CATEGORY_ALARM)
            .setContentIntent(open)
            .setAutoCancel(true)
            .addAction(Notification.Action.Builder(null, "Repeat ${label(s.lastSec)}", repeat).build())
            .build())
    }

    fun label(sec: Int) = if (sec % 60 == 0) "${sec / 60} min" else if (sec > 60) "%d:%02d".format(sec / 60, sec % 60) else "$sec s"
}

/** Not exported: only our own alarm and notification action reach it. */
class RestTimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            RestTimer.ACTION_DONE -> RestTimer.fire(context)
            RestTimer.ACTION_REPEAT -> RestTimer.repeat(context)
        }
    }
}

class RestTimerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        RestTimer.load(this)
        setContent { MaterialTheme { Screen() } }
    }

    @Composable
    private fun Screen() {
        val s by RestTimer.state.collectAsState()
        var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
        LaunchedEffect(s.endAt) { while (true) { now = System.currentTimeMillis(); delay(250) } }
        Column(Modifier.fillMaxSize().padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text("Rest", color = Color(0xFF2ED1DB), fontSize = 12.sp)
            if (s.running) {
                val left = s.remainingSec(now)
                Text("%d:%02d".format(left / 60, left % 60), fontSize = 40.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Button(onClick = { RestTimer.cancel(this@RestTimerActivity) },
                    colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFFE5484D))) { Text("Stop") }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (p in RestTimer.PRESETS.take(2)) Preset(p)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.padding(top = 6.dp)) {
                    for (p in RestTimer.PRESETS.drop(2)) Preset(p)
                }
                Button(onClick = { RestTimer.repeat(this@RestTimerActivity) }, modifier = Modifier.padding(top = 6.dp),
                    colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF1E8C95))) {
                    Text("↻ " + RestTimer.label(s.lastSec), fontSize = 12.sp)
                }
                if (!RestTimer.canBeExact(this@RestTimerActivity))
                    Text("Alarms & reminders not allowed: the buzz may be late", fontSize = 9.sp, color = Color(0xFFFFC542))
            }
        }
    }

    @Composable
    private fun Preset(sec: Int) {
        Button(onClick = { RestTimer.start(this@RestTimerActivity, sec) },
            colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF3A3F5C))) {
            Text(if (sec % 60 == 0) "${sec / 60}m" else "${sec}s", fontSize = 14.sp)
        }
    }

    companion object {
        fun open(a: Activity) = a.startActivity(Intent(a, RestTimerActivity::class.java))
    }
}

class RestTimerTile : SimpleTile() {
    override fun build(clicked: String): TileBuilders.Tile {
        when {
            clicked.startsWith("rest:") -> clicked.removePrefix("rest:").toIntOrNull()
                ?.takeIf { RestTimer.isValidLength(it) }?.let { RestTimer.start(this, it) }
            clicked == "repeat" -> RestTimer.repeat(this)
            clicked == "stop" -> RestTimer.cancel(this)
        }
        val s = RestTimer.load(this)
        val now = System.currentTimeMillis()
        if (s.running && !s.finished(now)) {
            val ends = java.text.DateFormat.getTimeInstance(java.text.DateFormat.MEDIUM).format(java.util.Date(s.endAt))
            return Tiles.page(this, Tiles.column(
                Tiles.text("Rest", 12f, Tiles.DIM),
                Tiles.text(RestTimer.label(s.lengthSec), 30f, bold = true),
                Tiles.text("Buzzes at $ends", 12f, Tiles.ACCENT),
                Tiles.space(8f),
                Tiles.chip(this, Tiles.text("Stop", 14f, bold = true), "stop", color = 0x66E5484D, width = 90f)),
                (s.endAt - now).coerceIn(1_000, 60_000))
        }
        fun preset(sec: Int) = Tiles.chip(this, Tiles.text(if (sec % 60 == 0) "${sec / 60}m" else "${sec}s", 15f, bold = true),
            "rest:$sec", width = 56f)
        val gap = androidx.wear.protolayout.LayoutElementBuilders.Spacer.Builder()
            .setWidth(androidx.wear.protolayout.DimensionBuilders.dp(6f)).build()
        return Tiles.page(this, Tiles.column(
            Tiles.text("Rest timer", 12f, Tiles.DIM),
            Tiles.space(6f),
            Tiles.row(preset(60), gap, preset(90)),
            Tiles.space(6f),
            Tiles.row(preset(120), gap, preset(180)),
            Tiles.space(6f),
            Tiles.chip(this, Tiles.text("↻ " + RestTimer.label(s.lastSec), 13f), "repeat", width = 110f)))
    }
}
