import AppIntents
import Foundation
#if canImport(ActivityKit)
import ActivityKit
#endif

/// App Intents compiled into both the app and the widget extension, so Control Centre and
/// interactive widgets can use them. They conform to LiveActivityIntent, which makes iOS run
/// them in the app's process (starting it in the background if needed), where the Bluetooth link
/// lives. The app fills in `WatchIntentBridge` at launch.
enum WatchIntentBridge {
    /// Rings (true) or stops ringing (false) the watch. Returns whether the watch got it now.
    @MainActor static var findWatch: ((Bool) async -> Bool)?
    /// Starts (seconds) or stops (nil) the rest timer on the watch.
    @MainActor static var restTimer: ((Int?) async -> Bool)?
}

struct FindMyWatchIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Find My Watch"
    static let description = IntentDescription("Rings your Galaxy Watch so you can find it.")

    @Parameter(title: "Ring", default: true)
    var ring: Bool

    init() {}
    init(ring: Bool) { self.ring = ring }

    static var parameterSummary: some ParameterSummary {
        Summary("Ring watch: \(\.$ring)")
    }

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let find = WatchIntentBridge.findWatch else {
            return .result(dialog: "Open Wear OS Bridge once, then try again.")
        }
        let now = await find(ring)
        if !ring { return .result(dialog: "Stopped ringing.") }
        return .result(dialog: now ? "Ringing your watch." : "Your watch is out of reach. It will ring when it reconnects.")
    }
}

struct StartRestTimerIntent: LiveActivityIntent {
    static let title: LocalizedStringResource = "Start Rest Timer"
    static let description = IntentDescription("Starts the rest timer on your Galaxy Watch.")

    @Parameter(title: "Seconds", default: 90, inclusiveRange: (5, 1800))
    var seconds: Int

    init() {}

    @MainActor
    func perform() async throws -> some IntentResult & ProvidesDialog {
        guard let start = WatchIntentBridge.restTimer else { return .result(dialog: "Open Wear OS Bridge once, then try again.") }
        let ok = await start(seconds)
        return .result(dialog: ok ? "Rest timer started on your watch." : "Your watch is out of reach.")
    }
}
