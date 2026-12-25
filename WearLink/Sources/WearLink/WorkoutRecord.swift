import Foundation

/// One finished workout as the watch sends it ("workout" message, see Workouts.kt), kept on the
/// iPhone for the workout library. Parsing is strict: anything malformed is dropped, and lists
/// are capped at what the watch can send.
public struct WorkoutRecord: Codable, Equatable, Identifiable, Sendable {
    public struct HRPoint: Codable, Equatable, Sendable { public var t: Int64; public var bpm: Double }
    public struct RoutePoint: Codable, Equatable, Sendable {
        public var t: Int64; public var lat: Double; public var lon: Double; public var alt: Double
    }
    public struct Lap: Codable, Equatable, Sendable { public var start: Int64; public var end: Int64; public var metres: Double }
    public struct Pause: Codable, Equatable, Sendable { public var start: Int64; public var end: Int64 }

    public var id: String
    public var kind: String
    /// Epoch milliseconds.
    public var start: Int64
    public var end: Int64
    public var kcal: Double
    public var metres: Double
    public var hrAvg: Double
    public var hrMax: Double
    public var hr: [HRPoint]
    public var route: [RoutePoint]
    public var laps: [Lap]
    public var pauses: [Pause]

    public static let kinds = ["run", "walk", "cycle", "hike", "other"]

    public var startDate: Date { Date(timeIntervalSince1970: Double(start) / 1000) }
    public var endDate: Date { Date(timeIntervalSince1970: Double(end) / 1000) }

    public var title: String {
        switch kind {
        case "run": return "Run"
        case "walk": return "Walk"
        case "cycle": return "Ride"
        case "hike": return "Hike"
        default: return "Workout"
        }
    }

    public var symbol: String {
        switch kind {
        case "run": return "figure.run"
        case "walk": return "figure.walk"
        case "cycle": return "figure.outdoor.cycle"
        case "hike": return "figure.hiking"
        default: return "figure.mixed.cardio"
        }
    }

    /// Total time paused, in seconds.
    public var pausedSeconds: Double {
        pauses.reduce(0) { $0 + Double(max(0, min($1.end, end) - max($1.start, start))) / 1000 }
    }

    /// Moving time in seconds (wall time minus pauses).
    public var activeSeconds: Double { max(0, Double(end - start) / 1000 - pausedSeconds) }

    public init(id: String, kind: String, start: Int64, end: Int64, kcal: Double = 0, metres: Double = 0,
                hrAvg: Double = 0, hrMax: Double = 0, hr: [HRPoint] = [], route: [RoutePoint] = [],
                laps: [Lap] = [], pauses: [Pause] = []) {
        self.id = id; self.kind = kind; self.start = start; self.end = end; self.kcal = kcal; self.metres = metres
        self.hrAvg = hrAvg; self.hrMax = hrMax; self.hr = hr; self.route = route; self.laps = laps; self.pauses = pauses
    }

    /// Parses the watch's JSON. Returns nil for anything that isn't a plausible workout.
    public init?(json w: [String: Any]) {
        func num(_ v: Any?) -> Double? { (v as? NSNumber)?.doubleValue }
        guard let id = w["id"] as? String, UUID(uuidString: id) != nil,
              let start = (w["start"] as? NSNumber)?.int64Value, let end = (w["end"] as? NSNumber)?.int64Value,
              start > 0, end > start, end - start < 24 * 3600 * 1000, end < Int64.max / 2 else { return nil }
        let kind = (w["kind"] as? String).flatMap { Self.kinds.contains($0) ? $0 : nil } ?? "other"
        let window = (start - 60_000)...(end + 60_000)
        let hr = (w["hr"] as? [[NSNumber]] ?? []).prefix(1_000).compactMap { p -> HRPoint? in
            guard p.count >= 2, window.contains(p[0].int64Value), (25...250).contains(p[1].doubleValue) else { return nil }
            return HRPoint(t: p[0].int64Value, bpm: p[1].doubleValue)
        }
        let route = (w["route"] as? [[NSNumber]] ?? []).prefix(3_000).compactMap { p -> RoutePoint? in
            guard p.count >= 3, window.contains(p[0].int64Value) else { return nil }
            let lat = p[1].doubleValue, lon = p[2].doubleValue
            guard (-90...90).contains(lat), (-180...180).contains(lon), lat != 0 || lon != 0 else { return nil }
            let alt = p.count > 3 ? p[3].doubleValue : 0
            return RoutePoint(t: p[0].int64Value, lat: lat, lon: lon, alt: alt.isFinite && abs(alt) < 10_000 ? alt : 0)
        }
        let laps = (w["laps"] as? [[NSNumber]] ?? []).prefix(500).compactMap { p -> Lap? in
            guard p.count >= 3, window.contains(p[0].int64Value), window.contains(p[1].int64Value),
                  p[1].int64Value >= p[0].int64Value, p[2].doubleValue >= 0, p[2].doubleValue.isFinite else { return nil }
            return Lap(start: p[0].int64Value, end: p[1].int64Value, metres: p[2].doubleValue)
        }
        let pauses = (w["pauses"] as? [[NSNumber]] ?? []).prefix(200).compactMap { p -> Pause? in
            guard p.count >= 2, window.contains(p[0].int64Value), window.contains(p[1].int64Value),
                  p[1].int64Value >= p[0].int64Value else { return nil }
            return Pause(start: p[0].int64Value, end: p[1].int64Value)
        }
        func clamp(_ v: Double?, _ r: ClosedRange<Double>) -> Double { min(max(v.flatMap { $0.isFinite ? $0 : nil } ?? 0, r.lowerBound), r.upperBound) }
        self.init(id: id.lowercased(), kind: kind, start: start, end: end,
                  kcal: clamp(num(w["kcal"]), 0...20_000), metres: clamp(num(w["dist"]), 0...500_000),
                  hrAvg: clamp(num(w["hrAvg"]), 0...250), hrMax: clamp(num(w["hrMax"]), 0...250),
                  hr: hr.sorted { $0.t < $1.t }, route: route.sorted { $0.t < $1.t }, laps: laps, pauses: pauses)
    }
}

// MARK: Analysis

public extension WorkoutRecord {
    /// Great-circle distance in metres.
    static func haversine(_ a: RoutePoint, _ b: RoutePoint) -> Double {
        let r = 6_371_000.0
        let p1 = a.lat * .pi / 180, p2 = b.lat * .pi / 180
        let dp = (b.lat - a.lat) * .pi / 180, dl = (b.lon - a.lon) * .pi / 180
        let h = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * r * atan2(sqrt(h), sqrt(1 - h))
    }

    /// Seconds of moving time from the start until epoch-ms `t`.
    func activeSeconds(at t: Int64) -> Double {
        let wall = Double(max(0, t - start)) / 1000
        let paused = pauses.reduce(0.0) { acc, p in
            let s = max(p.start, start), e = min(p.end, t)
            return acc + Double(max(0, e - s)) / 1000
        }
        return max(0, wall - paused)
    }

    /// (moving seconds, cumulative metres) at each route point. GPS jumps faster than 100 m/s are ignored.
    var track: [(seconds: Double, metres: Double)] {
        guard let first = route.first else { return [] }
        var out = [(activeSeconds(at: first.t), 0.0)]
        var total = 0.0
        var prev = first
        for p in route.dropFirst() {
            let d = Self.haversine(prev, p)
            let dt = Double(p.t - prev.t) / 1000
            if dt > 0, d / dt > 100 { continue }
            total += d
            out.append((activeSeconds(at: p.t), total))
            prev = p
        }
        return out
    }

    /// Distance from the route when there is one, else the watch's total.
    var routeMetres: Double { track.last?.metres ?? 0 }

    struct Split: Equatable, Sendable {
        public var index: Int
        /// Metres covered in this split (the last one may be short).
        public var metres: Double
        public var seconds: Double
        /// Seconds per full unit.
        public var pace: Double { metres > 0 ? seconds / metres * unitMetres : 0 }
        public var unitMetres: Double
    }

    /// Per-km or per-mile splits from the route, interpolated at each boundary.
    func splits(unit: DistanceUnit) -> [Split] {
        let tr = track
        guard tr.count >= 2, let total = tr.last?.metres, total >= 10 else { return [] }
        var out: [Split] = []
        var boundary = unit.metres
        var lastTime = tr[0].seconds, lastMetres = 0.0
        var i = 1
        while i < tr.count {
            let (s0, m0) = tr[i - 1], (s1, m1) = tr[i]
            if m1 >= boundary, m1 > m0 {
                let f = (boundary - m0) / (m1 - m0)
                let t = s0 + f * (s1 - s0)
                out.append(Split(index: out.count + 1, metres: boundary - lastMetres, seconds: t - lastTime, unitMetres: unit.metres))
                lastTime = t; lastMetres = boundary
                boundary += unit.metres
                continue // the same segment may cross several boundaries
            }
            i += 1
        }
        if total - lastMetres >= 10, let end = tr.last {
            out.append(Split(index: out.count + 1, metres: total - lastMetres, seconds: end.seconds - lastTime, unitMetres: unit.metres))
        }
        return out
    }

    /// Fastest moving time over `metres` anywhere in the route, or nil if the route is shorter.
    func fastest(metres target: Double) -> Double? {
        let tr = track
        guard let total = tr.last?.metres, total >= target, tr.count >= 2 else { return nil }
        var best = Double.infinity
        var j = 0
        for i in 0..<tr.count {
            // Earliest j with tr[i].metres - tr[j].metres <= target, keep the window just >= target.
            while j < i, tr[i].metres - tr[j + 1].metres >= target { j += 1 }
            let covered = tr[i].metres - tr[j].metres
            guard covered >= target else { continue }
            // Scale the window to exactly `target` metres.
            let t = (tr[i].seconds - tr[j].seconds) * target / covered
            if t > 0 { best = min(best, t) }
        }
        return best.isFinite ? best : nil
    }

    /// Seconds in each of five heart-rate zones (50–60, 60–70, 70–80, 80–90, 90+ % of max).
    func zones(maxHR: Double) -> [Double] {
        var z = [Double](repeating: 0, count: 5)
        guard maxHR > 0, hr.count >= 2 else { return z }
        for (a, b) in zip(hr, hr.dropFirst()) {
            let dt = min(60, Double(b.t - a.t) / 1000)
            guard dt > 0 else { continue }
            let pct = a.bpm / maxHR
            guard pct >= 0.5 else { continue }
            z[min(4, Int((pct - 0.5) * 10))] += dt
        }
        return z
    }

    static let zoneNames = ["Warm-up", "Easy", "Aerobic", "Threshold", "Maximum"]

    /// Pace (seconds per unit) along the route, smoothed over ~200 m, for charts and map colours.
    func paceSeries(unit: DistanceUnit, window: Double = 200) -> [(seconds: Double, pace: Double)] {
        let tr = track
        guard tr.count >= 2 else { return [] }
        var out: [(Double, Double)] = []
        var j = 0
        for i in 1..<tr.count {
            while j < i - 1, tr[i].metres - tr[j + 1].metres >= window { j += 1 }
            let d = tr[i].metres - tr[j].metres, dt = tr[i].seconds - tr[j].seconds
            guard d >= 20, dt > 0 else { continue }
            let p = dt / d * unit.metres
            if p.isFinite, p < 60 * 60 { out.append((tr[i].seconds, p)) }
        }
        return out
    }
}

/// Personal records across all stored workouts.
public struct PersonalRecords: Equatable, Sendable {
    public struct Record: Equatable, Sendable { public var seconds: Double; public var workoutId: String; public var date: Date }
    public var fastest: [Int: Record] = [:]   // key: metres (1000, 5000, 10000)
    public var longest: (metres: Double, workoutId: String, date: Date)?

    public static let distances = [1_000, 5_000, 10_000]

    public static func == (a: Self, b: Self) -> Bool {
        a.fastest == b.fastest && a.longest?.metres == b.longest?.metres && a.longest?.workoutId == b.longest?.workoutId
    }

    public init(_ workouts: [WorkoutRecord]) {
        for w in workouts where w.kind == "run" || w.kind == "walk" || w.kind == "hike" || w.kind == "cycle" {
            let m = max(w.metres, w.routeMetres)
            if m > (longest?.metres ?? 0) { longest = (m, w.id, w.startDate) }
            guard w.kind == "run" else { continue }
            for d in Self.distances {
                if let t = w.fastest(metres: Double(d)), t < (fastest[d]?.seconds ?? .infinity) {
                    fastest[d] = Record(seconds: t, workoutId: w.id, date: w.startDate)
                }
            }
        }
    }
}

// MARK: Export

public enum WorkoutExport {
    private static let iso: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime]
        f.timeZone = TimeZone(identifier: "UTC")
        return f
    }()

    static func xml(_ s: String) -> String {
        s.replacingOccurrences(of: "&", with: "&amp;").replacingOccurrences(of: "<", with: "&lt;")
            .replacingOccurrences(of: ">", with: "&gt;").replacingOccurrences(of: "\"", with: "&quot;")
    }

    /// GPX 1.1 with the route and, where there's a heart-rate reading within 30 s, the heart rate.
    public static func gpx(_ w: WorkoutRecord) -> String {
        var out = """
        <?xml version="1.0" encoding="UTF-8"?>
        <gpx version="1.1" creator="Wear OS Bridge" xmlns="http://www.topografix.com/GPX/1/1" \
        xmlns:gpxtpx="http://www.garmin.com/xmlschemas/TrackPointExtension/v1">
        <metadata><time>\(iso.string(from: w.startDate))</time></metadata>
        <trk><name>\(xml(w.title))</name><type>\(xml(w.kind))</type><trkseg>

        """
        var h = 0
        for p in w.route {
            while h + 1 < w.hr.count, abs(w.hr[h + 1].t - p.t) <= abs(w.hr[h].t - p.t) { h += 1 }
            let bpm = w.hr.indices.contains(h) && abs(w.hr[h].t - p.t) <= 30_000 ? Int(w.hr[h].bpm.rounded()) : nil
            let time = iso.string(from: Date(timeIntervalSince1970: Double(p.t) / 1000))
            out += String(format: "<trkpt lat=\"%.6f\" lon=\"%.6f\"><ele>%.1f</ele><time>%@</time>", p.lat, p.lon, p.alt, time)
            if let bpm { out += "<extensions><gpxtpx:TrackPointExtension><gpxtpx:hr>\(bpm)</gpxtpx:hr></gpxtpx:TrackPointExtension></extensions>" }
            out += "</trkpt>\n"
        }
        out += "</trkseg></trk>\n</gpx>\n"
        return out
    }

    public static func gpxFileName(_ w: WorkoutRecord) -> String {
        let f = DateFormatter()
        f.locale = Locale(identifier: "en_US_POSIX")
        f.dateFormat = "yyyy-MM-dd-HHmm"
        return "\(f.string(from: w.startDate))-\(w.kind).gpx"
    }

    static func csvField(_ s: String) -> String {
        // Quote, and defuse spreadsheet formulas from untrusted text.
        var v = s
        if let first = v.first, "=+-@\t\r".contains(first) { v = "'" + v }
        return "\"" + v.replacingOccurrences(of: "\"", with: "\"\"") + "\""
    }

    public static func workoutsCSV(_ ws: [WorkoutRecord]) -> String {
        var out = "id,type,start,end,moving_seconds,distance_m,kcal,hr_avg,hr_max,laps\n"
        for w in ws.sorted(by: { $0.start < $1.start }) {
            out += [csvField(w.id), csvField(w.kind), iso.string(from: w.startDate), iso.string(from: w.endDate),
                    String(format: "%.0f", w.activeSeconds), String(format: "%.1f", max(w.metres, w.routeMetres)),
                    String(format: "%.0f", w.kcal), String(format: "%.0f", w.hrAvg), String(format: "%.0f", w.hrMax),
                    String(w.laps.count)].joined(separator: ",") + "\n"
        }
        return out
    }

    public static func healthCSV(_ days: [HealthDay]) -> String {
        var out = "date,steps,distance_m,kcal,floors,resting_hr,avg_hr,sleep_minutes\n"
        func f(_ v: Double?, _ p: Int = 0) -> String { v.map { String(format: "%.\(p)f", $0) } ?? "" }
        for d in days.sorted(by: { $0.day < $1.day }) {
            out += [d.day, f(d.steps), f(d.metres, 1), f(d.kcal), f(d.floors), f(d.restingHR), f(d.avgHR), f(d.sleepMinutes)]
                .joined(separator: ",") + "\n"
        }
        return out
    }
}
