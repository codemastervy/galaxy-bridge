import Foundation

/// One day's health totals, built from the samples the watch sends.
public struct HealthDay: Codable, Equatable, Sendable {
    /// yyyy-MM-dd in the phone's time zone.
    public var day: String
    public var steps: Double?
    public var metres: Double?
    public var kcal: Double?
    public var floors: Double?
    public var restingHR: Double?
    public var avgHR: Double?
    public var hrCount: Int = 0
    public var sleepMinutes: Double?

    public init(day: String) { self.day = day }
}

/// A rolling 30-day archive kept by the iPhone app itself, so the Health tab and trends work
/// even when Apple Health is off. Batches can arrive twice (a lost ack), so each batch ID is
/// counted once.
public struct HealthArchive: Codable, Equatable, Sendable {
    public static let keepDays = 30
    public var days: [String: HealthDay] = [:]
    /// Recent batch IDs already counted.
    public var seen: [String] = []

    public init() {}

    static func formatter(_ tz: TimeZone) -> DateFormatter {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.calendar = Calendar(identifier: .gregorian)
        f.timeZone = tz
        f.dateFormat = "yyyy-MM-dd"
        return f
    }

    /// Adds one batch. Returns false if it was already counted.
    @discardableResult
    public mutating func add(batchId: String, _ items: [HealthSample], now: Date = Date(), timeZone: TimeZone = .current) -> Bool {
        guard !seen.contains(batchId) else { return false }
        seen.append(batchId)
        if seen.count > 400 { seen.removeFirst(seen.count - 400) }
        let f = Self.formatter(timeZone)
        for s in items {
            let key = f.string(from: s.kind == .sleep ? s.endDate : s.startDate)
            var d = days[key] ?? HealthDay(day: key)
            switch s.kind {
            case .steps: d.steps = (d.steps ?? 0) + s.value
            case .distance: d.metres = (d.metres ?? 0) + s.value
            case .activeEnergy: d.kcal = (d.kcal ?? 0) + s.value
            case .floors: d.floors = (d.floors ?? 0) + s.value
            case .restingHeartRate: d.restingHR = s.value
            case .heartRate:
                d.avgHR = ((d.avgHR ?? 0) * Double(d.hrCount) + s.value) / Double(d.hrCount + 1)
                d.hrCount += 1
            case .sleep where s.value == SleepStage.asleep.rawValue || s.value == SleepStage.deep.rawValue:
                d.sleepMinutes = (d.sleepMinutes ?? 0) + Double(s.end - s.start) / 60_000
            default: continue
            }
            days[key] = d
        }
        prune(now: now, timeZone: timeZone)
        return true
    }

    public mutating func prune(now: Date = Date(), timeZone: TimeZone = .current) {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        guard let cutoff = cal.date(byAdding: .day, value: -(Self.keepDays - 1), to: cal.startOfDay(for: now)) else { return }
        let key = Self.formatter(timeZone).string(from: cutoff)
        days = days.filter { $0.key >= key }
    }

    /// The last `count` days, oldest first, with empty days filled in.
    public func last(_ count: Int, now: Date = Date(), timeZone: TimeZone = .current) -> [HealthDay] {
        var cal = Calendar(identifier: .gregorian)
        cal.timeZone = timeZone
        let f = Self.formatter(timeZone)
        let today = cal.startOfDay(for: now)
        return (0..<count).reversed().compactMap { back in
            cal.date(byAdding: .day, value: -back, to: today).map { d in
                let k = f.string(from: d)
                return days[k] ?? HealthDay(day: k)
            }
        }
    }

    /// How the step goal has gone: days in a row up to now, the longest run, and days met.
    public struct GoalProgress: Equatable, Sendable {
        public var current = 0
        public var best = 0
        public var met = 0
    }

    /// `days` oldest first. Today counts once the goal is reached, but doesn't end a run before that.
    public static func goalProgress(_ days: [HealthDay], goal: Double) -> GoalProgress {
        var p = GoalProgress()
        guard goal > 0 else { return p }
        for (i, d) in days.enumerated() {
            if (d.steps ?? 0) >= goal {
                p.met += 1
                p.current += 1
                p.best = max(p.best, p.current)
            } else if i < days.count - 1 {
                p.current = 0
            }
        }
        return p
    }

    /// Change in a metric's average from the first half of `days` to the second, in percent.
    /// Nil unless both halves have at least three days with data.
    public static func change(_ days: [HealthDay], _ value: (HealthDay) -> Double?) -> Int? {
        let half = days.count / 2
        let before = days.prefix(half).compactMap(value), after = days.suffix(half).compactMap(value)
        guard before.count >= 3, after.count >= 3 else { return nil }
        let a = before.reduce(0, +) / Double(before.count), b = after.reduce(0, +) / Double(after.count)
        guard a > 0 else { return nil }
        return Int(((b - a) / a * 100).rounded())
    }

    /// Average of a metric over the days that have it, or nil.
    public static func average(_ days: [HealthDay], _ value: (HealthDay) -> Double?) -> Double? {
        let v = days.compactMap(value)
        return v.isEmpty ? nil : v.reduce(0, +) / Double(v.count)
    }
}
