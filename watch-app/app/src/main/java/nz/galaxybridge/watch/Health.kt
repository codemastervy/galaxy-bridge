package nz.galaxybridge.watch

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.health.services.client.HealthServices
import androidx.health.services.client.PassiveListenerService
import androidx.health.services.client.data.DataPointContainer
import androidx.health.services.client.data.DataType
import androidx.health.services.client.data.IntervalDataPoint
import androidx.health.services.client.data.PassiveListenerConfig
import androidx.health.services.client.data.SampleDataPoint
import kotlinx.coroutines.guava.await
import java.time.Instant

object Health {
    private val TYPES = setOf(
        DataType.HEART_RATE_BPM,
        // STEPS comes from the hardware step counter (StepCounter.kt), which matches the watch's own
        // step widget; Health Services' passive step stream under-reports, so it's excluded here.
        DataType.CALORIES,
        DataType.DISTANCE,
        DataType.FLOORS,
    )

    /** Registers background delivery; Health Services keeps it across restarts of our app. */
    suspend fun register(context: Context) {
        val client = HealthServices.getClient(context).passiveMonitoringClient
        val supported = client.getCapabilitiesAsync().await().supportedDataTypesPassiveMonitoring
        val config = PassiveListenerConfig.builder()
            .setDataTypes(TYPES.intersect(supported))
            .build()
        client.setPassiveListenerServiceAsync(HealthListenerService::class.java, config).await()
    }

    /**
     * Forces Health Services to deliver any passive data it is holding right now. Passive delivery
     * is otherwise batched on the system's own (slow) schedule, so without this a short walk's steps
     * can sit undelivered for many minutes. Called when the phone connects so the iPhone gets
     * today's data promptly.
     */
    suspend fun flush(context: Context) {
        runCatching {
            HealthServices.getClient(context).passiveMonitoringClient.flushAsync().await()
        }
    }

    fun toSamples(data: DataPointContainer): List<HealthSample> {
        val boot = Instant.ofEpochMilli(System.currentTimeMillis() - SystemClock.elapsedRealtime())
        val out = ArrayList<HealthSample>()
        for (p in data.getData(DataType.HEART_RATE_BPM)) {
            val t = (p as SampleDataPoint<Double>).getTimeInstant(boot).toEpochMilli()
            out += HealthSample(SampleKind.HEART_RATE, t, t, p.value)
        }
        fun <T : Any> interval(points: List<IntervalDataPoint<T>>, kind: SampleKind, toDouble: (T) -> Double) {
            for (p in points) {
                out += HealthSample(kind,
                    p.getStartInstant(boot).toEpochMilli(),
                    p.getEndInstant(boot).toEpochMilli(),
                    toDouble(p.value))
            }
        }
        interval(data.getData(DataType.STEPS), SampleKind.STEPS) { it.toDouble() }
        interval(data.getData(DataType.CALORIES), SampleKind.ACTIVE_ENERGY) { it }
        interval(data.getData(DataType.DISTANCE), SampleKind.DISTANCE) { it }
        interval(data.getData(DataType.FLOORS), SampleKind.FLOORS) { it }
        return out.filter { it.isPlausible() }
    }
}

class HealthListenerService : PassiveListenerService() {
    override fun onNewDataPointsReceived(dataPoints: DataPointContainer) {
        val samples = Health.toSamples(dataPoints)
        val sleep = SleepTracker.onData(this, samples)
        Goals.onPassive(this, samples)
        SampleQueue(filesDir).add((samples + sleep).filter { WatchSettings.syncs(this, it.kind) })
        LinkService.samplesQueued()
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // An update of this app (Settings > Check for update) stops the link too, and Android doesn't restart it.
        if (intent.action == Intent.ACTION_BOOT_COMPLETED || intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            LinkService.start(context)
            RestTimer.restore(context)
        }
    }
}
