package nz.galaxybridge.watch

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.os.ParcelUuid
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.VibrationEffect

import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Hosts the GBLink GATT service. Both characteristics require an encrypted link, so the
 * Bluetooth stack forces LE pairing (with on-screen confirmation) before any data flows.
 * Only one phone, the first one that pairs, is trusted until the user forgets it.
 */
@SuppressLint("MissingPermission") // Permissions are checked in MainActivity before starting.
class LinkService : Service() {

    enum class Status { STOPPED, WAITING, CONNECTED }

    companion object {
        private const val TAG = "GBLink"
        private const val CHANNEL = "link"
        private const val PREFS = "link"
        private const val KEY_TRUSTED = "trustedPhone"

        val status = MutableStateFlow(Status.STOPPED)
        val pending = MutableStateFlow(0)
        @Volatile private var instance: LinkService? = null

        fun start(context: Context) {
            context.startForegroundService(Intent(context, LinkService::class.java))
        }

        /** The running service, or null. Used by helpers that need its context after a callback. */
        fun current(): LinkService? = instance

        /** The bonded iPhone, when connected — for call control (HFP) and audio routing. */
        fun phoneDevice(): BluetoothDevice? = instance?.let { if (it.subscribed) it.phone else null }

        /** Prefers the Bluetooth remote (works in the iPhone Camera app); falls back to GBLink. */
        fun sendShutter() {
            val service = instance ?: return
            if (!service.hid.press()) service.send(WatchMessages.shutter())
        }

        val battery = MutableStateFlow<Int?>(null)

        /** Epoch ms until which a new phone may pair; 0 when closed. */
        val pairingUntil = MutableStateFlow(0L)
        val hasPhone = MutableStateFlow(false)
        private const val PAIRING_WINDOW_MS = 120_000L
        private const val FIND_ID = 4
        /** Batches in flight at once; the iPhone saves them to Apple Health concurrently. */
        private const val WINDOW = 6

        fun openPairing() = instance?.setPairingWindow(true)
        fun cancelPairing() = instance?.setPairingWindow(false)

        fun samplesQueued() = instance?.flushQueue()

        fun forgetPhone(context: Context) {
            context.getSharedPreferences(PREFS, MODE_PRIVATE).edit().remove(KEY_TRUSTED).apply()
            hasPhone.value = false
            instance?.apply { apple.close(); notifier.clearAll(); disconnectAll() }
            removeIPhoneBonds(context)
            // What came from that iPhone goes with it, so the next person to use the watch doesn't see it.
            PhoneInfo.clear(context)
            CallLog.clear(context)
            AppIcons.clear(context)
            val app = context.applicationContext
            Thread { CalendarMirror.remove(app); ContactsSync.remove(app) }.start()
        }

        /**
         * Deletes the watch's Bluetooth keys for any iPhone. Without this, an iPhone that has
         * forgotten the watch can't pair again: Android refuses a fresh pairing from a device it
         * still holds keys for. removeBond is a system API, so this may be refused; returns how
         * many were removed.
         */
        @SuppressLint("MissingPermission")
        fun removeIPhoneBonds(context: Context): Int {
            val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return 0
            val apple = "00000000-deca-fade-deca-deafdecacafe"
            var removed = 0
            for (d in runCatching { adapter.bondedDevices }.getOrDefault(emptySet())) {
                val isIPhone = d.name?.contains("iPhone", ignoreCase = true) == true ||
                    d.uuids?.any { it.toString().equals(apple, ignoreCase = true) } == true
                if (!isIPhone) continue
                val ok = runCatching { d.javaClass.getMethod("removeBond").invoke(d) as Boolean }
                    .onFailure { Log.w(TAG, "removeBond refused", it) }.getOrDefault(false)
                Log.i(TAG, "removeBond ${d.address.takeLast(5)}: $ok")
                if (ok) removed++
            }
            return removed
        }

        fun statusFlow(): StateFlow<Status> = status

        /** iPhone-side info the watch shows. */
        val phoneBattery = MutableStateFlow<PhoneMessage.PhoneBattery?>(null)
        val weather = MutableStateFlow<PhoneMessage.Weather?>(null)
        val events = MutableStateFlow<List<PhoneMessage.Event>>(emptyList())
        val findingWatch = MutableStateFlow(false)
        val findingPhone = MutableStateFlow(false)
        /** Phone clock minus watch clock in ms, when it's off by more than a minute; else 0. */
        val clockSkew = MutableStateFlow(0L)
        /** The iPhone's time zone when it differs from the watch's; else empty. */
        val zoneMismatch = MutableStateFlow("")

        fun performAction(uid: Int, positive: Boolean, dismissedOnly: Boolean = false) {
            val s = instance ?: return
            if (dismissedOnly && !WatchSettings.enabled(s, WatchSettings.CLEAR_ON_IPHONE)) return
            s.apple.perform(uid, positive)
            if (!dismissedOnly) s.notifier.remove(uid)
        }

        fun media(command: Int) = instance?.apple?.media(command)

        /** Sends a feature message if the iPhone is connected. Returns false otherwise. */
        fun sendFeature(type: String, body: org.json.JSONObject = org.json.JSONObject()): Boolean {
            val s = instance ?: return false
            if (s.phone == null || !s.subscribed) return false
            s.send(WatchMessages.feature(type, body))
            return true
        }

        fun connected() = instance?.let { it.phone != null && it.subscribed } == true

        fun findPhone(on: Boolean) {
            val s = instance ?: return
            findingPhone.value = on && status.value == Status.CONNECTED
            s.send(WatchMessages.findPhone(on))
        }

        fun stopFindingWatch() = instance?.ring(false)

    }

    private lateinit var manager: BluetoothManager
    private var server: BluetoothGattServer? = null
    private lateinit var toPhone: BluetoothGattCharacteristic
    private lateinit var queue: SampleQueue
    lateinit var hid: HidShutter
    lateinit var apple: AppleClient
    lateinit var notifier: PhoneNotifier
    private lateinit var media: MediaBridge
    private lateinit var steps: StepCounter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    private var phone: BluetoothDevice? = null
    private var subscribed = false
    private var mtu = 23
    private val assembler = GBLink.Assembler()

    /**
     * Guards [outbox], [notifyInFlight] and [inFlightBatches]. Messages are queued from the Bluetooth
     * threads, the main thread and workers; without it, the chunks of two messages could mix.
     */
    private val sendLock = Object()
    /** When the current link came up, or 0. */
    @Volatile private var connectedAt = 0L
    private val outbox = ArrayDeque<ByteArray>()
    private var notifyInFlight = false
    private val inFlightBatches = HashSet<String>()

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
        queue = SampleQueue(filesDir)
        pending.value = queue.size()
        PhoneInfo.load(this)
        startInForeground()
        manager = getSystemService(BluetoothManager::class.java)
        hasPhone.value = trustedAddress() != null
        openServer()
        advertise()
        hid = HidShutter(this) { getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TRUSTED, null) }
        hid.start()
        steps = StepCounter(this)
        steps.start()
        notifier = PhoneNotifier(this)
        apple = AppleClient(this,
            onNotification = { e, d, app -> if (Features.allowNotification(this, e, d, app)) notifier.post(e, d, app) },
            onRemoved = notifier::remove,
            onPhoneBattery = { pct ->
                PhoneBattery.fromService(pct)?.let { m ->
                    phoneBattery.value = m; PhoneInfo.save(this, m); Tiles.refresh(this)
                }
            })
        media = MediaBridge(this) { apple.media(it) }
        AppleClient.nowPlaying.onEach { media.update(nowPlayingShown()); Tiles.refresh(this) }.launchIn(scope)
        WatchSettings.changes.onEach {
            media.update(nowPlayingShown())
            // Switched to an Android phone: clear what the iPhone put on the watch. The link stays up.
            if (WatchSettings.androidMode(this)) notifier.clearAll()
            Tiles.refresh(this)
            sendStatus()
        }.launchIn(scope)
        AppleClient.connected.onEach { sendStatus() }.launchIn(scope)
        trustedDevice()?.let { apple.connect(it) }
        registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED))
        @Suppress("DEPRECATION")
        registerReceiver(faceReceiver, IntentFilter(Intent.ACTION_WALLPAPER_CHANGED).apply { addAction(Intent.ACTION_SCREEN_ON) })
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(bluetoothReceiver, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED))
        // Re-register passive health monitoring on every service start. MainActivity also does
        // this, but only when the user opens the watch app; an uninstall+reinstall wipes the
        // Health Services registration, so without this passive HR/steps/etc. would silently stop
        // syncing until the watch screen was next opened. Health Services dedups by service class,
        // so re-registering is harmless/idempotent.
        scope.launch(Dispatchers.IO) { runCatching { Health.register(this@LinkService) } }
        // Background readings / reminders tick (no alarm unless one of them is switched on).
        AutoLog.schedule(this)
        status.value = Status.WAITING
        CallsSafety.start(this)
        WaveD.onServiceCreate(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onDestroy() {
        CallsSafety.stop(this)
        WaveD.onServiceDestroy(this)
        scope.cancel()
        runCatching { unregisterReceiver(bondReceiver) }
        runCatching { unregisterReceiver(faceReceiver) }
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching { unregisterReceiver(bluetoothReceiver) }
        ring(false)
        dropPhone()
        handler.removeCallbacksAndMessages(null)
        apple.close()
        media.release()
        hid.stop()
        steps.stop()
        runCatching { manager.adapter?.bluetoothLeAdvertiser?.stopAdvertising(advertiseCallback) }
        server?.close()
        instance = null
        status.value = Status.STOPPED
        super.onDestroy()
    }

    /** AMS now-playing, or nothing while the watch is switched to an Android phone. */
    private fun nowPlayingShown() =
        if (WatchSettings.androidMode(this)) Ams.NowPlaying() else AppleClient.nowPlaying.value

    private fun startInForeground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "iPhone connection", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, CHANNEL)
            .setContentTitle("Wear OS Bridge")
            .setContentText("Keeping your iPhone connected")
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setOngoing(true)
            .build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
    }

    /**
     * Turning Bluetooth off (or airplane mode) ends the GATT server and the advertising, and Android
     * doesn't bring them back. Start again when it's on, or the iPhone could never reconnect.
     */
    private val bluetoothReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                BluetoothAdapter.STATE_TURNING_OFF, BluetoothAdapter.STATE_OFF -> {
                    dropPhone()
                    apple.close()
                    runCatching { server?.close() }
                    server = null
                    LinkService.status.value = Status.WAITING
                }
                BluetoothAdapter.STATE_ON -> {
                    Log.i(TAG, "Bluetooth is back on")
                    runCatching { server?.close() }
                    openServer()
                    advertise()
                    hid.start()
                    trustedDevice()?.let { apple.connect(it) }
                }
            }
        }
    }

    /** Forgets the connection and everything still queued for it. */
    private fun dropPhone() {
        phone = null
        subscribed = false
        mtu = 23
        synchronized(sendLock) {
            outbox.clear()
            notifyInFlight = false
            inFlightBatches.clear()
            sendLock.notifyAll()
        }
    }

    private fun openServer() {
        val service = BluetoothGattService(GBLink.SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        toPhone = BluetoothGattCharacteristic(
            GBLink.TO_PHONE,
            BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ_ENCRYPTED_MITM,
        ).apply {
            // MITM = authenticated pairing: both screens show a code the user must confirm.
            addDescriptor(BluetoothGattDescriptor(
                GBLink.CCCD,
                BluetoothGattDescriptor.PERMISSION_READ_ENCRYPTED_MITM or
                    BluetoothGattDescriptor.PERMISSION_WRITE_ENCRYPTED_MITM,
            ))
        }
        val toWatch = BluetoothGattCharacteristic(
            GBLink.TO_WATCH,
            // Advertise write-without-response too: it lets the iPhone skip a per-chunk ATT
            // round-trip (one connection interval each) on commands, which is the dominant
            // phone→watch latency. Still write-encrypted, so pairing is unchanged.
            BluetoothGattCharacteristic.PROPERTY_WRITE or BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE,
            BluetoothGattCharacteristic.PERMISSION_WRITE_ENCRYPTED_MITM,
        )
        service.addCharacteristic(toPhone)
        service.addCharacteristic(toWatch)
        server = manager.openGattServer(this, callback)?.also { it.addService(service) }
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartFailure(errorCode: Int) {
            Log.w(TAG, "advertising failed: $errorCode")
        }
    }

    private val handler = android.os.Handler(android.os.Looper.getMainLooper())
    private val closePairing = Runnable { setPairingWindow(false) }

    fun setPairingWindow(open: Boolean) {
        handler.removeCallbacks(closePairing)
        pairingUntil.value = if (open) System.currentTimeMillis() + PAIRING_WINDOW_MS else 0L
        if (open) handler.postDelayed(closePairing, PAIRING_WINDOW_MS)
        advertise()
    }

    private fun pairingOpen() = System.currentTimeMillis() < pairingUntil.value

    private fun advertise() {
        val advertiser = manager.adapter?.bluetoothLeAdvertiser ?: return
        runCatching { advertiser.stopAdvertising(advertiseCallback) } // throws while Bluetooth is switching off
        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(
                if (pairingOpen()) AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
                else AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setConnectable(true)
            .build()
        val data = AdvertiseData.Builder()
            .addServiceUuid(ParcelUuid(GBLink.SERVICE))
            .setIncludeDeviceName(false)
            .build()
        val scanResponse = AdvertiseData.Builder()
            .addServiceData(ParcelUuid(GBLink.SERVICE), GBLink.advert(pairingOpen(), shortName()))
            .build()
        runCatching { advertiser.startAdvertising(settings, data, scanResponse, advertiseCallback) }
            .onFailure { Log.w(TAG, "advertising failed", it) }
    }

    /** "Galaxy Watch4 Classic (A1B2)" → "A1B2", so the iPhone can tell watches apart. */
    private fun shortName(): String {
        val name = manager.adapter?.name.orEmpty()
        return Regex("\\(([^)]+)\\)").find(name)?.groupValues?.get(1) ?: name
    }

    private fun trustedDevice(): BluetoothDevice? =
        trustedAddress()?.let { a -> runCatching { manager.adapter.getRemoteDevice(a) }.getOrNull() }

    private fun trustedAddress(): String? =
        getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_TRUSTED, null)

    /**
     * A phone is trusted only if it's bonded and is either the saved phone or pairing while the
     * user has opened the pairing window on the watch. A new pairing replaces the old phone.
     */
    private fun isTrusted(device: BluetoothDevice): Boolean {
        val bond = device.bondState
        // iOS subscribes over the freshly encrypted link a moment before Android finishes the
        // key exchange. Refusing here made iOS hang up and abort the pairing, so while the user
        // has the pairing window open, accept the bonding phone and save it once it's bonded.
        if (bond == BluetoothDevice.BOND_BONDING && pairingOpen()) {
            bondingPhone = device
            return true
        }
        if (bond != BluetoothDevice.BOND_BONDED) return false
        if (trustedAddress() == device.address) return true
        if (!pairingOpen() && bondingPhone != device) return false
        bondingPhone = null
        val previous = phone
        getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(KEY_TRUSTED, device.address).apply()
        hasPhone.value = true
        setPairingWindow(false)
        if (previous != null && previous != device) server?.cancelConnection(previous)
        return true
    }

    /** Tells the iPhone when the watch face changes, so its picture of the watch matches. */
    private val faceReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val force = intent.action == Intent.ACTION_WALLPAPER_CHANGED
            handler.postDelayed({ WatchFaces.sendIfChanged(this@LinkService, force) }, 1500)
        }
    }

    /** Pushes the watch's own battery level to the phone whenever it changes (for the live card). */
    private var lastSentBattery = -1
    private var lastCharging: Boolean? = null
    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val pct = batteryPercent()
            battery.value = pct
            // Plugging in or unplugging changes "charging", which the iPhone needs for its
            // "watch is full" alert; battery messages only carry the level, so send a status.
            val charging = getSystemService(BatteryManager::class.java).isCharging
            if (lastCharging != null && lastCharging != charging && phone != null && subscribed) sendStatus()
            lastCharging = charging
            if (pct in 0..100 && pct != lastSentBattery && phone != null && subscribed) {
                lastSentBattery = pct
                send(WatchMessages.battery(pct))
            }
        }
    }

    /** A phone that subscribed while its pairing was still finishing. */
    private var bondingPhone: BluetoothDevice? = null

    private val bondReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(context: Context, intent: Intent) {
            @Suppress("DEPRECATION")
            val device = intent.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
            if (device != bondingPhone) return
            when (intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, BluetoothDevice.BOND_NONE)) {
                BluetoothDevice.BOND_BONDED -> {
                    Log.i(TAG, "pairing finished")
                    isTrusted(device)
                    if (phone == device && subscribed) { hid.connectToPhone(); apple.connect(device); CallAudio.connect(this@LinkService, device) }
                }
                BluetoothDevice.BOND_NONE -> {
                    Log.w(TAG, "pairing failed")
                    bondingPhone = null
                    if (phone == device) server?.cancelConnection(device)
                }
            }
        }
    }

    private val callback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice, status: Int, newState: Int) {
            if (newState == BluetoothProfile.STATE_DISCONNECTED && device == phone) {
                dropPhone()
                val up = if (connectedAt > 0) SystemClock.elapsedRealtime() - connectedAt else 0
                connectedAt = 0
                handler.postDelayed({ if (!connected() && hasPhone.value) LeftBehind.check(this@LinkService, up) }, LeftBehind.WAIT_MS)
                findingPhone.value = false
                LinkService.status.value = Status.WAITING
                // Re-advertise at once so the iPhone's pending reconnect can re-attach immediately
                // instead of waiting for the next advertise() trigger. Without this, a disconnect
                // on watch sleep/doze could leave the watch silent and the link cold for a while.
                handler.post { advertise() }
            }
        }

        override fun onMtuChanged(device: BluetoothDevice, mtu: Int) {
            if (device == phone || phone == null) this@LinkService.mtu = mtu
        }

        override fun onDescriptorWriteRequest(
            device: BluetoothDevice, requestId: Int, descriptor: BluetoothGattDescriptor,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val ok = descriptor.uuid == GBLink.CCCD && isTrusted(device)
            if (responseNeeded) {
                server?.sendResponse(device, requestId,
                    if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION, 0, null)
            }
            if (!ok) return
            phone = device
            subscribed = value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE)
            if (subscribed) {
                LinkService.status.value = Status.CONNECTED
                connectedAt = SystemClock.elapsedRealtime()
                LeftBehind.clear(this@LinkService)
                send(WatchMessages.hello(BuildConfig.VERSION_NAME))
                battery.value = batteryPercent()
                send(WatchMessages.battery(batteryPercent()))
                flushQueue()
                // Push any passive health data Health Services is still batching, so today's steps
                // and HR reach the phone now instead of on the system's slow delivery schedule.
                scope.launch(Dispatchers.IO) { Health.flush(this@LinkService) }
                sendStatus()
                Workouts.flush(this@LinkService)
                HealthDepth.onConnected(this@LinkService)
                // AppleClient belongs to the main thread; this callback runs on a Bluetooth one.
                if (device.bondState == BluetoothDevice.BOND_BONDED) handler.post {
                    if (phone != device) return@post
                    hid.connectToPhone()
                    apple.connect(device)
                    CallAudio.connect(this@LinkService, device)
                }
            }
        }

        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice, requestId: Int, characteristic: BluetoothGattCharacteristic,
            preparedWrite: Boolean, responseNeeded: Boolean, offset: Int, value: ByteArray,
        ) {
            val ok = characteristic.uuid == GBLink.TO_WATCH && device == phone && isTrusted(device) && !preparedWrite
            if (responseNeeded) {
                server?.sendResponse(device, requestId,
                    if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INSUFFICIENT_AUTHORIZATION, 0, null)
            }
            if (!ok) return
            apple.noteTraffic(value.size)
            val message = try {
                assembler.append(value)
            } catch (e: GBLink.FramingException) {
                Log.w(TAG, "dropped malformed chunk")
                null
            } ?: return
            when (val m = PhoneMessage.decode(message)) {
                is PhoneMessage.Ack -> {
                    queue.ack(m.batchId)
                    synchronized(sendLock) { inFlightBatches.remove(m.batchId) }
                    pending.value = queue.size()
                    flushQueue()
                }
                is PhoneMessage.Hello -> {
                    val skew = if (m.phoneTime > 0) m.phoneTime - System.currentTimeMillis() else 0
                    clockSkew.value = if (kotlin.math.abs(skew) > 60_000) skew else 0
                    zoneMismatch.value = m.timeZone.takeIf {
                        it.isNotEmpty() && java.util.TimeZone.getTimeZone(it).rawOffset != java.util.TimeZone.getDefault().rawOffset
                    }.orEmpty()
                }
                is PhoneMessage.Find -> ring(m.on)
                // A refused change (permission not granted) still replies, so the phone shows the real value.
                is PhoneMessage.Set -> if (!WatchSettings.set(this@LinkService, m.key, m.value)) sendStatus()
                PhoneMessage.GetStatus -> {
                    // The iPhone asks for status whenever it opens/foregrounds; flush passive health
                    // data then too, so the step/HR counts are current each time the user looks.
                    scope.launch(Dispatchers.IO) { Health.flush(this@LinkService) }
                    sendStatus()
                }
                is PhoneMessage.PhoneBattery -> { PhoneBattery.appReported(); phoneBattery.value = m; PhoneInfo.save(this@LinkService, m); Tiles.refresh(this@LinkService) }
                is PhoneMessage.Weather -> { weather.value = m; PhoneInfo.save(this@LinkService, m); Tiles.refresh(this@LinkService) }
                is PhoneMessage.Events -> { events.value = m.items; PhoneInfo.save(this@LinkService, m); Tiles.refresh(this@LinkService); scope.launch(Dispatchers.IO) { CalendarMirror.update(this@LinkService, m.items) } }
                is PhoneMessage.Raw -> Features.handle(this@LinkService, m.type, m.json)
                null -> Log.w(TAG, "rejected message from phone")
            }
        }

        override fun onNotificationSent(device: BluetoothDevice, status: Int) {
            synchronized(sendLock) { notifyInFlight = false; sendLock.notifyAll() }
            pump()
        }
    }

    fun send(message: ByteArray) {
        if (phone == null || !subscribed) return
        apple.noteTraffic(message.size)
        // ATT caps an attribute value at 512 bytes even when the MTU is 517.
        val chunks = GBLink.chunks(message, minOf(mtu - 3, 512))
        synchronized(sendLock) { outbox.addAll(chunks) }
        pump()
    }

    /**
     * For long transfers, on a worker thread: waits until most of what is queued has gone, so a big
     * file isn't all held in memory and other messages get a turn. False if the iPhone went away.
     */
    fun awaitRoom(maxChunks: Int = 200, timeoutMs: Long = 60_000): Boolean {
        val until = SystemClock.elapsedRealtime() + timeoutMs
        synchronized(sendLock) {
            while (outbox.size > maxChunks) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0 || !connected()) return false
                sendLock.wait(minOf(left, 1_000))
            }
        }
        return connected()
    }

    fun sendStatus() {
        val bm = getSystemService(BatteryManager::class.java)
        send(WatchMessages.status(WatchSettings.status(this, batteryPercent(), bm.isCharging)))
    }

    private var ringtone: Ringtone? = null

    /** "Find my watch": rings and vibrates until stopped here or on the iPhone. */
    fun ring(on: Boolean) {
        findingWatch.value = on
        val vibrator = vibrator()
        ringtone?.stop()
        ringtone = null
        vibrator.cancel()
        handler.removeCallbacks(stopRinging)
        if (!on) {
            getSystemService(NotificationManager::class.java).cancel(FIND_ID)
            return
        }
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 600, 400), 0))
        ringtone = RingtoneManager.getRingtone(this, RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM))?.apply {
            audioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build()
            isLooping = true
            play()
        }
        handler.postDelayed(stopRinging, 60_000)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("find", "Find my watch", NotificationManager.IMPORTANCE_HIGH))
        val screen = android.app.PendingIntent.getActivity(this, 1,
            Intent(this, AlertActivity::class.java).putExtra(AlertActivity.EXTRA_MODE, AlertActivity.MODE_FIND),
            android.app.PendingIntent.FLAG_IMMUTABLE)
        nm.notify(FIND_ID, Notification.Builder(this, "find")
            .setSmallIcon(R.drawable.ic_stat_iphone)
            .setContentTitle("Find my watch")
            .setContentText("Tap to stop")
            .setCategory(Notification.CATEGORY_ALARM)
            .setFullScreenIntent(screen, true)
            .setContentIntent(screen)
            .build())
    }

    private val stopRinging = Runnable { ring(false) }

    private fun pump() {
        val device = phone ?: return
        synchronized(sendLock) {
            if (notifyInFlight) return
            val next = outbox.removeFirstOrNull() ?: return
            notifyInFlight = true
            if (!notify(device, next)) {
                // Stack busy: retry shortly instead of stalling until the next reconnect.
                notifyInFlight = false
                outbox.addFirst(next)
                handler.removeCallbacks(pumpAgain)
                handler.postDelayed(pumpAgain, 50)
            }
        }
    }

    private val pumpAgain = Runnable { pump() }

    private fun notify(device: BluetoothDevice, value: ByteArray): Boolean {
        val s = server ?: return false
        return runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                s.notifyCharacteristicChanged(device, toPhone, false, value) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                toPhone.value = value
                @Suppress("DEPRECATION")
                s.notifyCharacteristicChanged(device, toPhone, false)
            }
        }.onFailure { Log.w(TAG, "notify failed", it) }.getOrDefault(false)
    }

    /** Sends up to [WINDOW] full batches at a time; the rest follow as acks arrive. */
    fun flushQueue() {
        if (phone == null || !subscribed) { pending.value = queue.size(); return }
        // Chosen and marked in one step, or two threads could send the same batch.
        val next = synchronized(sendLock) {
            if (inFlightBatches.size >= WINDOW) return
            queue.compact(exclude = inFlightBatches)
            queue.pending(limit = WINDOW - inFlightBatches.size, exclude = inFlightBatches)
                .onEach { inFlightBatches += it.first }
        }
        for ((id, items) in next) {
            send(WatchMessages.samples(id, items))
            // If the phone never acks (e.g. it dropped the message), make the batch eligible again.
            handler.postDelayed({ if (synchronized(sendLock) { inFlightBatches.remove(id) }) flushQueue() }, 30_000)
        }
        pending.value = queue.size()
    }

    private fun disconnectAll() {
        phone?.let { server?.cancelConnection(it) }
    }

    private fun batteryPercent(): Int =
        getSystemService(BatteryManager::class.java).getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
}
