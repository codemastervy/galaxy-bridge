import Foundation
#if canImport(ActivityKit)
import ActivityKit
#endif

/// The latest watch readings, shared between the app and its widget extension through the App
/// Group. The app writes it whenever HR, steps or the watch battery change; the widget reads it.
/// Compiled into both targets.
struct WatchSnapshot: Codable, Equatable {
    var heartRate: Int?
    var steps: Int?
    var battery: Int?
    var charging = false
    var connected = false
    var updated = Date.distantPast
    /// Daily step goal (from the Health goals), for the steps widget's ring.
    var stepGoal: Int?
    /// This week's workouts and distance in metres, for the training widget.
    var weekWorkouts: Int?
    var weekDistance: Double?
    /// 0 kilometres, 1 miles.
    var units: Int?

    /// Steps only count for the day they were read on; after midnight the widget shows 0.
    var stepsToday: Int { Calendar.current.isDateInToday(updated) ? (steps ?? 0) : 0 }

    /// Week (Monday-first per the user's calendar) the training numbers belong to.
    var weekStart: Date?

    static let appGroup = "group.nz.isherveer.galaxybridge"
    private static let key = "watchSnapshot"

    static var defaults: UserDefaults? { UserDefaults(suiteName: appGroup) }

    static func load() -> WatchSnapshot {
        guard let data = defaults?.data(forKey: key),
              let s = try? JSONDecoder().decode(WatchSnapshot.self, from: data) else { return WatchSnapshot() }
        return s
    }

    /// Changes a few fields without touching the readings' timestamp.
    static func edit(_ change: (inout WatchSnapshot) -> Void) {
        var s = load()
        change(&s)
        s.save()
    }

    /// Training numbers only if they're for the current week.
    var thisWeek: (workouts: Int, metres: Double) {
        guard let start = weekStart, let week = Calendar.current.dateInterval(of: .weekOfYear, for: Date()),
              week.contains(start) else { return (0, 0) }
        return (weekWorkouts ?? 0, weekDistance ?? 0)
    }

    func save() {
        guard let data = try? JSONEncoder().encode(self) else { return }
        Self.defaults?.set(data, forKey: Self.key)
    }

    /// Readings older than this are shown as stale.
    var isFresh: Bool { Date().timeIntervalSince(updated) < 30 * 60 }
}

#if canImport(ActivityKit)
/// Live Activity: watch heart rate, steps and battery on the Lock Screen and in the Dynamic Island.
struct WatchActivityAttributes: ActivityAttributes {
    struct ContentState: Codable, Hashable {
        var heartRate: Int?
        var steps: Int?
        var battery: Int?
        var connected: Bool
        var updated: Date
    }

    var watchName: String
}
#endif
