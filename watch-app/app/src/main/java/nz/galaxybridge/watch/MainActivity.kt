package nz.galaxybridge.watch

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.foundation.layout.fillMaxSize
import androidx.wear.compose.material.Icon
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.wear.compose.foundation.lazy.ScalingLazyColumn
import androidx.wear.compose.foundation.lazy.ScalingLazyListScope
import androidx.wear.compose.foundation.lazy.rememberScalingLazyListState
import androidx.wear.compose.material.Button
import androidx.wear.compose.material.ButtonDefaults
import androidx.wear.compose.material.Chip
import androidx.wear.compose.material.ChipDefaults
import androidx.wear.compose.material.MaterialTheme
import androidx.wear.compose.material.PositionIndicator
import androidx.wear.compose.material.Scaffold
import androidx.wear.compose.material.Text
import androidx.wear.compose.material.TimeText
import androidx.wear.compose.material.ToggleChip
import androidx.wear.compose.material.ToggleChipDefaults
import androidx.wear.compose.material.dialog.Alert
import androidx.wear.compose.material.dialog.Dialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date
import kotlin.math.roundToInt

private val Accent = Color(0xFF5C6BFF)
private val Accent2 = Color(0xFF2ED1DB)
private val Good = Color(0xFF3DDC84)
private val Wait = Color(0xFFFFC542)
private val Dim = Color.White.copy(alpha = 0.6f)

/** Brand colours, so chips, toggles and buttons on every page match the home screen. */
private val BridgeColors = androidx.wear.compose.material.Colors(
    primary = Color(0xFF7C88FF), primaryVariant = Accent, secondary = Accent2, secondaryVariant = Color(0xFF1E8C95),
    surface = Color(0xFF1C2046), onSurface = Color.White, onSurfaceVariant = Color(0xFFB7BCE0),
    onPrimary = Color.White, onSecondary = Color(0xFF00262A), background = Color.Black, error = Color(0xFFFF6B6B),
)

/** Page title: small, spaced, brand-coloured. */
@Composable
private fun PageTitle(text: String) {
    Text(text.uppercase(), fontSize = 11.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold, color = Accent2,
        textAlign = TextAlign.Center, modifier = Modifier.padding(top = 22.dp, bottom = 4.dp))
}

/** Section header inside a page. */
@Composable
private fun SectionLabel(text: String) {
    Text(text, fontSize = 12.sp, fontWeight = FontWeight.SemiBold, color = Dim, modifier = Modifier.padding(top = 8.dp))
}

class MainActivity : ComponentActivity() {
    companion object {
        const val EXTRA_PAGE = "page"
        const val PAGE_HOME = 0
        const val PAGE_MUSIC = 1
        const val PAGE_CAMERA = 2
        const val PAGE_FIND = 3
        const val PAGE_SETTINGS = 4
        const val PAGE_WORKOUT = 5
    }

    private val permissions = arrayOf(
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_ADVERTISE,
        Manifest.permission.BODY_SENSORS,
        // Health Services won't deliver passive heart-rate data without this granted on Wear OS 5+.
        "android.permission.health.READ_HEART_RATE",
        Manifest.permission.ACTIVITY_RECOGNITION,
        Manifest.permission.POST_NOTIFICATIONS,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.READ_CONTACTS,
        Manifest.permission.WRITE_CONTACTS,
        Manifest.permission.READ_MEDIA_AUDIO,
        Manifest.permission.READ_CALENDAR,
        Manifest.permission.WRITE_CALENDAR,
    )

    private val request = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        startIfAllowed()
    }

    private var page by mutableIntStateOf(PAGE_HOME)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = intent.getIntExtra(EXTRA_PAGE, PAGE_HOME)
        setContent { MaterialTheme(colors = BridgeColors) { Screen() } }
        if (missing().isEmpty()) startIfAllowed() else request.launch(missing().toTypedArray())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        page = intent.getIntExtra(EXTRA_PAGE, page)
    }

    private fun missing() = permissions.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private fun startIfAllowed() {
        val needed = setOf(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
        if (missing().any { it in needed }) return
        LinkService.start(this)
        askToIgnoreBatteryOptimisation()
        if (checkSelfPermission(Manifest.permission.BODY_SENSORS) == PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { runCatching { Health.register(this@MainActivity); Health.flush(this@MainActivity) } }
        }
    }

    /** Without this Samsung's battery manager stops the link service when the watch idles. */
    private fun askToIgnoreBatteryOptimisation() {
        val pm = getSystemService(android.os.PowerManager::class.java)
        if (pm.isIgnoringBatteryOptimizations(packageName)) return
        runCatching {
            startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    @Composable
    private fun Screen() {
        BackHandler(enabled = page != PAGE_HOME) { page = PAGE_HOME }
        val listState = rememberScalingLazyListState()
        LaunchedEffect(page) { listState.scrollToItem(0) }
        Scaffold(
            timeText = { TimeText() },
            positionIndicator = { PositionIndicator(scalingLazyListState = listState) },
            modifier = Modifier.background(Color.Black).background(Brush.radialGradient(
                listOf(Color(0xFF2A1F6B), Color(0xFF0B1F33), Color.Black), radius = 420f)),
        ) {
            ScalingLazyColumn(
                state = listState,
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                when (page) {
                    PAGE_MUSIC -> musicPage()
                    PAGE_CAMERA -> cameraPage()
                    PAGE_FIND -> findPage()
                    PAGE_SETTINGS -> settingsPage()
                    PAGE_WORKOUT -> workoutPage()
                    else -> homePage()
                }
            }
        }
    }

    // --- Home ---

    private fun ScalingLazyListScope.homePage() {
        item { HeroRing() }
        item { PairingOrNothing() }
        item { ClockCard() }
        item { TodayGlance() }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Launcher(R.drawable.ic_run, "Workout", Good, Color(0xFF0E8F5A)) { page = PAGE_WORKOUT }
                Launcher(R.drawable.ic_health, "Health", Color(0xFFFF5C7A), Color(0xFFB0306A)) { HealthDepthActivity.launch(this@MainActivity) }
                Launcher(R.drawable.ic_music, "Music", Accent, Color(0xFFB04CFF)) { page = PAGE_MUSIC }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Launcher(R.drawable.ic_camera, "Camera", Accent2, Color(0xFF1E5BB8)) { page = PAGE_CAMERA }
                Launcher(R.drawable.ic_phone, "Phone", Color(0xFF1DB954), Color(0xFF0E8A3E)) {
                    // The watch's own Samsung Phone app calls through the iPhone over hands-free;
                    // fall back to our dialer only if it is missing.
                    val samsung = packageManager.getLaunchIntentForPackage("com.samsung.android.dialer")
                    startActivity(samsung ?: Intent(this@MainActivity, CallsActivity::class.java))
                }
                Launcher(R.drawable.ic_find, "Find", Wait, Color(0xFFFF7A2E)) { page = PAGE_FIND }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Launcher(R.drawable.ic_grid, "Extras", Color(0xFF5B6CFF), Color(0xFF2E3AA8)) { ExtrasActivity.open(this@MainActivity, ExtrasActivity.PAGE_HOME) }
                Launcher(R.drawable.ic_tune, "Settings", Color(0xFF8E96B8), Color(0xFF3A3F5C)) { page = PAGE_SETTINGS }
            }
        }
    }

    /** Weather and the next calendar event from the iPhone in one card; hidden when neither is known. */
    @Composable
    private fun TodayGlance() {
        val w by LinkService.weather.collectAsState()
        val events by LinkService.events.collectAsState()
        val next = events.firstOrNull { it.end > System.currentTimeMillis() }
        if (w == null && next == null) return
        val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF1E3A8A), Color(0xFF0E7490))))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            w?.let { weather ->
                Text(weatherSymbol(weather.code), fontSize = 22.sp)
                Spacer(Modifier.size(6.dp))
                Text("${weather.tempC.roundToInt()}°", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Spacer(Modifier.size(10.dp))
            }
            Column(Modifier.weight(1f)) {
                if (next != null) {
                    Text(if (next.allDay) "All day" else fmt.format(Date(next.start)),
                        style = MaterialTheme.typography.caption3, color = Color.White.copy(alpha = 0.75f))
                    Text(next.title.ifEmpty { "Event" }, style = MaterialTheme.typography.caption2, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                } else w?.let { weather ->
                    Text("H ${weather.highC.roundToInt()}° · L ${weather.lowC.roundToInt()}°", style = MaterialTheme.typography.caption3,
                        color = Color.White.copy(alpha = 0.85f))
                    Text(weather.place.ifEmpty { "Weather" }, style = MaterialTheme.typography.caption2, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    @Composable
    private fun PairingOrNothing() {
        val pairingUntil by LinkService.pairingUntil.collectAsState()
        val hasPhone by LinkService.hasPhone.collectAsState()
        when {
            pairingUntil > 0 -> PairingCard(pairingUntil) { LinkService.cancelPairing() }
            !hasPhone -> Chip(
                onClick = { LinkService.openPairing() },
                label = { Text("Pair iPhone") },
                secondaryLabel = { Text("Start here") },
                colors = ChipDefaults.gradientBackgroundChipColors(startBackgroundColor = Accent, endBackgroundColor = Accent2),
                modifier = Modifier.fillMaxWidth(),
            )
            else -> Spacer(Modifier.height(0.dp))
        }
    }

    /** Apps can't set the system clock, so point the user at Date & time when it's wrong. */
    @Composable
    private fun ClockCard() {
        val skew by LinkService.clockSkew.collectAsState()
        val zone by LinkService.zoneMismatch.collectAsState()
        if (skew == 0L && zone.isEmpty()) return
        val minutes = kotlin.math.abs(skew) / 60_000
        val off = when {
            skew == 0L -> "Time zone differs from iPhone ($zone)"
            minutes >= 60 * 24 -> "Off by ${minutes / (60 * 24)} days"
            minutes >= 60 -> "Off by ${minutes / 60} h"
            else -> "Off by $minutes min"
        }
        Chip(
            onClick = { open(Intent(Settings.ACTION_DATE_SETTINGS)) },
            label = { Text("Watch time is wrong") },
            secondaryLabel = { Text("$off · Tap to fix", maxLines = 2) },
            colors = ChipDefaults.chipColors(backgroundColor = Color(0xFF8A3B12)),
            modifier = Modifier.fillMaxWidth(),
        )
    }

    @Composable
    private fun PhoneSummary() {
        val battery by LinkService.phoneBattery.collectAsState()
        val ancs by AppleClient.connected.collectAsState()
        val status by LinkService.statusFlow().collectAsState()
        if (status != LinkService.Status.CONNECTED) return
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("iPhone", style = MaterialTheme.typography.caption2, color = Dim)
                Text(battery?.let { "${it.percent}%" + if (it.charging) " ⚡" else "" } ?: "—",
                    fontSize = 18.sp, fontWeight = FontWeight.SemiBold, color = Color.White)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Notifications", style = MaterialTheme.typography.caption3, color = Dim)
                Text(if (ancs) "On" else "Off", style = MaterialTheme.typography.caption2,
                    color = if (ancs) Good else Wait)
            }
        }
    }

    @Composable
    private fun WeatherCard() {
        val w by LinkService.weather.collectAsState()
        val weather = w ?: return
        Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
                .background(Brush.linearGradient(listOf(Color(0xFF1E5BB8), Color(0xFF2ED1DB))))
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(weatherSymbol(weather.code), fontSize = 26.sp)
            Spacer(Modifier.size(10.dp))
            Column(Modifier.weight(1f)) {
                Text("${weather.tempC.roundToInt()}°", fontSize = 20.sp, fontWeight = FontWeight.Bold, color = Color.White)
                Text(weather.place.ifEmpty { "Weather" }, style = MaterialTheme.typography.caption3,
                    color = Color.White.copy(alpha = 0.85f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text("H ${weather.highC.roundToInt()}°\nL ${weather.lowC.roundToInt()}°", style = MaterialTheme.typography.caption3,
                color = Color.White, textAlign = TextAlign.End)
        }
    }

    @Composable
    private fun AgendaCard() {
        val events by LinkService.events.collectAsState()
        val upcoming = events.filter { it.end > System.currentTimeMillis() }.take(3)
        if (upcoming.isEmpty()) return
        val fmt = remember { DateFormat.getTimeInstance(DateFormat.SHORT) }
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Color.White.copy(alpha = 0.08f))
                .padding(horizontal = 14.dp, vertical = 10.dp),
        ) {
            Text("Up next", style = MaterialTheme.typography.caption2, color = Accent2)
            for (e in upcoming) {
                Row(Modifier.padding(top = 4.dp)) {
                    Text(if (e.allDay) "All day" else fmt.format(Date(e.start)),
                        style = MaterialTheme.typography.caption3, color = Dim, modifier = Modifier.size(width = 48.dp, height = 16.dp))
                    Text(e.title.ifEmpty { "Event" }, style = MaterialTheme.typography.caption2, color = Color.White,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }

    // --- Music ---

    private fun ScalingLazyListScope.musicPage() {
        item { PageTitle("Music") }
        item { MusicControls() }
        item { ExtrasEntryChip(ExtrasActivity.PAGE_MEDIA, "More controls", "Seek, like, offline music") }
    }

    @Composable
    private fun MusicControls() {
        val np by AppleClient.nowPlaying.collectAsState()
        val ancs by AppleClient.connected.collectAsState()
        Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.fillMaxWidth()) {
            Text(np.title.ifEmpty { if (np.active) np.player else "Nothing playing" }, fontWeight = FontWeight.SemiBold,
                color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 16.dp))
            Text(np.artist.ifEmpty { if (ancs) "Play something on your iPhone" else "Waiting for iPhone" },
                style = MaterialTheme.typography.caption2, color = Dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallRound("⏮") { LinkService.media(Ams.CMD_PREVIOUS) }
                Button(onClick = { LinkService.media(Ams.CMD_TOGGLE) }, modifier = Modifier.size(56.dp),
                    colors = ButtonDefaults.buttonColors(backgroundColor = Accent)) {
                    Text(if (np.playing) "❚❚" else "▶", fontSize = 18.sp, color = Color.White)
                }
                SmallRound("⏭") { LinkService.media(Ams.CMD_NEXT) }
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                SmallRound("−") { LinkService.media(Ams.CMD_VOLUME_DOWN) }
                SmallRound("+") { LinkService.media(Ams.CMD_VOLUME_UP) }
            }
        }
    }

    // --- Camera ---

    private fun ScalingLazyListScope.cameraPage() {
        item { PageTitle("Camera remote") }
        item { CameraPreviewBox() }
        item { CameraControls() }
        item {
            val remote by HidShutter.connected.collectAsState()
            val status by LinkService.statusFlow().collectAsState()
            ShutterButton(enabled = status == LinkService.Status.CONNECTED || remote) { LinkService.sendShutter() }
        }
        item {
            val remote by HidShutter.connected.collectAsState()
            Text(if (remote) "Works in the iPhone Camera app" else "Open the camera in Wear OS Bridge on your iPhone",
                style = MaterialTheme.typography.caption3, color = Dim, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 20.dp))
        }
    }

    @Composable
    private fun CameraPreviewBox() {
        val frame by CameraRemote.frame.collectAsState()
        val open by CameraRemote.open.collectAsState()
        androidx.compose.runtime.DisposableEffect(Unit) {
            CameraRemote.view(true)
            onDispose { CameraRemote.view(false) }
        }
        val bmp = frame
        if (bmp != null) {
            androidx.compose.foundation.Image(bmp.asImageBitmap(), contentDescription = "iPhone camera preview",
                modifier = Modifier.size(140.dp).clip(RoundedCornerShape(16.dp)),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        } else if (open) {
            Text("Loading preview…", style = MaterialTheme.typography.caption3, color = Dim)
        }
    }

    @Composable
    private fun CameraControls() {
        val open by CameraRemote.open.collectAsState()
        val timer by CameraRemote.timer.collectAsState()
        if (!open) return
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            SmallRound("⟲") { CameraRemote.command("flip") }
            SmallRound(if (timer == 0) "⏱" else "${timer}s") { CameraRemote.command("timer") }
        }
    }

    // --- Workout ---

    private fun ScalingLazyListScope.workoutPage() {
        item { PageTitle("Workout") }
        item { WorkoutPanel() }
    }

    @Composable
    private fun WorkoutPanel() {
        val live by Workouts.live.collectAsState()
        var error by remember { mutableStateOf<String?>(null) }
        val current = live
        if (current == null) {
            // Warm up GPS and heart rate while a workout is being picked.
            LaunchedEffect(Unit) { Workouts.warmUp(this@MainActivity) }
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val tints = listOf(Good, Accent2, Wait, Color(0xFFB04CFF), Color(0xFF8E96B8))
                for ((i, k) in Workouts.Kind.entries.withIndex()) Chip(
                    onClick = { lifecycleScope.launch { error = Workouts.start(this@MainActivity, k) } },
                    label = { Text(k.label, fontWeight = FontWeight.SemiBold) },
                    secondaryLabel = { Text(if (k == Workouts.Kind.OTHER) "Heart rate and calories" else "GPS route, heart rate", maxLines = 1) },
                    icon = {
                        Box(Modifier.size(30.dp).clip(CircleShape).background(tints[i]), contentAlignment = Alignment.Center) {
                            Icon(painterResource(R.drawable.ic_run), contentDescription = null, tint = Color.White, modifier = Modifier.size(18.dp))
                        }
                    },
                    colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, style = MaterialTheme.typography.caption3, color = Wait, textAlign = TextAlign.Center) }
                Chip(
                    onClick = { RestTimerActivity.open(this@MainActivity) },
                    label = { Text("Rest timer", fontWeight = FontWeight.SemiBold) },
                    secondaryLabel = { Text("Gym sets: 1 to 3 min", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
                )
                Chip(
                    onClick = { IntervalActivity.open(this@MainActivity) },
                    label = { Text("Intervals", fontWeight = FontWeight.SemiBold) },
                    secondaryLabel = { Text("Work and rest rounds", maxLines = 1) },
                    colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
                )
                Text("Saved to Apple Health with your route", style = MaterialTheme.typography.caption3, color = Dim,
                    textAlign = TextAlign.Center)
            }
            return
        }
        var now by remember { mutableStateOf(android.os.SystemClock.elapsedRealtime()) }
        LaunchedEffect(Unit) { while (true) { delay(1000); now = android.os.SystemClock.elapsedRealtime() } }
        // Active time (excludes pauses); `now` ticks to recompose each second.
        val secs = if (now > 0) Workouts.activeMs() / 1000 else 0
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(current.kind.label + if (current.gps) " · GPS" else "", style = MaterialTheme.typography.caption2, color = Good)
            Text("%d:%02d:%02d".format(secs / 3600, secs / 60 % 60, secs % 60), fontSize = 28.sp,
                fontWeight = FontWeight.Bold, color = Color.White)
            val miles = Units.miles(this@MainActivity)
            Text("♥ ${current.hr.toInt().takeIf { it > 0 } ?: "--"}   ${Units.formatDistance(current.distM, miles)}   ${current.kcal.toInt()} kcal",
                style = MaterialTheme.typography.caption2, color = Color.White)
            if (current.gps) Text(Units.formatPace(secs.toDouble(), current.distM, miles),
                style = MaterialTheme.typography.caption3, color = Dim)
            WorkoutExtras.Controls(current,
                onPause = { lifecycleScope.launch { Workouts.pause(this@MainActivity) } },
                onResume = { lifecycleScope.launch { Workouts.resume(this@MainActivity) } },
                onLap = { lifecycleScope.launch { Workouts.lap(this@MainActivity) } })
            Spacer(Modifier.height(8.dp))
            Button(onClick = { lifecycleScope.launch { Workouts.stop(this@MainActivity) } },
                colors = ButtonDefaults.buttonColors(backgroundColor = Color(0xFFE5484D))) { Text("End") }
        }
    }

    // --- Find ---

    private fun ScalingLazyListScope.findPage() {
        item { PageTitle("Find iPhone") }
        item {
            val finding by LinkService.findingPhone.collectAsState()
            val status by LinkService.statusFlow().collectAsState()
            val ok = status == LinkService.Status.CONNECTED
            val pulse by rememberInfiniteTransition(label = "ring").animateFloat(
                1f, 1.12f, infiniteRepeatable(tween(600), RepeatMode.Reverse), label = "ring")
            val colors = if (finding) listOf(Color(0xFFFF5A5F), Color(0xFFB0185E)) else listOf(Wait, Color(0xFFFF7A2E))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Box(
                    Modifier.size(96.dp).scale(if (finding) pulse else 1f).clip(CircleShape)
                        .background(if (ok) Brush.linearGradient(colors) else Brush.linearGradient(listOf(Color(0xFF3A3F5C), Color(0xFF262A45))))
                        .clickable(enabled = ok, onClickLabel = if (finding) "Stop" else "Ring") { LinkService.findPhone(!finding) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(painterResource(R.drawable.ic_find), contentDescription = null, tint = Color.White, modifier = Modifier.size(30.dp))
                        Text(if (finding) "Stop" else "Ring", fontWeight = FontWeight.Bold, color = Color.White)
                    }
                }
                if (!ok) Text("iPhone not connected", style = MaterialTheme.typography.caption3, color = Wait,
                    modifier = Modifier.padding(top = 4.dp))
            }
        }
        item {
            Text("Your iPhone plays a sound, even on silent if Wear OS Bridge is allowed to send alerts.",
                style = MaterialTheme.typography.caption3, color = Dim, textAlign = TextAlign.Center,
                modifier = Modifier.padding(horizontal = 20.dp))
        }
    }

    // --- Settings ---

    private fun ScalingLazyListScope.settingsPage() {
        item { PageTitle("Settings") }
        item { Toggle("iPhone notifications", WatchSettings.NOTIFICATIONS) }
        item { Toggle("Incoming calls", WatchSettings.CALLS) }
        item { Toggle("Clear on iPhone too", WatchSettings.CLEAR_ON_IPHONE) }
        item { Toggle("Music controls", WatchSettings.MUSIC) }
        item { Toggle("iPhone left behind", WatchSettings.LEFT_BEHIND) }
        item { PhoneModeChip() }
        item { UnitsChip() }
        item { SectionLabel("Let iPhone change") }
        item { PermissionChips() }
        item { SectionLabel("Phone") }
        item { PhoneChips() }
        item { SectionLabel("Software update") }
        item { UpdateChip() }
        item { AboutText() }
    }

    @Composable
    private fun Toggle(label: String, key: String) {
        val context = LocalContext.current
        val version by WatchSettings.changes.collectAsState()
        val on = remember(version) { WatchSettings.enabled(context, key) }
        ToggleChip(
            checked = on,
            onCheckedChange = { WatchSettings.set(context, key, if (it) 1 else 0) },
            label = { Text(label) },
            toggleControl = { androidx.wear.compose.material.Icon(
                imageVector = ToggleChipDefaults.switchIcon(on), contentDescription = if (on) "On" else "Off") },
            modifier = Modifier.fillMaxWidth(),
        )
    }

    /** iPhone / Android switch: on Android the iPhone stays linked but sends nothing to the screen. */
    @Composable
    private fun PhoneModeChip() {
        val context = LocalContext.current
        val version by WatchSettings.changes.collectAsState()
        val android = remember(version) { WatchSettings.androidMode(context) }
        Chip(
            onClick = { WatchSettings.set(context, WatchSettings.PHONE_MODE, if (android) 0 else 1) },
            label = { Text(if (android) "Using Android phone" else "Using iPhone") },
            secondaryLabel = { Text(if (android) "Tap to switch back to iPhone" else "Tap to quiet the iPhone", maxLines = 1) },
            colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
        )
    }

    @Composable
    private fun UnitsChip() {
        val context = LocalContext.current
        val version by WatchSettings.changes.collectAsState()
        val miles = remember(version) { WatchSettings.miles(context) }
        Chip(
            onClick = { WatchSettings.set(context, WatchSettings.UNITS, if (miles) 0 else 1) },
            label = { Text("Distance") },
            secondaryLabel = { Text(if (miles) "Miles" else "Kilometres") },
            colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
        )
    }

    @Composable
    private fun UpdateChip() {
        val st by Updater.state.collectAsState()
        val (label, sub) = when (val u = st) {
            Updater.State.Idle -> "Check for update" to "Version ${BuildConfig.VERSION_NAME} · needs Wi-Fi"
            Updater.State.Checking -> "Checking…" to "GitHub Releases"
            is Updater.State.UpToDate -> "Up to date" to "Version ${u.version}"
            is Updater.State.Available -> "Install ${u.release.version}" to "Tap to download and install"
            is Updater.State.Downloading -> "Downloading ${u.percent}%" to "Keep the watch on Wi-Fi"
            Updater.State.Installing -> "Installing…" to "Confirm on the watch"
            is Updater.State.Failed -> "Try again" to u.message
        }
        Chip(
            onClick = {
                when (val u = st) {
                    is Updater.State.Available -> lifecycleScope.launch { Updater.install(this@MainActivity, u.release) }
                    Updater.State.Checking, is Updater.State.Downloading, Updater.State.Installing -> Unit
                    else -> lifecycleScope.launch { Updater.check(this@MainActivity) }
                }
            },
            label = { Text(label) },
            secondaryLabel = { Text(sub, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
        )
    }

    @Composable
    private fun PermissionChips() {
        val context = LocalContext.current
        var tick by remember { mutableIntStateOf(0) }
        LaunchedEffect(Unit) { while (true) { delay(2000); tick++ } }
        val system = remember(tick) { WatchSettings.canWriteSystem(context) }
        val dnd = remember(tick) { WatchSettings.canChangeDnd(context) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Chip(
                onClick = { open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))) },
                label = { Text("Brightness & timeout") },
                secondaryLabel = { Text(if (system) "Allowed" else "Tap to allow") },
                colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
            )
            Chip(
                onClick = { open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)) },
                label = { Text("Do Not Disturb") },
                secondaryLabel = { Text(if (dnd) "Allowed" else "Tap to allow") },
                colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
            )
        }
    }

    private fun open(intent: Intent) {
        runCatching { startActivity(intent) }
    }

    @Composable
    private fun PhoneChips() {
        val hasPhone by LinkService.hasPhone.collectAsState()
        val pairingUntil by LinkService.pairingUntil.collectAsState()
        var confirmForget by remember { mutableStateOf(false) }
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (hasPhone && pairingUntil == 0L) Chip(
                onClick = { LinkService.openPairing(); page = PAGE_HOME },
                label = { Text("Pair new phone") },
                secondaryLabel = { Text("Replaces this iPhone") },
                colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
            )
            Chip(
                onClick = { confirmForget = true },
                label = { Text("Forget iPhone") },
                secondaryLabel = { Text(if (hasPhone) "Stops syncing" else "Clears old pairings") },
                colors = ChipDefaults.secondaryChipColors(), modifier = Modifier.fillMaxWidth(),
            )
        }
        Dialog(showDialog = confirmForget, onDismissRequest = { confirmForget = false }) {
            Alert(
                title = { Text("Forget iPhone?", textAlign = TextAlign.Center) },
                negativeButton = {
                    Button(onClick = { confirmForget = false }, colors = ButtonDefaults.secondaryButtonColors()) { Text("✕") }
                },
                positiveButton = {
                    Button(onClick = { LinkService.forgetPhone(this@MainActivity); confirmForget = false }) { Text("✓") }
                },
            ) {
                Text("Notifications and health sync stop until you pair again.", textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.body2)
            }
        }
    }

    @Composable
    private fun AboutText() {
        Text("Wear OS Bridge ${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.caption3, color = Dim,
            modifier = Modifier.padding(top = 8.dp, bottom = 24.dp))
    }

    @Composable
    private fun NavChip(label: String, secondary: String, dot: Color, onClick: () -> Unit) {
        Chip(
            onClick = onClick,
            label = { Text(label) },
            secondaryLabel = { Text(secondary, maxLines = 1, overflow = TextOverflow.Ellipsis) },
            icon = { Box(Modifier.size(10.dp).clip(CircleShape).background(dot)) },
            colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

/** Round status hero: the arc is the iPhone's battery, the glow shows the link state. */
@Composable
private fun HeroRing() {
    val status by LinkService.statusFlow().collectAsState()
    val battery by LinkService.phoneBattery.collectAsState()
    val ancs by AppleClient.connected.collectAsState()
    val pending by LinkService.pending.collectAsState()
    val connected = status == LinkService.Status.CONNECTED
    val level by animateFloatAsState((battery?.percent ?: 0) / 100f, label = "level")
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(
        0.35f, 0.8f, infiniteRepeatable(tween(1600), RepeatMode.Reverse), label = "glow")
    val glow = if (connected) Accent2 else Accent
    val spin by rememberInfiniteTransition(label = "spin").animateFloat(
        0f, 360f, infiniteRepeatable(tween(2400, easing = androidx.compose.animation.core.LinearEasing)), label = "spin")
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.padding(top = 24.dp).size(104.dp)) {
        Canvas(Modifier.fillMaxSize()) {
            val w = 7.dp.toPx()
            drawCircle(Brush.radialGradient(listOf(glow.copy(alpha = 0.30f * pulse), Color.Transparent)))
            drawArc(Color.White.copy(alpha = 0.10f), 0f, 360f, false, style = Stroke(w))
            if (!connected) drawArc(Brush.sweepGradient(listOf(Color.Transparent, Accent, Accent2)),
                spin, 110f, false, style = Stroke(w, cap = StrokeCap.Round))
            if (connected && battery != null) drawArc(
                Brush.sweepGradient(listOf(Accent2, Accent, Color(0xFFB04CFF), Accent2)),
                -90f, 360f * level, false, style = Stroke(w, cap = StrokeCap.Round))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("WEAR OS BRIDGE", fontSize = 7.sp, letterSpacing = 1.6.sp, fontWeight = FontWeight.Bold, color = Accent2)
            val pct = battery?.percent
            if (connected && pct != null) Text("$pct%", fontSize = 26.sp, fontWeight = FontWeight.Bold, color = Color.White)
            else Icon(painterResource(R.drawable.ic_stat_iphone), contentDescription = null, tint = Color.White,
                modifier = Modifier.padding(vertical = 4.dp).size(26.dp))
            Text(if (battery?.charging == true && connected) "iPhone ⚡" else "iPhone",
                style = MaterialTheme.typography.caption3, color = Dim)
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 3.dp)) {
                Box(Modifier.size(6.dp).clip(CircleShape).background(if (connected) Good else Wait))
                Spacer(Modifier.size(4.dp))
                Text(when (status) {
                    LinkService.Status.CONNECTED -> if (ancs) "Linked · alerts on" else "Linked"
                    LinkService.Status.WAITING -> "Waiting"
                    LinkService.Status.STOPPED -> "Allow permissions"
                }, fontSize = 10.sp, color = Color.White.copy(alpha = 0.85f))
            }
        }
    }
    if (pending > 0) Text(if (connected) "Syncing $pending to Health" else "$pending waiting for iPhone",
        style = MaterialTheme.typography.caption3, color = Accent2, modifier = Modifier.padding(top = 4.dp))
    }
}

/** Round gradient launcher with a caption. */
@Composable
private fun Launcher(icon: Int, label: String, from: Color, to: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(48.dp).clip(CircleShape).background(Brush.linearGradient(listOf(from, to)))
            .clickable(onClickLabel = label, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), contentDescription = label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Text(label, fontSize = 10.sp, color = Color.White.copy(alpha = 0.8f), modifier = Modifier.padding(top = 2.dp))
    }
}

@Composable
private fun StatusHeader() {
    val status by LinkService.statusFlow().collectAsState()
    val pending by LinkService.pending.collectAsState()
    val connected = status == LinkService.Status.CONNECTED
    val dot by animateColorAsState(if (connected) Good else Wait, label = "dot")
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(top = 24.dp)) {
        Text("Wear OS Bridge", fontWeight = FontWeight.SemiBold, fontSize = 15.sp, color = Color.White)
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
            Box(Modifier.size(8.dp).clip(CircleShape).background(dot))
            Spacer(Modifier.size(6.dp))
            Text(
                when (status) {
                    LinkService.Status.CONNECTED -> "iPhone connected"
                    LinkService.Status.WAITING -> "Waiting for iPhone"
                    LinkService.Status.STOPPED -> "Allow permissions"
                },
                style = MaterialTheme.typography.caption2,
                color = Color.White.copy(alpha = 0.8f),
            )
        }
        if (pending > 0) {
            Text(if (connected) "Syncing $pending to Apple Health" else "$pending waiting for iPhone",
                style = MaterialTheme.typography.caption3, color = Accent2)
        }
    }
}

@Composable
private fun PairingCard(until: Long, onCancel: () -> Unit) {
    var now by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(until) {
        while (System.currentTimeMillis() < until) { now = System.currentTimeMillis(); delay(1000) }
    }
    val seconds = ((until - now) / 1000).coerceAtLeast(0)
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(24.dp))
            .background(Brush.linearGradient(listOf(Accent, Accent2)))
            .padding(12.dp),
    ) {
        Text("Ready to pair", fontWeight = FontWeight.SemiBold, color = Color.White)
        Text("On your iPhone: Wear OS Bridge → Find my watch. Check the codes match.",
            style = MaterialTheme.typography.caption3, color = Color.White, textAlign = TextAlign.Center)
        Text("${seconds / 60}:${"%02d".format(seconds % 60)}", style = MaterialTheme.typography.caption2,
            color = Color.White.copy(alpha = 0.85f), modifier = Modifier.padding(top = 4.dp))
        Chip(onClick = onCancel, label = { Text("Cancel") }, colors = ChipDefaults.secondaryChipColors(),
            modifier = Modifier.padding(top = 6.dp))
    }
}

@Composable
private fun SmallRound(symbol: String, onClick: () -> Unit) {
    Button(onClick = onClick, modifier = Modifier.size(40.dp), colors = ButtonDefaults.secondaryButtonColors()) {
        Text(symbol, fontSize = 16.sp, color = Color.White)
    }
}

/** WMO weather code (as sent by the iPhone app) to a symbol. */
internal fun weatherSymbol(code: Int) = when (code) {
    0 -> "☀️"
    1, 2 -> "⛅"
    3 -> "☁️"
    45, 48 -> "🌫️"
    in 51..67, in 80..82 -> "🌧️"
    in 71..77, 85, 86 -> "❄️"
    in 95..99 -> "⛈️"
    else -> "🌡️"
}

/** Big circular shutter with a ring that pulses on press. */
@Composable
private fun ShutterButton(enabled: Boolean, onClick: () -> Unit) {
    var pressed by remember { mutableStateOf(false) }
    val scale by animateFloatAsState(if (pressed) 0.9f else 1f, label = "press")
    LaunchedEffect(pressed) {
        if (pressed) { delay(120); pressed = false }
    }
    Button(
        onClick = { pressed = true; onClick() },
        enabled = enabled,
        modifier = Modifier
            .size(96.dp)
            .scale(scale)
            .semantics { contentDescription = "Take photo" },
        colors = ButtonDefaults.buttonColors(backgroundColor = Color.Transparent,
            disabledBackgroundColor = Color.Transparent),
    ) {
        Canvas(Modifier.size(96.dp)) {
            val ring = Brush.sweepGradient(listOf(Accent, Accent2, Accent))
            drawCircle(brush = ring, radius = size.minDimension / 2 - 4.dp.toPx(),
                style = Stroke(width = 5.dp.toPx()), alpha = if (enabled) 1f else 0.3f)
            drawCircle(color = Color.White.copy(alpha = if (enabled) 1f else 0.25f),
                radius = size.minDimension / 2 - 14.dp.toPx())
        }
    }
}
