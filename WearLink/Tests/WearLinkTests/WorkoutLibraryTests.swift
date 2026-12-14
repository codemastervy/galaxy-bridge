import XCTest
@testable import WearLink

final class WorkoutLibraryTests: XCTestCase {
    /// A straight run north at a steady pace: `metres` long, `secPerKm` pace, a point every 10 s.
    func run(metres: Double, secPerKm: Double, start: Int64 = 1_700_000_000_000, hrBpm: Double = 150) -> [String: Any] {
        let degPerMetre = 1 / 111_195.0
        let seconds = metres / 1000 * secPerKm
        var route: [[Any]] = [], hr: [[Any]] = []
        var t = 0.0
        while t <= seconds + 0.001 {
            let m = t / secPerKm * 1000
            route.append([start + Int64(t * 1000), -36.85 + m * degPerMetre, 174.76, 20.0])
            hr.append([start + Int64(t * 1000), hrBpm])
            t += 10
        }
        return ["id": UUID().uuidString, "kind": "run", "start": start, "end": start + Int64(seconds * 1000),
                "kcal": 300, "dist": metres, "hrAvg": hrBpm, "hrMax": hrBpm + 10,
                "route": route, "hr": hr, "laps": [], "pauses": []]
    }

    func testParsesWatchPayload() throws {
        let w = try XCTUnwrap(WorkoutRecord(json: run(metres: 5000, secPerKm: 300)))
        XCTAssertEqual(w.kind, "run")
        XCTAssertEqual(w.activeSeconds, 1500, accuracy: 1)
        XCTAssertEqual(w.routeMetres, 5000, accuracy: 15)
        XCTAssertEqual(w.title, "Run")
    }

    func testRejectsMalformed() {
        XCTAssertNil(WorkoutRecord(json: ["id": "nope", "start": 1, "end": 2]))
        XCTAssertNil(WorkoutRecord(json: ["id": UUID().uuidString, "start": 10, "end": 5]))
        var bad = run(metres: 1000, secPerKm: 300)
        bad["kind"] = "<script>"
        bad["route"] = [[1_700_000_000_000, 999.0, 0.0], ["x"]]
        bad["kcal"] = Double.nan
        let w = WorkoutRecord(json: bad)
        XCTAssertEqual(w?.kind, "other")
        XCTAssertEqual(w?.route.count, 0)
        XCTAssertEqual(w?.kcal, 0)
    }

    func testSplits() throws {
        let w = try XCTUnwrap(WorkoutRecord(json: run(metres: 5500, secPerKm: 300)))
        let km = w.splits(unit: .kilometres)
        XCTAssertEqual(km.count, 6)
        for s in km.prefix(5) { XCTAssertEqual(s.seconds, 300, accuracy: 3); XCTAssertEqual(s.pace, 300, accuracy: 3) }
        XCTAssertEqual(km.last!.metres, 500, accuracy: 20)
        XCTAssertEqual(km.last!.pace, 300, accuracy: 10)
        let mi = w.splits(unit: .miles)
        XCTAssertEqual(mi.count, 4) // 3 full miles + 0.42
        XCTAssertEqual(mi[0].seconds, 482.8, accuracy: 3)
    }

    func testPausesAreNotMovingTime() throws {
        var j = run(metres: 2000, secPerKm: 300)
        let start = j["start"] as! Int64
        // A 2-minute pause in the middle; points continue after it (shifted).
        j["end"] = (j["end"] as! Int64) + 120_000
        j["pauses"] = [[start + 300_000, start + 420_000]]
        var route = j["route"] as! [[Any]]
        for i in route.indices where (route[i][0] as! Int64) > start + 300_000 { route[i][0] = (route[i][0] as! Int64) + 120_000 }
        j["route"] = route
        let w = try XCTUnwrap(WorkoutRecord(json: j))
        XCTAssertEqual(w.activeSeconds, 600, accuracy: 1)
        XCTAssertEqual(w.splits(unit: .kilometres)[1].seconds, 300, accuracy: 12)
    }

    func testFastestAndRecords() throws {
        let slow = try XCTUnwrap(WorkoutRecord(json: run(metres: 10_500, secPerKm: 360)))
        let fast = try XCTUnwrap(WorkoutRecord(json: run(metres: 5_200, secPerKm: 270)))
        XCTAssertEqual(fast.fastest(metres: 1000)!, 270, accuracy: 3)
        XCTAssertEqual(fast.fastest(metres: 5000)!, 1350, accuracy: 10)
        XCTAssertNil(fast.fastest(metres: 10_000))
        let pr = PersonalRecords([slow, fast])
        XCTAssertEqual(pr.fastest[1000]?.workoutId, fast.id)
        XCTAssertEqual(pr.fastest[5000]?.workoutId, fast.id)
        XCTAssertEqual(pr.fastest[10_000]?.workoutId, slow.id)
        XCTAssertEqual(pr.longest?.workoutId, slow.id)
    }

    func testZones() throws {
        let w = try XCTUnwrap(WorkoutRecord(json: run(metres: 1000, secPerKm: 300, hrBpm: 150)))
        let z = w.zones(maxHR: 190) // 150/190 = 79% -> zone 3 (index 2)
        XCTAssertEqual(z[2], 300, accuracy: 11)
        XCTAssertEqual(z[0] + z[1] + z[3] + z[4], 0)
    }

    func testPaceSeries() throws {
        let w = try XCTUnwrap(WorkoutRecord(json: run(metres: 2000, secPerKm: 300)))
        let p = w.paceSeries(unit: .kilometres)
        XCTAssertFalse(p.isEmpty)
        for x in p { XCTAssertEqual(x.pace, 300, accuracy: 5) }
    }

    func testGPXAndCSV() throws {
        let w = try XCTUnwrap(WorkoutRecord(json: run(metres: 500, secPerKm: 300)))
        let gpx = WorkoutExport.gpx(w)
        XCTAssertTrue(gpx.hasPrefix("<?xml"))
        XCTAssertEqual(gpx.components(separatedBy: "<trkpt ").count - 1, w.route.count)
        XCTAssertTrue(gpx.contains("<gpxtpx:hr>150</gpxtpx:hr>"))
        XCTAssertTrue(gpx.contains("lat=\"-36.850000\""))
        XCTAssertNoThrow(try XMLDocument(xmlString: gpx))
        let csv = WorkoutExport.workoutsCSV([w])
        XCTAssertEqual(csv.split(separator: "\n").count, 2)
        XCTAssertTrue(csv.contains("\"run\""))
        XCTAssertEqual(WorkoutExport.csvField("=HYPERLINK()"), "\"'=HYPERLINK()\"")
        XCTAssertEqual(WorkoutExport.xml("a<b&\"c\""), "a&lt;b&amp;&quot;c&quot;")
    }

    func testHealthArchive() {
        let tz = TimeZone(identifier: "Pacific/Auckland")!
        let now = Date(timeIntervalSince1970: 1_700_000_000) // 2023-11-15 11:13 NZ
        let ms = Int64(now.timeIntervalSince1970 * 1000)
        var a = HealthArchive()
        let items = [
            HealthSample(kind: .steps, start: ms - 60_000, end: ms, value: 500),
            HealthSample(kind: .steps, start: ms - 30_000, end: ms, value: 250),
            HealthSample(kind: .heartRate, start: ms, end: ms, value: 60),
            HealthSample(kind: .heartRate, start: ms, end: ms, value: 80),
            HealthSample(kind: .restingHeartRate, start: ms, end: ms, value: 55),
            HealthSample(kind: .sleep, start: ms - 3_600_000 * 7, end: ms - 3_600_000, value: SleepStage.asleep.rawValue),
            HealthSample(kind: .sleep, start: ms - 3_600_000, end: ms, value: SleepStage.awake.rawValue),
        ]
        XCTAssertTrue(a.add(batchId: "b1", items, now: now, timeZone: tz))
        XCTAssertFalse(a.add(batchId: "b1", items, now: now, timeZone: tz)) // counted once
        let today = a.last(1, now: now, timeZone: tz)[0]
        XCTAssertEqual(today.day, "2023-11-15")
        XCTAssertEqual(today.steps, 750)
        XCTAssertEqual(today.avgHR, 70)
        XCTAssertEqual(today.restingHR, 55)
        XCTAssertEqual(today.sleepMinutes, 360)
        // 40 days later the old day is gone, and empty days are filled in.
        let later = now.addingTimeInterval(40 * 86_400)
        a.add(batchId: "b2", [], now: later, timeZone: tz)
        XCTAssertTrue(a.days.isEmpty)
        XCTAssertEqual(a.last(7, now: later, timeZone: tz).count, 7)
        XCTAssertEqual(HealthArchive.average([today, HealthDay(day: "x")], \.steps), 750)
        let csv = WorkoutExport.healthCSV([today])
        XCTAssertTrue(csv.contains("2023-11-15,750,"))
    }
}
