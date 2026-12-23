package nz.galaxybridge.watch

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.os.VibrationEffect
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.Text
import kotlinx.coroutines.delay

/** Work and rest rounds: a short countdown, then work, rest, work… with no rest after the last round. */
data class IntervalPlan(val workSec: Int = 40, val restSec: Int = 20, val rounds: Int = 8) {
    enum class Phase { READY, WORK, REST, DONE }

    /** Where the session is: [leftSec] of the phase, rounded up, in round [round] (from 1). */
    data class Position(val phase: Phase, val round: Int, val leftSec: Int)

    fun valid() = IntervalPlan(workSec.coerceIn(WORK), restSec.coerceIn(REST), rounds.coerceIn(ROUNDS))

    val totalSec get() = READY_SEC + rounds * workSec + (rounds - 1) * restSec

    fun at(elapsedMs: Long): Position {
        val t = elapsedMs - READY_SEC * 1000L
        if (t < 0) return Position(Phase.READY, 1, up(-t))
        val round = (workSec + restSec) * 1000L
        val i = (t / round).toInt()
        val into = t - i * round
        if (i >= rounds || (i == rounds - 1 && into >= workSec * 1000L)) return Position(Phase.DONE, rounds, 0)
        return if (into < workSec * 1000L) Position(Phase.WORK, i + 1, up(workSec * 1000L - into))
        else Position(Phase.REST, i + 1, up(round - into))
    }

    private fun up(ms: Long) = ((ms + 999) / 1000).toInt()

    companion object {
        const val READY_SEC = 5
        val WORK = 5..600
        val REST = 0..600
        val ROUNDS = 1..50

        private fun prefs(c: Context) = c.getSharedPreferences("intervals", Context.MODE_PRIVATE)
        fun load(c: Context) = prefs(c).let { IntervalPlan(it.getInt("work", 40), it.getInt("rest", 20), it.getInt("rounds", 8)).valid() }
        fun save(c: Context, p: IntervalPlan) =
            prefs(c).edit().putInt("work", p.workSec).putInt("rest", p.restSec).putInt("rounds", p.rounds).apply()
    }
}

/** The screen stays on while a session runs, so the buzzes come on time without an alarm for each. */
class IntervalActivity : ComponentActivity() {
    private var plan by mutableStateOf(IntervalPlan())
    private var startedAt by mutableLongStateOf(0L)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        plan = IntervalPlan.load(this)
        startedAt = savedInstanceState?.getLong("startedAt") ?: 0L
        keepOn(startedAt > 0)
        setContent { MaterialTheme { if (startedAt > 0) Running() else Setup() } }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putLong("startedAt", startedAt)
    }

    private fun keepOn(on: Boolean) {
        if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun run(on: Boolean) {
        startedAt = if (on) SystemClock.elapsedRealtime() else 0L
        keepOn(on)
    }

    private fun buzz(vararg pattern: Long) = vibrator().vibrate(VibrationEffect.createWaveform(pattern, -1))

    @Composable
    private fun Running() {
        var pos by remember { mutableStateOf(plan.at(SystemClock.elapsedRealtime() - startedAt)) }
        LaunchedEffect(startedAt) {
            while (pos.phase != IntervalPlan.Phase.DONE) {
                delay(100)
                pos = plan.at(SystemClock.elapsedRealtime() - startedAt)
            }
            keepOn(false)
        }
        // One long buzz to go, two short ones to rest, three long ones at the end.
        LaunchedEffect(pos.phase, pos.round) {
            when (pos.phase) {
                IntervalPlan.Phase.READY -> Unit
                IntervalPlan.Phase.WORK -> buzz(0, 700)
                IntervalPlan.Phase.REST -> buzz(0, 200, 150, 200)
                IntervalPlan.Phase.DONE -> buzz(0, 600, 200, 600, 200, 900)
            }
        }
        val (label, color) = when (pos.phase) {
            IntervalPlan.Phase.READY -> "Get ready" to Color(0xFF3A3F5C)
            IntervalPlan.Phase.WORK -> "Work" to Color(0xFF0E8F5A)
            IntervalPlan.Phase.REST -> "Rest" to Color(0xFF1E5BB8)
            IntervalPlan.Phase.DONE -> "Done" to Color.Black
        }
        Column(Modifier.fillMaxSize().background(color), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center) {
            Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            if (pos.phase != IntervalPlan.Phase.DONE) Text(WorkoutExtras.clock(pos.leftSec * 1000L), fontSize = 48.sp,
                fontWeight = FontWeight.Bold, color = Color.White)
            Text("Round ${pos.round} of ${plan.rounds}", fontSize = 13.sp, color = Color.White.copy(alpha = 0.85f))
            Button(onClick = { run(false) }, modifier = Modifier.padding(top = 8.dp).width(88.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = Color.Black.copy(alpha = 0.45f))) {
                Text(if (pos.phase == IntervalPlan.Phase.DONE) "OK" else "Stop")
            }
        }
    }

    @Composable
    private fun Setup() {
        fun set(p: IntervalPlan) { plan = p.valid(); IntervalPlan.save(this, plan) }
        Column(Modifier.fillMaxSize().padding(horizontal = 18.dp), horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically)) {
            Text("Intervals", color = Color(0xFF2ED1DB), fontSize = 12.sp)
            Stepper("Work", WorkoutExtras.clock(plan.workSec * 1000L)) { set(plan.copy(workSec = plan.workSec + it * 5)) }
            Stepper("Rest", WorkoutExtras.clock(plan.restSec * 1000L)) { set(plan.copy(restSec = plan.restSec + it * 5)) }
            Stepper("Rounds", "${plan.rounds}") { set(plan.copy(rounds = plan.rounds + it)) }
            Button(onClick = { run(true) }, modifier = Modifier.width(110.dp),
                colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFF0E8F5A))) {
                Text("Start ${WorkoutExtras.clock(plan.totalSec * 1000L)}", fontSize = 13.sp)
            }
        }
    }

    @Composable
    private fun Stepper(label: String, value: String, change: (Int) -> Unit) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Step("−", "Less $label") { change(-1) }
            Column(Modifier.width(62.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, fontSize = 16.sp, fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                Text(label, fontSize = 10.sp, color = Color.White.copy(alpha = 0.6f))
            }
            Step("+", "More $label") { change(1) }
        }
    }

    @Composable
    private fun Step(symbol: String, description: String, onClick: () -> Unit) =
        Button(onClick = onClick, modifier = Modifier.size(38.dp).semantics { contentDescription = description },
            colors = ButtonDefaults.secondaryButtonColors()) { Text(symbol, fontSize = 18.sp) }

    companion object {
        fun open(a: Activity) = a.startActivity(Intent(a, IntervalActivity::class.java))
    }
}
