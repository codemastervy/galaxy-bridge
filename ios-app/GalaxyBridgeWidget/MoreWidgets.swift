import AppIntents
import SwiftUI
import WidgetKit

/// Steps (with goal progress) and training (this week's workouts and distance) widgets, plus a
/// Control Centre button for Find My Watch. All read the snapshot the app writes after each sync.

private enum Tint {
    static let steps = Color(red: 0.30, green: 0.92, blue: 0.52)
    static let training = Color(red: 1.0, green: 0.62, blue: 0.20)
    static let background = LinearGradient(colors: [Color(red: 0.16, green: 0.12, blue: 0.42), Color(red: 0.04, green: 0.12, blue: 0.20)],
                                           startPoint: .topLeading, endPoint: .bottomTrailing)
}

/// Refreshes at midnight so steps and the week roll over even without a sync.
struct DayProvider: TimelineProvider {
    func placeholder(in context: Context) -> SnapshotEntry {
        var s = WatchSnapshot(heartRate: 72, steps: 6_400, battery: 80, connected: true, updated: Date())
        s.stepGoal = 10_000; s.weekWorkouts = 3; s.weekDistance = 14_200; s.weekStart = Date()
        return SnapshotEntry(date: Date(), snapshot: s)
    }

    func getSnapshot(in context: Context, completion: @escaping (SnapshotEntry) -> Void) {
        completion(context.isPreview ? placeholder(in: context) : SnapshotEntry(date: Date(), snapshot: .load()))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<SnapshotEntry>) -> Void) {
        let now = Date()
        let midnight = Calendar.current.startOfDay(for: now.addingTimeInterval(24 * 3600))
        let s = WatchSnapshot.load()
        // One entry now and one just after midnight (when stepsToday drops to 0).
        let entries = [SnapshotEntry(date: now, snapshot: s), SnapshotEntry(date: midnight.addingTimeInterval(1), snapshot: s)]
        completion(Timeline(entries: entries, policy: .after(midnight.addingTimeInterval(60))))
    }
}

struct StepsWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "WatchSteps", provider: DayProvider()) { entry in
            StepsView(entry: entry).containerBackground(for: .widget) { Tint.background }
        }
        .configurationDisplayName("Steps")
        .description("Today's steps from your watch and how close you are to your goal.")
        .supportedFamilies([.systemSmall, .accessoryCircular, .accessoryRectangular, .accessoryInline])
    }
}

struct StepsView: View {
    @Environment(\.widgetFamily) private var family
    let entry: SnapshotEntry

    private var steps: Int { entry.date > Calendar.current.startOfDay(for: entry.snapshot.updated).addingTimeInterval(24 * 3600) ? 0 : entry.snapshot.stepsToday }
    private var goal: Int { max(1, entry.snapshot.stepGoal ?? 10_000) }
    private var progress: Double { min(1, Double(steps) / Double(goal)) }

    var body: some View {
        switch family {
        case .accessoryInline:
            Label("\(steps.formatted()) / \(goal.formatted())", systemImage: "figure.walk")
        case .accessoryCircular:
            Gauge(value: progress) { Image(systemName: "figure.walk") } currentValueLabel: {
                Text(steps >= 10_000 ? "\(steps / 1000)k" : steps.formatted()).minimumScaleFactor(0.5)
            }
            .gaugeStyle(.accessoryCircularCapacity)
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                Label("\(steps.formatted()) steps", systemImage: "figure.walk").font(.headline)
                ProgressView(value: progress)
                Text("Goal \(goal.formatted())").font(.caption2)
            }
        default:
            VStack(spacing: 6) {
                ZStack {
                    Circle().stroke(Tint.steps.opacity(0.25), lineWidth: 10)
                    Circle().trim(from: 0, to: progress).stroke(Tint.steps, style: StrokeStyle(lineWidth: 10, lineCap: .round))
                        .rotationEffect(.degrees(-90))
                    VStack(spacing: 0) {
                        Text(steps.formatted()).font(.system(.title3, design: .rounded).weight(.bold)).minimumScaleFactor(0.5).lineLimit(1)
                        Text("steps").font(.caption2).foregroundStyle(.secondary)
                    }
                    .padding(.horizontal, 12)
                }
                Text(steps >= goal ? "Goal done" : "\((goal - steps).formatted()) to go")
                    .font(.caption2.weight(.semibold)).foregroundStyle(Tint.steps)
            }
        }
    }
}

struct TrainingWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "WatchTraining", provider: DayProvider()) { entry in
            TrainingView(entry: entry).containerBackground(for: .widget) { Tint.background }
        }
        .configurationDisplayName("Training")
        .description("This week's workouts and distance from your watch.")
        .supportedFamilies([.systemSmall, .accessoryRectangular, .accessoryInline])
    }
}

struct TrainingView: View {
    @Environment(\.widgetFamily) private var family
    let entry: SnapshotEntry

    private var miles: Bool { entry.snapshot.units == 1 }
    private var week: (workouts: Int, metres: Double) { entry.snapshot.thisWeek }
    private var distance: String {
        let v = week.metres / (miles ? 1609.344 : 1000)
        return v.formatted(.number.precision(.fractionLength(1))) + (miles ? " mi" : " km")
    }

    var body: some View {
        switch family {
        case .accessoryInline:
            Label("\(week.workouts) workouts · \(distance)", systemImage: "figure.run")
        case .accessoryRectangular:
            VStack(alignment: .leading, spacing: 2) {
                Label("This week", systemImage: "figure.run").font(.headline)
                Text("\(week.workouts) workout\(week.workouts == 1 ? "" : "s")").font(.caption)
                Text(distance).font(.caption)
            }
        default:
            VStack(alignment: .leading, spacing: 6) {
                Label("This week", systemImage: "figure.run").font(.caption.weight(.semibold)).foregroundStyle(Tint.training)
                Text("\(week.workouts)").font(.system(.largeTitle, design: .rounded).weight(.bold))
                Text("workout\(week.workouts == 1 ? "" : "s")").font(.caption2).foregroundStyle(.secondary)
                Spacer(minLength: 0)
                Text(distance).font(.headline)
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        }
    }
}

@available(iOS 18.0, *)
struct FindWatchControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "nz.isherveer.galaxybridge.findWatch") {
            ControlWidgetButton(action: FindMyWatchIntent(ring: true)) {
                Label("Find My Watch", systemImage: "applewatch.radiowaves.left.and.right")
            }
        }
        .displayName("Find My Watch")
        .description("Rings your Galaxy Watch.")
    }
}
