import AppIntents
import Foundation
import WearLink

/// Siri, Shortcuts and Focus hooks. These run in the app's process; the readings come from the
/// same snapshot the widgets use, and anything sent to the watch goes over `WatchLink.shared`.

struct WatchBatteryIntent: AppIntent {
    static let title: LocalizedStringResource = "Watch Battery"
    static let description = IntentDescription("Tells you your Galaxy Watch's battery level.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<Int> & ProvidesDialog {
        let s = WatchSnapshot.load()
        let pct = WatchLink.shared.watchBattery ?? s.battery
        guard let pct else { return .result(value: -1, dialog: "I don't know your watch's battery yet. Open Wear OS Bridge while the watch is nearby.") }
        let charging = (WatchLink.shared.watchStatus?.charging ?? s.charging) ? ", charging" : ""
        return .result(value: pct, dialog: "Your watch is at \(pct)%\(charging).")
    }
}

struct TodayStepsIntent: AppIntent {
    static let title: LocalizedStringResource = "Today's Steps"
    static let description = IntentDescription("Tells you how many steps your Galaxy Watch has counted today.")

    @MainActor
    func perform() async throws -> some IntentResult & ReturnsValue<Int> & ProvidesDialog {
        let s = WatchSnapshot.load()
        let steps = s.stepsToday
        let goal = s.stepGoal ?? HealthDepthStore.shared.config.goalSteps
        let left = max(0, goal - steps)
        let tail = left == 0 ? " That's your goal done." : " \(left.formatted()) to go."
        return .result(value: steps, dialog: "\(steps.formatted()) steps today.\(tail)")
    }
}

/// Settings → Focus → (a Focus) → Add Filter → Wear OS Bridge. When the Focus starts, iOS runs this
/// with the user's choice; when it ends, iOS runs it again with the defaults, so the default is off.
struct WatchFocusFilter: SetFocusFilterIntent {
    static let title: LocalizedStringResource = "Watch Do Not Disturb"
    static let description: IntentDescription? = IntentDescription("Turns Do Not Disturb on your Galaxy Watch on and off with this Focus.")

    @Parameter(title: "Do Not Disturb on watch", default: false)
    var watchDnd: Bool

    var displayRepresentation: DisplayRepresentation {
        DisplayRepresentation(title: watchDnd ? "Watch: Do Not Disturb on" : "Watch: unchanged",
                              subtitle: "Wear OS Bridge")
    }

    @MainActor
    func perform() async throws -> some IntentResult {
        // Only undo what this filter did: leave a Do Not Disturb the user set on the watch alone.
        let wasOn = UserDefaults.standard.bool(forKey: "focusWatchDnd")
        guard watchDnd || wasOn else { return .result() }
        UserDefaults.standard.set(watchDnd, forKey: "focusWatchDnd")
        await WatchLink.shared.sendWhenConnected(.set(key: .doNotDisturb, value: watchDnd ? 1 : 0))
        return .result()
    }
}

struct WearOSBridgeShortcuts: AppShortcutsProvider {
    static var appShortcuts: [AppShortcut] {
        AppShortcut(intent: FindMyWatchIntent(), phrases: [
            "Find my watch with \(.applicationName)",
            "Ring my watch with \(.applicationName)",
            "\(.applicationName) find my watch",
        ], shortTitle: "Find My Watch", systemImageName: "applewatch.radiowaves.left.and.right")
        AppShortcut(intent: WatchBatteryIntent(), phrases: [
            "Watch battery in \(.applicationName)",
            "How much battery does my watch have in \(.applicationName)",
        ], shortTitle: "Watch Battery", systemImageName: "battery.75percent")
        AppShortcut(intent: TodayStepsIntent(), phrases: [
            "Today's steps in \(.applicationName)",
            "How many steps have I done in \(.applicationName)",
        ], shortTitle: "Today's Steps", systemImageName: "figure.walk")
        AppShortcut(intent: StartRestTimerIntent(), phrases: [
            "Start rest timer in \(.applicationName)",
        ], shortTitle: "Rest Timer", systemImageName: "timer")
    }
}

extension WatchIntentBridge {
    /// Called once at app launch.
    @MainActor static func install() {
        findWatch = { on in
            let link = WatchLink.shared
            if link.status == .connected { link.findWatch(on); return true }
            return await link.sendWhenConnected(.find(on: on))
        }
        restTimer = { seconds in
            let body = seconds.flatMap(RestTimerProtocol.start) ?? RestTimerProtocol.cancel
            guard let m = GBFeature.message("restTimer", body) else { return false }
            return await WatchLink.shared.sendWhenConnected(m, keep: false) // hours later it would be no use
        }
    }
}
