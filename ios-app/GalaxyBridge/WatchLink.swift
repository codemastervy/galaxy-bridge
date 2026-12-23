import CoreBluetooth
import Foundation
import os
import UserNotifications
import WearLink

/// Connects to the Wear OS Bridge watch app over GBLink and keeps the connection alive,
/// including in the background (bluetooth-central mode + state restoration).
@MainActor
final class WatchLink: NSObject, ObservableObject {
    enum Status: Equatable {
        case notPaired
        case bluetoothOff
        case unauthorized
        case searching
        case connecting
        case connected
        /// iOS has an old bond for this watch that doesn't meet the security requirement.
        case needsRepair
    }

    @Published private(set) var status: Status = .searching
    @Published private(set) var watchBattery: Int?
    @Published private(set) var watchAppVersion: String?
    @Published private(set) var lastError: String?
    @Published private(set) var hasKnownWatch = UserDefaults.standard.string(forKey: WatchLink.knownPeripheralKey) != nil
    @Published private(set) var isPairing = false
    @Published private(set) var nearby: [NearbyWatch] = []
    @Published private(set) var watchStatus: WatchStatus?
    /// True while the watch is ringing for "Find my watch".
    @Published private(set) var findingWatch = false
    /// Signal strength of the live link in dBm, refreshed every 15 s while connected.
    @Published private(set) var rssi: Int?
    @Published private(set) var history: [ConnectionEvent] = ConnectionEvent.load()
    /// Alert when the watch has been out of reach for a minute.
    @Published var alertOnDisconnect = UserDefaults.standard.object(forKey: "alertOnDisconnect") as? Bool ?? true {
        didSet { UserDefaults.standard.set(alertOnDisconnect, forKey: "alertOnDisconnect") }
    }
    private var rssiTimer: Timer?
    private var subscribeRetries = 0

    struct NearbyWatch: Identifiable, Equatable {
        let id: UUID
        var name: String
        var rssi: Int
    }

    var onSamples: ((String, [HealthSample]) async -> Bool)?
    var onShutter: (() -> Void)?
    var onFindPhone: ((Bool) -> Void)?
    /// Feature messages from the watch (apps list, recordings, workouts…), as parsed JSON.
    var onFeature: ((String, [String: Any]) -> Void)?
    /// Called once the link is up so the app can push phone battery, weather and calendar.
    var onConnected: (() -> Void)?

    private static let restoreId = "nz.galaxybridge.watchlink"
    private static let knownPeripheralKey = "knownPeripheral"
    private let log = Logger(subsystem: "GalaxyBridge", category: "WatchLink")

    private var central: CBCentralManager!
    private var peripheral: CBPeripheral?
    private var toPhone: CBCharacteristic?
    private var toWatch: CBCharacteristic?
    private var assembler = GBLinkAssembler()
    private var pendingWrites: [Data] = []
    /// Where the next write is in `pendingWrites`; taking the first of a long array each time is slow.
    private var nextWrite = 0
    private var queuedWrites: Int { pendingWrites.count - nextWrite }

    /// The app's one link. Siri, Shortcuts, the Focus filter and Control Centre use it too, and may
    /// start the app in the background to do so.
    static let shared = WatchLink()

    /// Settings to apply once the watch connects (e.g. a Focus changed while it was out of reach).
    private var pendingOnConnect: [GBMessage] = []

    /// Sends now if connected; otherwise waits up to `timeout` for the link, and if it still isn't
    /// up, keeps the message (if `keep`) to send on the next connection. Returns whether it was sent now.
    @discardableResult
    func sendWhenConnected(_ message: GBMessage, timeout: TimeInterval = 8, keep: Bool = true) async -> Bool {
        let deadline = Date().addingTimeInterval(timeout)
        while status != .connected, Date() < deadline {
            try? await Task.sleep(nanoseconds: 250_000_000)
        }
        if status == .connected {
            send(message)
            return true
        }
        guard keep else { return false }
        // The latest one wins: "stop ringing" takes back a "ring" that hasn't been delivered.
        pendingOnConnect.removeAll { old in
            switch (old, message) {
            case (.find, .find): return true
            case let (.set(a, _), .set(b, _)): return a == b
            default: return false
            }
        }
        if case .find(on: false) = message { return false }
        pendingOnConnect.append(message)
        if pendingOnConnect.count > 10 { pendingOnConnect.removeFirst(pendingOnConnect.count - 10) }
        return false
    }

    override init() {
        super.init()
        central = CBCentralManager(delegate: self, queue: .main,
                                   options: [CBCentralManagerOptionRestoreIdentifierKey: Self.restoreId])
    }

    func send(_ message: GBMessage) {
        guard let peripheral, let toWatch, status == .connected else { return }
        do {
            let max = min(peripheral.maximumWriteValueLength(for: .withoutResponse), 512)
            pendingWrites += GBLink.chunks(for: try message.encoded(), maxChunk: max)
            pumpWrites(peripheral, toWatch)
        } catch {
            log.error("encode failed: \(error.localizedDescription, privacy: .public)")
        }
    }

    /// For long transfers: waits until most of what is queued has gone, so a big file isn't all held
    /// in memory and other messages get a turn. False if the watch went away.
    func awaitRoom(maxChunks: Int = 400) async -> Bool {
        while status == .connected, queuedWrites > maxChunks {
            try? await Task.sleep(nanoseconds: 20_000_000)
        }
        return status == .connected
    }

    func findWatch(_ on: Bool) {
        findingWatch = on && status == .connected
        send(.find(on: on))
    }

    /// Changes a watch setting. The UI updates optimistically; the watch replies with its status.
    func set(_ key: WatchSetting, _ value: Int) {
        guard key.range.contains(value) else { return }
        watchStatus?.settings[key.rawValue] = value
        send(.set(key: key, value: value))
    }

    /// Forget the paired watch, e.g. before pairing a different one.
    func forgetWatch() {
        UserDefaults.standard.removeObject(forKey: Self.knownPeripheralKey)
        knownPeripheralIgnored = nil
        hasKnownWatch = false
        if let peripheral { central.cancelPeripheralConnection(peripheral) }
        peripheral = nil
        watchStatus = nil
        status = .notPaired
    }

    /// Lists nearby watches whose Wear OS Bridge app is in pairing mode. Nothing connects until
    /// the user picks one.
    func startPairing() {
        isPairing = true
        nearby = []
        lastError = nil
        guard central.state == .poweredOn else { return }
        central.stopScan()
        central.scanForPeripherals(withServices: [CBUUID(nsuuid: GBLink.service)],
                                   options: [CBCentralManagerScanOptionAllowDuplicatesKey: true])
    }

    func stopPairing() {
        isPairing = false
        nearby = []
        central.stopScan()
        // Give up a half-finished pairing too. It would go on in the background, and while it was
        // remembered no watch was listed the next time.
        if let id = pairingCandidate {
            pairingCandidate = nil
            if let p = peripheral, p.identifier == id { central.cancelPeripheralConnection(p) }
        }
        if !hasKnownWatch { status = .notPaired } else { startSearching() }
    }

    func pair(with watch: NearbyWatch) {
        knownPeripheralIgnored = nil
        guard let p = central.retrievePeripherals(withIdentifiers: [watch.id]).first else { return }
        pairingCandidate = watch.id
        connect(p)
    }

    private var pairingCandidate: UUID?
    /// Set when the bond needs replacing; stops the reconnect loop until the user re-pairs.
    private var knownPeripheralIgnored: UUID?

    /// Sends queued chunks as unacknowledged writes. A write-with-response costs a full ATT
    /// round-trip — at a 30 ms connection interval that is ~30–60 ms per chunk, and the old pump
    /// serialized on that ack, so an interactive command waited one round-trip per chunk. Without
    /// response there is no ack to wait on: CoreBluetooth paces us instead, so we drain while it
    /// can accept a write and resume from peripheralIsReady(toSendWriteWithoutResponse:). The link
    /// layer still delivers in order and retransmits, so GBLink reassembly stays correct.
    private func pumpWrites(_ p: CBPeripheral, _ c: CBCharacteristic) {
        while queuedWrites > 0, p.canSendWriteWithoutResponse {
            p.writeValue(pendingWrites[nextWrite], for: c, type: .withoutResponse)
            nextWrite += 1
        }
        if queuedWrites == 0 || nextWrite >= 1_000 {
            pendingWrites.removeFirst(nextWrite)
            nextWrite = 0
        }
    }

    private func noteConnection(_ connected: Bool) {
        history.insert(ConnectionEvent(date: Date(), connected: connected), at: 0)
        if history.count > 100 { history.removeLast(history.count - 100) }
        ConnectionEvent.save(history)

        let center = UNUserNotificationCenter.current()
        rssiTimer?.invalidate()
        if connected {
            center.removePendingNotificationRequests(withIdentifiers: ["disconnected"])
            center.removeDeliveredNotifications(withIdentifiers: ["disconnected"])
            peripheral?.readRSSI()
            rssiTimer = Timer.scheduledTimer(withTimeInterval: 15, repeats: true) { [weak self] _ in
                MainActor.assumeIsolated { self?.peripheral?.readRSSI() }
            }
        } else {
            rssi = nil
            guard alertOnDisconnect else { return }
            // Only alert if it stays disconnected; a quick reconnect cancels this.
            let content = UNMutableNotificationContent()
            content.title = "Watch disconnected"
            content.body = "Your Galaxy Watch has been out of reach for a minute."
            center.add(UNNotificationRequest(identifier: "disconnected", content: content,
                                             trigger: UNTimeIntervalNotificationTrigger(timeInterval: 60, repeats: false)))
        }
    }

    private var batteryAlerts = BatteryAlerts()
    /// Tell the user once per charge when the watch is full (off by default would hide it; most want it).
    @Published var alertWhenFull = UserDefaults.standard.object(forKey: "alertWhenFull") as? Bool ?? true {
        didSet { UserDefaults.standard.set(alertWhenFull, forKey: "alertWhenFull") }
    }

    /// One notification when the watch drops to 15%, and one when it's fully charged.
    private func updateBattery(_ pct: Int) {
        watchBattery = pct
        guard let alert = batteryAlerts.update(percent: pct, charging: watchStatus?.charging) else { return }
        let content = UNMutableNotificationContent()
        switch alert {
        case let .low(p):
            content.title = "Watch battery low"
            content.body = "Your Galaxy Watch is at \(p)%."
        case .full:
            guard alertWhenFull else { return }
            content.title = "Watch charged"
            content.body = "Your Galaxy Watch is at 100%. You can take it off the charger."
        }
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "watchBattery", content: content, trigger: nil))
    }

    private var knownId: UUID? {
        UserDefaults.standard.string(forKey: Self.knownPeripheralKey).flatMap(UUID.init(uuidString:))
    }

    /// Reconnects only to the watch the user paired; never to other Wear OS Bridge watches.
    private func startSearching() {
        guard central.state == .poweredOn, !isPairing else { return }
        guard let id = knownId else {
            status = .notPaired
            return
        }
        status = .searching
        if let known = central.retrievePeripherals(withIdentifiers: [id]).first {
            connect(known)
        } else {
            central.scanForPeripherals(withServices: [CBUUID(nsuuid: GBLink.service)])
        }
    }

    private func connect(_ p: CBPeripheral) {
        central.stopScan()
        peripheral = p
        p.delegate = self
        status = .connecting
        central.connect(p)
    }

    private func reset() {
        toPhone = nil
        toWatch = nil
        subscribeRetries = 0
        assembler = GBLinkAssembler()
        pendingWrites.removeAll()
        nextWrite = 0
    }

    private func handle(_ data: Data) {
        let message: GBMessage
        do {
            message = try GBMessage.decode(data)
        } catch {
            // Don't echo peer content into logs; it is untrusted.
            log.error("rejected message from watch")
            lastError = "Ignored an invalid message from the watch"
            return
        }
        switch message {
        case let .hello(version, app):
            watchAppVersion = app
            if version != GBLink.protocolVersion {
                lastError = "Watch app version doesn't match; update both apps"
            }
            send(.hello(protocolVersion: GBLink.protocolVersion, appVersion: AppInfo.version))
            send(.getStatus)
            let queued = pendingOnConnect
            pendingOnConnect = []
            queued.forEach(send)
        case let .samples(batchId, items):
            Task {
                // Ack only after HealthKit has stored the batch, so the watch keeps it otherwise.
                if await onSamples?(batchId, items) == true {
                    send(.ack(batchId: batchId))
                }
            }
        case .shutter:
            onShutter?()
        case let .battery(percent):
            updateBattery(percent)
        case let .status(s):
            watchStatus = s
            if let u = s.settings[WatchSetting.units.rawValue], let unit = DistanceUnit(rawValue: u) { DistanceUnit.current = unit }
            updateBattery(s.pct)
            watchAppVersion = s.app
        case let .find(on):
            onFindPhone?(on)
        case let .raw(type, json):
            if let body = (try? JSONSerialization.jsonObject(with: json)) as? [String: Any] { onFeature?(type, body) }
        case .ack, .set, .getStatus, .phoneBattery, .weather, .events:
            break // phone → watch only
        }
    }
}

extension WatchLink: CBCentralManagerDelegate {
    nonisolated func centralManager(_ central: CBCentralManager, willRestoreState dict: [String: Any]) {
        let restored = (dict[CBCentralManagerRestoredStatePeripheralsKey] as? [CBPeripheral])?.first
        MainActor.assumeIsolated {
            if let restored {
                peripheral = restored
                restored.delegate = self
            }
        }
    }

    nonisolated func centralManagerDidUpdateState(_ central: CBCentralManager) {
        MainActor.assumeIsolated {
            switch central.state {
            case .poweredOn:
                if isPairing {
                    startPairing()
                } else if let p = peripheral, p.state == .connected {
                    p.discoverServices([CBUUID(nsuuid: GBLink.service)])
                } else {
                    startSearching()
                }
            case .unauthorized: status = .unauthorized
            default: status = .bluetoothOff
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDiscover peripheral: CBPeripheral,
                                    advertisementData: [String: Any], rssi RSSI: NSNumber) {
        let advert = (advertisementData[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data])?[CBUUID(nsuuid: GBLink.service)]
            .flatMap(GBAdvert.init)
        let id = peripheral.identifier
        let rssi = RSSI.intValue
        MainActor.assumeIsolated {
            if isPairing {
                guard let advert, advert.readyToPair, pairingCandidate == nil else { return }
                let name = advert.name.isEmpty ? "Galaxy Watch" : "Galaxy Watch (\(advert.name))"
                if let i = nearby.firstIndex(where: { $0.id == id }) {
                    nearby[i].rssi = rssi
                } else {
                    nearby.append(NearbyWatch(id: id, name: name, rssi: rssi))
                }
            } else if id == knownId {
                connect(peripheral)
            }
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        MainActor.assumeIsolated {
            reset()
            peripheral.discoverServices([CBUUID(nsuuid: GBLink.service)])
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral,
                                    error: Error?) {
        MainActor.assumeIsolated {
            lastError = error?.localizedDescription
            startSearching()
        }
    }

    nonisolated func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral,
                                    error: Error?) {
        MainActor.assumeIsolated {
            // The old watch letting go must not disturb the one being paired now.
            if self.peripheral == nil || self.peripheral == peripheral { reset() }
            if pairingCandidate == peripheral.identifier {
                pairingCandidate = nil
                lastError = "Pairing didn't finish. Make sure the watch is in pairing mode and the codes match."
                startPairing()
                return
            }
            findingWatch = false
            guard peripheral.identifier == knownId, knownPeripheralIgnored != peripheral.identifier else { return }
            if status == .connected { noteConnection(false) }
            status = .connecting
            // A pending connect has no timeout, so iOS reconnects when the watch is back in range.
            central.connect(peripheral)
        }
    }
}

extension WatchLink: CBPeripheralDelegate {
    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        MainActor.assumeIsolated {
            guard let service = peripheral.services?.first(where: { $0.uuid == CBUUID(nsuuid: GBLink.service) }) else {
                lastError = "This watch isn't running Wear OS Bridge"
                central.cancelPeripheralConnection(peripheral)
                return
            }
            peripheral.discoverCharacteristics([CBUUID(nsuuid: GBLink.toPhone), CBUUID(nsuuid: GBLink.toWatch)],
                                               for: service)
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService,
                                error: Error?) {
        MainActor.assumeIsolated {
            for c in service.characteristics ?? [] {
                if c.uuid == CBUUID(nsuuid: GBLink.toPhone) { toPhone = c }
                if c.uuid == CBUUID(nsuuid: GBLink.toWatch) { toWatch = c }
            }
            guard let toPhone, toWatch != nil else {
                lastError = "Watch app is missing expected features"
                return
            }
            // The characteristic needs an encrypted link, so this triggers Bluetooth pairing.
            peripheral.setNotifyValue(true, for: toPhone)
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateNotificationStateFor characteristic: CBCharacteristic,
                                error: Error?) {
        MainActor.assumeIsolated {
            if let error {
                let code = (error as? CBATTError)?.code
                if code == .insufficientAuthentication || code == .insufficientEncryption,
                   pairingCandidate != peripheral.identifier {
                    // An old, weaker bond: reconnecting would just loop. The user has to re-pair.
                    status = .needsRepair
                    lastError = "Re-pair needed: in iPhone Settings → Bluetooth, tap ⓘ next to the watch → Forget This Device. Then tap Forget this watch here and pair again."
                    knownPeripheralIgnored = peripheral.identifier
                } else if pairingCandidate == peripheral.identifier, subscribeRetries < 5 {
                    // The watch can still be finishing the key exchange. Hanging up now would abort
                    // the pairing, so give it a moment and ask again on the same connection.
                    subscribeRetries += 1
                    DispatchQueue.main.asyncAfter(deadline: .now() + 1.5) { [weak self] in
                        guard let self, self.peripheral == peripheral, peripheral.state == .connected else { return }
                        peripheral.setNotifyValue(true, for: characteristic)
                    }
                    return
                } else {
                    lastError = "Pairing didn't complete: \(error.localizedDescription)"
                }
                central.cancelPeripheralConnection(peripheral)
                return
            }
            subscribeRetries = 0
            status = .connected
            noteConnection(true)
            lastError = nil
            if pairingCandidate == peripheral.identifier {
                pairingCandidate = nil
                isPairing = false
                nearby = []
                central.stopScan()
            }
            UserDefaults.standard.set(peripheral.identifier.uuidString, forKey: Self.knownPeripheralKey)
            hasKnownWatch = true
            send(.hello(protocolVersion: GBLink.protocolVersion, appVersion: AppInfo.version))
            onConnected?()
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didReadRSSI RSSI: NSNumber, error: Error?) {
        let value = RSSI.intValue
        MainActor.assumeIsolated {
            if error == nil, (-127...0).contains(value) { rssi = value }
        }
    }

    nonisolated func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic,
                                error: Error?) {
        let value = characteristic.value
        MainActor.assumeIsolated {
            guard error == nil, let value else { return }
            do {
                if let message = try assembler.append(value) { handle(message) }
            } catch {
                log.error("dropped malformed chunk")
            }
        }
    }

    /// CoreBluetooth's back-pressure signal: it can take more unacknowledged writes, so resume
    /// draining whatever queued up while its buffer was full.
    nonisolated func peripheralIsReady(toSendWriteWithoutResponse peripheral: CBPeripheral) {
        MainActor.assumeIsolated {
            if let toWatch { pumpWrites(peripheral, toWatch) }
        }
    }
}

struct ConnectionEvent: Codable, Equatable, Identifiable {
    var date: Date
    var connected: Bool
    var id: Date { date }

    private static let key = "connectionHistory"

    static func load() -> [ConnectionEvent] {
        UserDefaults.standard.data(forKey: key).flatMap { try? JSONDecoder().decode([ConnectionEvent].self, from: $0) } ?? []
    }

    static func save(_ events: [ConnectionEvent]) {
        if let data = try? JSONEncoder().encode(events) { UserDefaults.standard.set(data, forKey: key) }
    }
}

enum AppInfo {
    static var version: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0"
    }
}
