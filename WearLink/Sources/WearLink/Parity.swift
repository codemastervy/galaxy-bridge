import Foundation

/// Kilometres or miles, for display only. Distances are always recorded and sent in metres.
/// Mirrors Units.kt on the watch; the setting itself is `WatchSetting.units`.
public enum DistanceUnit: Int, CaseIterable, Identifiable, Sendable {
    case kilometres = 0
    case miles = 1

    public var id: Int { rawValue }
    public static let metresPerMile = 1609.344

    public var label: String { self == .miles ? "mi" : "km" }
    public var name: String { self == .miles ? "Miles" : "Kilometres" }
    public var metres: Double { self == .miles ? Self.metresPerMile : 1000 }

    public func distance(_ metres: Double) -> Double { max(0, metres) / self.metres }

    /// "5.00 km" / "3.11 mi".
    public func format(_ metres: Double, places: Int = 2) -> String {
        String(format: "%.\(places)f %@", distance(metres), label)
    }

    /// Seconds per km or mile, or nil when there's no meaningful pace.
    public func pace(seconds: Double, metres: Double) -> Double? {
        guard seconds > 0, metres >= 10 else { return nil }
        let p = seconds / distance(metres)
        return p.isFinite && p <= 99 * 60 ? p : nil
    }

    /// "5:07 /km".
    public func formatPace(seconds: Double, metres: Double) -> String {
        guard let p = pace(seconds: seconds, metres: metres) else { return "-- /\(label)" }
        let s = Int(p.rounded())
        return String(format: "%d:%02d /%@", s / 60, s % 60, label)
    }

    /// The user's choice, shared by the app and widgets.
    public static var current: DistanceUnit {
        get { DistanceUnit(rawValue: UserDefaults.standard.integer(forKey: "distanceUnit")) ?? .kilometres }
        set { UserDefaults.standard.set(newValue.rawValue, forKey: "distanceUnit") }
    }
}

/// Validation for the watch's "iconReq" and the phone's "appIcon" reply.
public enum AppIconProtocol {
    public static let maxPNGBytes = 48 * 1024
    public static let sizePx = 96

    /// A plausible iOS bundle ID: reverse-DNS letters, digits, '-' and '_'. Rejects paths.
    public static func isBundleId(_ id: String) -> Bool {
        guard (3...155).contains(id.count) else { return false }
        let parts = id.split(separator: ".", omittingEmptySubsequences: false)
        guard parts.count >= 2 else { return false }
        let allowed = CharacterSet.alphanumerics.union(CharacterSet(charactersIn: "-_"))
        for (i, p) in parts.enumerated() {
            guard !p.isEmpty, p.unicodeScalars.allSatisfy({ $0.isASCII && allowed.contains($0) }) else { return false }
            if i == 0, let f = p.unicodeScalars.first, !CharacterSet.alphanumerics.contains(f) { return false }
        }
        return true
    }

    /// Parses an "iconReq" body; nil for anything malformed.
    public static func request(_ body: [String: Any]) -> String? {
        guard let id = body["app"] as? String, isBundleId(id) else { return nil }
        return id
    }

    public static func reply(app: String, png: Data?) -> [String: Any] {
        if let png, png.count <= maxPNGBytes { return ["app": app, "png": png.base64EncodedString()] }
        return ["app": app, "ok": false]
    }
}

/// When to tell the user about the watch battery: once when it drops low, once when it's full.
/// Each fires again only after the battery has moved well away (a new charge or a new drain).
public struct BatteryAlerts: Equatable, Sendable {
    public enum Alert: Equatable, Sendable { case low(Int), full }

    public static let lowAt = 15
    public static let lowResetAbove = 20
    public static let fullAt = 100
    public static let fullResetBelow = 95

    public var warnedLow = false
    public var warnedFull = false

    public init() {}

    public mutating func update(percent: Int, charging: Bool?) -> Alert? {
        if percent > Self.lowResetAbove { warnedLow = false }
        // A new charge starts once the watch is unplugged or has drained a little.
        if percent < Self.fullResetBelow || charging == false { warnedFull = false }
        if percent <= Self.lowAt, !warnedLow, charging != true {
            warnedLow = true
            return .low(percent)
        }
        if percent >= Self.fullAt, charging == true, !warnedFull {
            warnedFull = true
            return .full
        }
        return nil
    }
}

/// Rest timer presets shared with the watch (RestTimer.kt).
public enum RestTimerProtocol {
    public static let presets = [60, 90, 120, 180]
    public static let range = 5...(30 * 60)

    public static func start(_ seconds: Int) -> [String: Any]? {
        range.contains(seconds) ? ["sec": seconds] : nil
    }

    public static let cancel: [String: Any] = ["cancel": true]
}
