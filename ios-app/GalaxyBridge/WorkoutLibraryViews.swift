import Charts
import MapKit
import SwiftUI
import WearLink

/// The workout library: every workout from the watch, grouped by month, with a detail screen
/// (route map coloured by pace, pace and heart-rate charts, splits, zones), personal records and
/// export. Replaces the old "how to record a workout" screen, which is now the empty state.
struct WorkoutLibraryView: View {
    @EnvironmentObject var health: HealthSync
    @ObservedObject private var store = WorkoutStore.shared
    @State private var exportURL: URL?
    @State private var exportError: String?
    @State private var exporting = false

    private var unit: DistanceUnit { DistanceUnit.current }

    private var months: [(String, [WorkoutRecord])] {
        let f = DateFormatter()
        f.setLocalizedDateFormatFromTemplate("MMMM yyyy")
        var order: [String] = []
        var groups: [String: [WorkoutRecord]] = [:]
        for w in store.workouts {
            let k = f.string(from: w.startDate)
            if groups[k] == nil { order.append(k) }
            groups[k, default: []].append(w)
        }
        return order.map { ($0, groups[$0]!) }
    }

    var body: some View {
        List {
            if store.workouts.isEmpty {
                Section {
                    Label("On the watch, open Wear OS Bridge → Workout and pick Run, Walk, Cycle, Hike or Workout.", systemImage: "1.circle")
                    Label("Tap End when you finish. The workout, its GPS route and heart rate arrive here the next time the watch connects, and go to Apple Health too.", systemImage: "2.circle")
                }
            } else {
                Section { RecordsCard(records: store.records, unit: unit) }
                ForEach(months, id: \.0) { month, items in
                    Section(month) {
                        ForEach(items) { w in
                            NavigationLink { WorkoutDetailView(workout: w) } label: { WorkoutRow(workout: w, unit: unit) }
                        }
                        .onDelete { idx in idx.map { items[$0] }.forEach(store.delete) }
                    }
                }
            }
            Section {
                Stepper("Max heart rate: \(store.maxHR) bpm", value: $store.maxHR, in: 120...230)
                Button {
                    exporting = true
                    Task {
                        do { exportURL = try store.exportAll() } catch { exportError = error.localizedDescription }
                        exporting = false
                    }
                } label: {
                    Label(exporting ? "Preparing…" : "Export all (GPX + CSV)", systemImage: "square.and.arrow.up")
                }
                .disabled(exporting)
                if let exportURL {
                    ShareLink(item: exportURL) { Label("Share \(exportURL.lastPathComponent)", systemImage: "doc.zipper") }
                }
                if let exportError { Text(exportError).font(.footnote).foregroundStyle(.red) }
                if let last = health.lastWorkout { LabeledContent("Last saved to Apple Health", value: last) }
                Button("Allow workouts in Apple Health") { Task { await health.requestAccess() } }
            } header: {
                Text("Settings and export")
            } footer: {
                Text("Heart-rate zones use your max heart rate. The export has a GPX route per workout plus workouts.csv and health.csv (the last 30 days).")
            }
        }
        .scrollContentBackground(.hidden)
        .auroraScreen()
        .navigationTitle("Workouts")
    }
}

private struct WorkoutRow: View {
    let workout: WorkoutRecord
    let unit: DistanceUnit

    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: workout.symbol).font(.title3).foregroundStyle(.green).frame(width: 34)
            VStack(alignment: .leading, spacing: 2) {
                Text(workout.title).font(.headline)
                Text(workout.startDate.formatted(date: .abbreviated, time: .shortened)).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            VStack(alignment: .trailing, spacing: 2) {
                let m = max(workout.metres, workout.routeMetres)
                if m > 0 { Text(unit.format(m)).font(.subheadline.weight(.semibold)) }
                Text(Duration.seconds(workout.activeSeconds).formatted(.time(pattern: workout.activeSeconds >= 3600 ? .hourMinuteSecond : .minuteSecond)))
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }
}

private struct RecordsCard: View {
    let records: PersonalRecords
    let unit: DistanceUnit

    var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Label("Personal records", systemImage: "trophy.fill").font(.headline).foregroundStyle(.yellow)
            HStack {
                ForEach(PersonalRecords.distances, id: \.self) { d in
                    record(d >= 1000 ? "\(d / 1000) km" : "\(d) m", records.fastest[d].map { clock($0.seconds) } ?? "–")
                }
                record("Longest", records.longest.map { unit.format($0.metres, places: 1) } ?? "–")
            }
        }
        .padding(.vertical, 4)
    }

    private func record(_ title: String, _ value: String) -> some View {
        VStack(spacing: 2) {
            Text(value).font(.system(.subheadline, design: .rounded).weight(.bold)).lineLimit(1).minimumScaleFactor(0.7)
            Text(title).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
    }
}

func clock(_ seconds: Double) -> String {
    let s = Int(seconds.rounded())
    return s >= 3600 ? String(format: "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60) : String(format: "%d:%02d", s / 60, s % 60)
}

struct WorkoutDetailView: View {
    let workout: WorkoutRecord
    @ObservedObject private var store = WorkoutStore.shared
    @Environment(\.dismiss) private var dismiss
    @State private var confirmDelete = false

    private var unit: DistanceUnit { DistanceUnit.current }
    private var metres: Double { max(workout.metres, workout.routeMetres) }

    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                if workout.route.count >= 2 { RouteMap(workout: workout, unit: unit).frame(height: 260).clipShape(RoundedRectangle(cornerRadius: 18)) }

                LazyVGrid(columns: [GridItem(.flexible()), GridItem(.flexible()), GridItem(.flexible())], spacing: 12) {
                    stat("Distance", metres > 0 ? unit.format(metres) : "–")
                    stat("Moving time", clock(workout.activeSeconds))
                    stat("Pace", unit.formatPace(seconds: workout.activeSeconds, metres: metres))
                    stat("Avg HR", workout.hrAvg > 0 ? "\(Int(workout.hrAvg.rounded())) bpm" : "–")
                    stat("Max HR", workout.hrMax > 0 ? "\(Int(workout.hrMax.rounded())) bpm" : "–")
                    stat("Energy", workout.kcal > 0 ? "\(Int(workout.kcal.rounded())) kcal" : "–")
                }

                let pace = workout.paceSeries(unit: unit)
                if pace.count >= 3 {
                    SectionTitle(text: "Pace")
                    Chart(pace.indices, id: \.self) { i in
                        LineMark(x: .value("Time", pace[i].seconds / 60), y: .value("Pace", pace[i].pace / 60))
                            .foregroundStyle(.cyan).interpolationMethod(.catmullRom)
                    }
                    .chartYScale(domain: .automatic(includesZero: false, reversed: true))
                    .chartXAxisLabel("minutes").chartYAxisLabel("min /\(unit.label)")
                    .frame(height: 160)
                }

                if workout.hr.count >= 3 {
                    SectionTitle(text: "Heart rate")
                    Chart(workout.hr.indices, id: \.self) { i in
                        LineMark(x: .value("Time", workout.activeSeconds(at: workout.hr[i].t) / 60), y: .value("bpm", workout.hr[i].bpm))
                            .foregroundStyle(.red).interpolationMethod(.catmullRom)
                    }
                    .chartYScale(domain: .automatic(includesZero: false))
                    .chartXAxisLabel("minutes")
                    .frame(height: 160)

                    SectionTitle(text: "Heart-rate zones")
                    let zones = workout.zones(maxHR: Double(store.maxHR))
                    let total = max(1, zones.reduce(0, +))
                    ForEach(0..<5, id: \.self) { z in
                        HStack {
                            Text("Zone \(z + 1) · \(WorkoutRecord.zoneNames[z])").font(.caption).frame(width: 130, alignment: .leading)
                            GeometryReader { g in
                                Capsule().fill(zoneColor(z)).frame(width: max(4, g.size.width * zones[z] / total))
                            }
                            .frame(height: 10)
                            Text(clock(zones[z])).font(.caption.monospacedDigit()).frame(width: 52, alignment: .trailing)
                        }
                    }
                }

                let splits = workout.splits(unit: unit)
                if !splits.isEmpty {
                    SectionTitle(text: "Splits")
                    let best = splits.filter { $0.metres >= unit.metres * 0.99 }.map(\.pace).min()
                    ForEach(splits, id: \.index) { s in
                        HStack {
                            Text(s.metres >= unit.metres * 0.99 ? "\(s.index) \(unit.label)" : unit.format(s.metres))
                                .frame(width: 80, alignment: .leading)
                            Text(clock(s.seconds)).monospacedDigit()
                            Spacer()
                            Text(clock(s.pace) + " /\(unit.label)").monospacedDigit()
                                .foregroundStyle(s.pace == best ? .green : .primary)
                        }
                        .font(.subheadline)
                    }
                }

                if !workout.laps.isEmpty {
                    SectionTitle(text: "Laps")
                    ForEach(workout.laps.indices, id: \.self) { i in
                        let l = workout.laps[i]
                        HStack {
                            Text("Lap \(i + 1)")
                            Spacer()
                            Text(clock(Double(l.end - l.start) / 1000)).monospacedDigit()
                            Text(unit.format(l.metres)).frame(width: 90, alignment: .trailing)
                        }
                        .font(.subheadline)
                    }
                }
            }
            .padding(18)
        }
        .auroraScreen()
        .navigationTitle(workout.title)
        .toolbar {
            ToolbarItemGroup(placement: .topBarTrailing) {
                if !workout.route.isEmpty, let url = store.gpxFile(workout) {
                    ShareLink(item: url) { Image(systemName: "square.and.arrow.up") }.accessibilityLabel("Share GPX")
                }
                Button(role: .destructive) { confirmDelete = true } label: { Image(systemName: "trash") }
                    .accessibilityLabel("Delete workout")
            }
        }
        .confirmationDialog("Delete this workout from the app?", isPresented: $confirmDelete, titleVisibility: .visible) {
            Button("Delete", role: .destructive) { store.delete(workout); dismiss() }
        } message: {
            Text("It stays in Apple Health if it was saved there.")
        }
    }

    private func stat(_ title: String, _ value: String) -> some View {
        VStack(spacing: 3) {
            Text(value).font(.system(.subheadline, design: .rounded).weight(.bold)).lineLimit(1).minimumScaleFactor(0.6)
            Text(title).font(.caption2).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity)
        .padding(.vertical, 10)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
    }

    private func zoneColor(_ z: Int) -> Color { [.gray, .blue, .green, .orange, .red][z] }
}

/// The route as polylines coloured by pace: green fastest, through yellow, to red slowest.
private struct RouteMap: View {
    let workout: WorkoutRecord
    let unit: DistanceUnit

    private struct Segment: Identifiable { let id: Int; let coords: [CLLocationCoordinate2D]; let color: Color }

    private var segments: [Segment] {
        let pts = workout.route
        guard pts.count >= 2 else { return [] }
        let tr = workout.track
        // Pace per point from the smoothed series, matched by moving time.
        let series = workout.paceSeries(unit: unit)
        let paces = series.map(\.pace).sorted()
        guard paces.count >= 2 else {
            return [Segment(id: 0, coords: pts.map { .init(latitude: $0.lat, longitude: $0.lon) }, color: .cyan)]
        }
        let lo = paces[paces.count / 10], hi = paces[paces.count * 9 / 10]
        func bin(_ p: Double) -> Int { hi > lo ? min(4, max(0, Int((p - lo) / (hi - lo) * 5))) : 2 }
        let colors: [Color] = [.green, .mint, .yellow, .orange, .red]
        var out: [Segment] = []
        var current: [CLLocationCoordinate2D] = [.init(latitude: pts[0].lat, longitude: pts[0].lon)]
        var currentBin = 2
        var s = 0
        for i in 1..<pts.count {
            let t = i < tr.count ? tr[i].seconds : 0
            while s + 1 < series.count, series[s + 1].seconds <= t { s += 1 }
            let b = series.isEmpty ? 2 : bin(series[s].pace)
            let c = CLLocationCoordinate2D(latitude: pts[i].lat, longitude: pts[i].lon)
            if b != currentBin, current.count >= 2 {
                out.append(Segment(id: out.count, coords: current, color: colors[currentBin]))
                current = [current.last!]
            }
            currentBin = b
            current.append(c)
        }
        if current.count >= 2 { out.append(Segment(id: out.count, coords: current, color: colors[currentBin])) }
        return out
    }

    var body: some View {
        Map(initialPosition: .automatic) {
            ForEach(segments) { seg in
                MapPolyline(coordinates: seg.coords).stroke(seg.color, style: StrokeStyle(lineWidth: 5, lineCap: .round, lineJoin: .round))
            }
            if let a = workout.route.first { Annotation("Start", coordinate: .init(latitude: a.lat, longitude: a.lon)) { Circle().fill(.green).frame(width: 12) } }
            if let b = workout.route.last { Annotation("End", coordinate: .init(latitude: b.lat, longitude: b.lon)) { Circle().fill(.red).frame(width: 12) } }
        }
        .mapStyle(.standard(elevation: .flat, pointsOfInterest: .excludingAll))
    }
}

/// 7 and 30-day trends for steps, resting heart rate and sleep, from the app's own archive.
struct HealthTrendsView: View {
    @ObservedObject private var archive = HealthArchiveStore.shared
    @ObservedObject private var depth = HealthDepthStore.shared
    @State private var span = 7

    var body: some View {
        let days = archive.archive.last(span)
        ScrollView {
            VStack(alignment: .leading, spacing: 18) {
                Picker("Span", selection: $span) {
                    Text("7 days").tag(7)
                    Text("30 days").tag(30)
                }
                .pickerStyle(.segmented)

                goalCard

                trend("Steps", "figure.walk", .green, days, \.steps, goal: Double(depth.config.goalSteps)) { $0.formatted(.number.precision(.fractionLength(0))) }
                trend("Resting heart rate", "heart.fill", .red, days, \.restingHR) { "\(Int($0.rounded())) bpm" }
                trend("Sleep", "bed.double.fill", .indigo, days, { $0.sleepMinutes.map { $0 / 60 } }) {
                    $0.formatted(.number.precision(.fractionLength(1))) + " h"
                }
                Text("Kept on this iPhone for 30 days from what the watch sends, so it works with Apple Health off.")
                    .font(.footnote).foregroundStyle(.secondary)
            }
            .padding(18)
        }
        .auroraScreen()
        .navigationTitle("Trends")
    }

    /// Days in a row with the step goal met, over the 30 days the app keeps.
    private var goalCard: some View {
        let month = archive.archive.last(HealthArchive.keepDays)
        let goal = Double(depth.config.goalSteps)
        let p = HealthArchive.goalProgress(month, goal: goal)
        let week = HealthArchive.goalProgress(Array(month.suffix(7)), goal: goal)
        let change = HealthArchive.change(Array(month.suffix(14)), \.steps)
        return VStack(alignment: .leading, spacing: 10) {
            Label("Step goal", systemImage: "target").font(.headline).foregroundStyle(.green)
            HStack {
                figure("\(p.current)", p.current == 1 ? "day in a row" : "days in a row")
                figure("\(p.best)", "best run")
                figure("\(week.met) of 7", "this week")
            }
            if let change, change != 0 {
                Text("\(abs(change))% \(change > 0 ? "more" : "fewer") steps than the week before")
                    .font(.subheadline).foregroundStyle(.secondary)
            }
        }
        .padding(14)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
    }

    private func figure(_ value: String, _ label: String) -> some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(value).font(.title2.weight(.bold).monospacedDigit())
            Text(label).font(.caption).foregroundStyle(.secondary)
        }
        .frame(maxWidth: .infinity, alignment: .leading)
        .accessibilityElement(children: .combine)
    }

    private func trend(_ title: String, _ symbol: String, _ color: Color, _ days: [HealthDay], _ value: @escaping (HealthDay) -> Double?,
                       goal: Double? = nil, format: (Double) -> String) -> some View {
        let avg = HealthArchive.average(days, value)
        let points = days.compactMap { d in value(d).map { (d.day, $0) } }
        return VStack(alignment: .leading, spacing: 8) {
            HStack {
                Label(title, systemImage: symbol).font(.headline).foregroundStyle(color)
                Spacer()
                Text(avg.map { "avg " + format($0) } ?? "No data yet").font(.subheadline).foregroundStyle(.secondary)
            }
            if !points.isEmpty {
                Chart {
                    ForEach(points, id: \.0) { p in
                        BarMark(x: .value("Day", String(p.0.suffix(5))), y: .value(title, p.1)).foregroundStyle(color.gradient)
                    }
                    if let goal { RuleMark(y: .value("Goal", goal)).foregroundStyle(.white.opacity(0.5)).lineStyle(StrokeStyle(dash: [4, 4])) }
                }
                .chartXAxis(span > 7 ? .hidden : .automatic)
                .frame(height: 140)
            }
        }
        .padding(14)
        .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 16))
    }
}
