import Foundation
import WearLink
import WidgetKit

/// Every workout the watch sends, kept on the iPhone as one JSON file each in Application Support,
/// so the library survives app updates and works without Apple Health. Kept until deleted.
@MainActor
final class WorkoutStore: ObservableObject {
    static let shared = WorkoutStore()

    @Published private(set) var workouts: [WorkoutRecord] = []
    /// Used for heart-rate zones; set in the workout library.
    @Published var maxHR: Int = UserDefaults.standard.object(forKey: "maxHR") as? Int ?? 190 {
        didSet { UserDefaults.standard.set(maxHR, forKey: "maxHR") }
    }

    let dir: URL = {
        let d = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Workouts", isDirectory: true)
        try? FileManager.default.createDirectory(at: d, withIntermediateDirectories: true)
        // Workouts are the user's own data: back them up, and keep them out of other apps' reach.
        var url = d
        var values = URLResourceValues()
        values.isExcludedFromBackup = false
        try? url.setResourceValues(values)
        return d
    }()

    private init() { reload() }

    func reload() {
        let files = (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: nil)) ?? []
        let decoder = JSONDecoder()
        workouts = files.filter { $0.pathExtension == "json" }
            .compactMap { try? decoder.decode(WorkoutRecord.self, from: Data(contentsOf: $0)) }
            .sorted { $0.start > $1.start }
        updateWidget()
    }

    /// Stores the watch's payload. Returns false if it isn't a valid workout. Saving the same
    /// workout again (a re-send after a lost ack) just overwrites it.
    @discardableResult
    func add(json: [String: Any]) -> Bool {
        guard let w = WorkoutRecord(json: json), let data = try? JSONEncoder().encode(w) else { return false }
        do {
            try data.write(to: file(w.id), options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch { return false }
        workouts.removeAll { $0.id == w.id }
        workouts.append(w)
        workouts.sort { $0.start > $1.start }
        updateWidget()
        return true
    }

    func delete(_ w: WorkoutRecord) {
        try? FileManager.default.removeItem(at: file(w.id))
        workouts.removeAll { $0.id == w.id }
        updateWidget()
    }

    var records: PersonalRecords { PersonalRecords(workouts) }

    private func file(_ id: String) -> URL { dir.appendingPathComponent(id.lowercased() + ".json") }

    /// This week's count and distance for the training widget.
    private func updateWidget() {
        guard let week = Calendar.current.dateInterval(of: .weekOfYear, for: Date()) else { return }
        let thisWeek = workouts.filter { week.contains($0.startDate) }
        WatchSnapshot.edit { s in
            s.weekWorkouts = thisWeek.count
            s.weekDistance = thisWeek.reduce(0) { $0 + max($1.metres, $1.routeMetres) }
            s.weekStart = week.start
            s.units = DistanceUnit.current.rawValue
        }
        WidgetCenter.shared.reloadTimelines(ofKind: "WatchTraining")
    }

    // MARK: Export

    /// One GPX file for a workout, in a temporary folder for the share sheet.
    func gpxFile(_ w: WorkoutRecord) -> URL? {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(WorkoutExport.gpxFileName(w))
        return (try? WorkoutExport.gpx(w).write(to: url, atomically: true, encoding: .utf8)) != nil ? url : nil
    }

    /// A zip with a GPX per workout (that has a route), workouts.csv and health.csv.
    func exportAll() throws -> URL {
        let fm = FileManager.default
        let stamp = Date().formatted(.iso8601.year().month().day())
        let folder = fm.temporaryDirectory.appendingPathComponent("WearOSBridge-export-\(stamp)", isDirectory: true)
        try? fm.removeItem(at: folder)
        try fm.createDirectory(at: folder.appendingPathComponent("gpx"), withIntermediateDirectories: true)
        for w in workouts where !w.route.isEmpty {
            try WorkoutExport.gpx(w).write(to: folder.appendingPathComponent("gpx").appendingPathComponent(WorkoutExport.gpxFileName(w)),
                                           atomically: true, encoding: .utf8)
        }
        try WorkoutExport.workoutsCSV(workouts).write(to: folder.appendingPathComponent("workouts.csv"), atomically: true, encoding: .utf8)
        let days = HealthArchiveStore.shared.archive.last(HealthArchive.keepDays)
        try WorkoutExport.healthCSV(days).write(to: folder.appendingPathComponent("health.csv"), atomically: true, encoding: .utf8)
        return try Self.zip(folder)
    }

    /// Zips a folder with the system's own archiver (NSFileCoordinator .forUploading).
    static func zip(_ folder: URL) throws -> URL {
        var result: Result<URL, Error> = .failure(CocoaError(.fileWriteUnknown))
        var coordError: NSError?
        NSFileCoordinator().coordinate(readingItemAt: folder, options: .forUploading, error: &coordError) { zipped in
            let dest = FileManager.default.temporaryDirectory.appendingPathComponent(folder.lastPathComponent + ".zip")
            try? FileManager.default.removeItem(at: dest)
            result = Result { try FileManager.default.copyItem(at: zipped, to: dest); return dest }
        }
        if let coordError { throw coordError }
        return try result.get()
    }
}

/// The app's own rolling 30-day health archive (see HealthArchive in WearLink).
@MainActor
final class HealthArchiveStore: ObservableObject {
    static let shared = HealthArchiveStore()
    @Published private(set) var archive: HealthArchive

    private let url: URL = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        .appendingPathComponent("health-archive.json")

    private init() {
        try? FileManager.default.createDirectory(at: url.deletingLastPathComponent(), withIntermediateDirectories: true)
        archive = (try? JSONDecoder().decode(HealthArchive.self, from: Data(contentsOf: url))) ?? HealthArchive()
        archive.prune()
    }

    func add(batchId: String, _ items: [HealthSample]) {
        guard archive.add(batchId: batchId, items) else { return }
        if let data = try? JSONEncoder().encode(archive) {
            try? data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        }
    }
}
