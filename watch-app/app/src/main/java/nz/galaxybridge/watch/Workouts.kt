package nz.galaxybridge.watch

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.health.services.client.ExerciseUpdateCallback
import androidx.health.services.client.HealthServices
import androidx.health.services.client.data.Availability
import androidx.health.services.client.data.BatchingMode
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.ExerciseConfig
import androidx.health.services.client.data.ExerciseLapSummary
import androidx.health.services.client.data.ExerciseState
import androidx.health.services.client.data.ExerciseType
import androidx.health.services.client.data.ExerciseUpdate
import androidx.health.services.client.data.WarmUpConfig
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.guava.await
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.util.UUID

/**
 * Workouts recorded with Health Services (heart rate, distance, calories, GPS route). Each
 * finished workout is saved to disk and sent to the iPhone, which writes it to Apple Health
 * as a workout with its route, then acks so the watch can delete it.
 */
object Workouts {
    private const val TAG = "Workouts"

    enum class Kind(val wire: String, val label: String, val type: ExerciseType) {
        RUN("run", "Run", ExerciseType.RUNNING),
        WALK("walk", "Walk", ExerciseType.WALKING),
        CYCLE("cycle", "Cycle", ExerciseType.BIKING),
        HIKE("hike", "Hike", ExerciseType.HIKING),
        OTHER("other", "Workout", ExerciseType.WORKOUT),
    }

    data class Live(val kind: Kind, val startMs: Long, val hr: Double = 0.0, val distM: Double = 0.0,
                    val kcal: Double = 0.0, val gps: Boolean = false,
                    val paused: Boolean = false, val autoPaused: Boolean = false, val autoPause: Boolean = false)

    /** One lap split: number, wall-clock span, active time and distance of that lap. */
    data class Lap(val n: Int, val startMs: Long, val endMs: Long, val activeMs: Long, val distM: Double)

    val laps = MutableStateFlow<List<Lap>>(emptyList())
    private val pauses = ArrayList<LongArray>() // [start, end] wall-clock ms
    private var pauseStart = 0L
    private var checkpoint: ExerciseUpdate.ActiveDurationCheckpoint? = null
    private var lapStartActiveMs = 0L
    private var lapStartDist = 0.0
    private var lapStartMs = 0L

    val live = MutableStateFlow<Live?>(null)
    /** Elapsed-realtime when the workout started, for the on-screen clock. */
    var startedAt = 0L
        private set

    private val hrPoints = ArrayList<Pair<Long, Double>>()
    private val route = ArrayList<DoubleArray>() // [t, lat, lon, alt]
    private var hrMax = 0.0

    private fun dir(c: Context) = File(c.filesDir, "workouts").apply { mkdirs() }

    /**
     * Starts GPS and the heart-rate sensor while the user is still picking a workout, so the route
     * starts with a fix. Health Services stops the warm-up by itself if no workout starts.
     */
    suspend fun warmUp(c: Context) {
        if (live.value != null) return
        if (c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) return
        runCatching {
            HealthServices.getClient(c).exerciseClient.prepareExerciseAsync(
                WarmUpConfig(ExerciseType.RUNNING, setOf(DataType.HEART_RATE_BPM, DataType.LOCATION))).await()
        }.onFailure { Log.i(TAG, "warm-up unavailable: ${it.message}") }
    }

    suspend fun start(c: Context, kind: Kind): String? {
        val client = HealthServices.getClient(c).exerciseClient
        val caps = runCatching { client.getCapabilitiesAsync().await() }.getOrElse { return "Health Services unavailable" }
        val typeCaps = caps.typeToCapabilities[kind.type] ?: return "${kind.label} isn't supported on this watch"
        val wanted = setOf(DataType.HEART_RATE_BPM, DataType.DISTANCE_TOTAL, DataType.CALORIES_TOTAL, DataType.LOCATION)
        val types = wanted.intersect(typeCaps.supportedDataTypes)
        val gps = DataType.LOCATION in types &&
            c.checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        // Auto-pause (stops the clock while you stand still) where the watch supports it for this type.
        val autoPause = HealthDepth.on(c, "autoPause") && typeCaps.supportsAutoPauseAndResume
        val config = ExerciseConfig.builder(kind.type)
            .setDataTypes(if (gps) types else types - DataType.LOCATION)
            .setIsAutoPauseAndResumeEnabled(autoPause)
            .setIsGpsEnabled(gps)
            // Batch heart rate every 5 s instead of every second where the watch supports it:
            // the screen and the saved trace barely change, the sensor hub wakes far less.
            .apply {
                if (BatchingMode.HEART_RATE_5_SECONDS in caps.supportedBatchingModeOverrides)
                    setBatchingModeOverrides(setOf(BatchingMode.HEART_RATE_5_SECONDS))
            }
            .build()
        hrPoints.clear(); route.clear(); hrMax = 0.0
        laps.value = emptyList(); pauses.clear(); pauseStart = 0L; checkpoint = null
        lapStartActiveMs = 0L; lapStartDist = 0.0; lapStartMs = System.currentTimeMillis()
        client.setUpdateCallback(callback)
        return runCatching {
            client.startExerciseAsync(config).await()
            startedAt = SystemClock.elapsedRealtime()
            live.value = Live(kind, System.currentTimeMillis(), gps = gps, autoPause = autoPause)
            null
        }.getOrElse { Log.w(TAG, "start", it); "Couldn't start: ${it.message?.take(60)}" }
    }

    suspend fun stop(c: Context) {
        if (live.value == null) return
        runCatching { HealthServices.getClient(c).exerciseClient.endExerciseAsync().await() }
            .onFailure { Log.w(TAG, "end", it) }
        finish(c)
    }

    /** Saves the workout and sends it to the iPhone. Runs once, whether the user or the watch ended it. */
    @Synchronized
    private fun finish(c: Context) {
        val current = live.value ?: return
        val activeMin = (activeMs() / 60_000L).toInt()
        live.value = null
        val end = System.currentTimeMillis()
        if (pauseStart > 0) { pauses += longArrayOf(pauseStart, end); pauseStart = 0L }
        // Walking/running minutes are already counted from steps; add the rest (cycling, other).
        if (current.kind == Kind.CYCLE || current.kind == Kind.OTHER) Goals.addWorkoutMinutes(c, activeMin)
        if (end - current.startMs < 60_000) return // too short to keep
        val id = UUID.randomUUID().toString()
        val json = JSONObject()
            .put("id", id).put("kind", current.kind.wire).put("start", current.startMs).put("end", end)
            .put("kcal", current.kcal).put("dist", current.distM)
            .put("hrAvg", if (hrPoints.isEmpty()) 0.0 else hrPoints.sumOf { it.second } / hrPoints.size)
            .put("hrMax", hrMax)
            .put("laps", JSONArray(laps.value.map { JSONArray().put(it.startMs).put(it.endMs).put(round(it.distM, 1)) }))
            .put("pauses", JSONArray(pauses.take(200).map { JSONArray().put(it[0]).put(it[1]) }))
            .put("hr", JSONArray(sample(hrPoints, 300).map { JSONArray().put(it.first).put(it.second) }))
            .put("route", JSONArray(sample(route, 900).map { p ->
                JSONArray().put(p[0].toLong()).put(round(p[1], 6)).put(round(p[2], 6)).put(round(p[3], 1))
            }))
        // Whole or not at all: a half-written file could never be sent.
        val tmp = File(dir(c), "$id.tmp")
        tmp.writeText(json.toString())
        tmp.renameTo(File(dir(c), "$id.json"))
        flush(c)
    }

    /** Sends every finished workout the iPhone hasn't acknowledged yet. */
    fun flush(c: Context) {
        for (f in dir(c).listFiles().orEmpty().filter { it.extension == "json" }) {
            val body = runCatching { JSONObject(f.readText()) }.getOrNull() ?: continue
            if (!LinkService.sendFeature("workout", body)) return
        }
    }

    fun ack(c: Context, id: String) {
        if (!GBLinkIds.isUuid(id)) return
        File(dir(c), "$id.json").delete()
    }

    private val callback = object : ExerciseUpdateCallback {
        override fun onExerciseUpdateReceived(update: ExerciseUpdate) {
            val m = update.latestMetrics
            val boot = Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())
            var cur = live.value ?: return
            update.activeDurationCheckpoint?.let { checkpoint = it }
            val state = update.exerciseStateInfo.state
            val paused = state.isPaused
            if (paused && pauseStart == 0L) pauseStart = System.currentTimeMillis()
            if (!paused && pauseStart > 0) { pauses += longArrayOf(pauseStart, System.currentTimeMillis()); pauseStart = 0L }
            cur = cur.copy(paused = paused, autoPaused = state == ExerciseState.AUTO_PAUSED)
            for (p in m.getData(DataType.HEART_RATE_BPM)) {
                val t = p.getTimeInstant(boot).toEpochMilli()
                if (p.value in 25.0..250.0) { hrPoints += t to p.value; hrMax = maxOf(hrMax, p.value); cur = cur.copy(hr = p.value) }
            }
            m.getData(DataType.DISTANCE_TOTAL)?.let { cur = cur.copy(distM = it.total) }
            m.getData(DataType.CALORIES_TOTAL)?.let { cur = cur.copy(kcal = it.total) }
            for (p in m.getData(DataType.LOCATION)) {
                val v = p.value
                route += doubleArrayOf(p.getTimeInstant(boot).toEpochMilli().toDouble(), v.latitude, v.longitude,
                    if (v.altitude.isFinite()) v.altitude else 0.0)
            }
            live.value = cur
            // Ended by the watch: another app started a workout, or the user forgot it for hours. Without
            // this the screen kept counting and the run was only saved if Stop was pressed later.
            if (state.isEnded) LinkService.current()?.let { finish(it) }
        }
        override fun onLapSummaryReceived(lapSummary: ExerciseLapSummary) {}
        override fun onRegistered() {}
        override fun onRegistrationFailed(throwable: Throwable) { Log.w(TAG, "callback", throwable) }
        override fun onAvailabilityChanged(dataType: DataType<*, *>, availability: Availability) {}
    }

    /** Active (un-paused) time so far, from Health Services' checkpoint; wall clock until the first one. */
    fun activeMs(): Long {
        val cp = checkpoint ?: return if (live.value == null) 0L else SystemClock.elapsedRealtime() - startedAt
        val base = cp.activeDuration.toMillis()
        if (live.value?.paused == true) return base
        return base + (System.currentTimeMillis() - cp.time.toEpochMilli()).coerceAtLeast(0L)
    }

    suspend fun pause(c: Context) {
        runCatching { HealthServices.getClient(c).exerciseClient.pauseExerciseAsync().await() }.onFailure { Log.w(TAG, "pause", it) }
    }

    suspend fun resume(c: Context) {
        runCatching { HealthServices.getClient(c).exerciseClient.resumeExerciseAsync().await() }.onFailure { Log.w(TAG, "resume", it) }
    }

    /** Ends the current lap: records its split locally and marks it with Health Services. */
    suspend fun lap(c: Context) {
        val cur = live.value ?: return
        val now = System.currentTimeMillis()
        val active = activeMs()
        laps.value = laps.value + Lap(laps.value.size + 1, lapStartMs, now, active - lapStartActiveMs, cur.distM - lapStartDist)
        lapStartMs = now; lapStartActiveMs = active; lapStartDist = cur.distM
        runCatching { HealthServices.getClient(c).exerciseClient.markLapAsync().await() }.onFailure { Log.w(TAG, "lap", it) }
    }

    private fun <T> sample(list: List<T>, max: Int): List<T> =
        if (list.size <= max) list else (0 until max).map { list[it * list.size / max] }

    private fun round(v: Double, places: Int): Double {
        val f = Math.pow(10.0, places.toDouble())
        return Math.round(v * f) / f
    }
}

object GBLinkIds {
    fun isUuid(id: String) = PhoneMessage.isBatchId(id)
}
