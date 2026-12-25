import XCTest
@testable import WearLink

final class RobustnessTests: XCTestCase {
    private let now = Date(timeIntervalSince1970: 1_800_000_000)
    private var ms: Int64 { 1_800_000_000_000 }

    private func batch(_ items: String, watchNow: String) throws -> [HealthSample] {
        let json = #"{"t":"samples","id":"\#(UUID().uuidString)","now":\#(watchNow),"items":[\#(items)]}"#
        guard case let .samples(_, s) = try GBMessage.decode(Data(json.utf8), now: now) else { XCTFail("not samples"); return [] }
        return s
    }

    func testUnknownKindsDoNotRefuseTheBatch() throws {
        let s = try batch(#"{"k":"gravity","start":\#(ms),"end":\#(ms),"v":9.8},{"k":"hr","start":\#(ms),"end":\#(ms),"v":70}"#, watchNow: "\(ms)")
        XCTAssertEqual(s.map(\.kind), [.heartRate])
    }

    func testExtremeTimesAreDroppedNotFatal() throws {
        for clock in [Int64.min, 0, ms] {
            XCTAssertTrue(try batch(#"{"k":"hr","start":\#(Int64.max),"end":\#(Int64.max),"v":70}"#, watchNow: "\(clock)").isEmpty)
            XCTAssertTrue(try batch(#"{"k":"hr","start":\#(Int64.min),"end":\#(Int64.min),"v":70}"#, watchNow: "\(clock)").isEmpty)
        }
        XCTAssertNil(WorkoutRecord(json: ["id": UUID().uuidString, "start": Int64.min, "end": Int64(5)]))
        XCTAssertNil(WorkoutRecord(json: ["id": UUID().uuidString, "start": Int64.max - 10, "end": Int64.max]))
    }

    /// Lap and pause times far outside the workout used to overflow when moving time was worked out.
    func testExtremeLapsAndPausesAreDroppedNotFatal() throws {
        let end = ms + 600_000
        let json = #"{"id":"\#(UUID().uuidString)","kind":"run","start":\#(ms),"end":\#(end),"#
            + #""laps":[[\#(Int64.min),\#(Int64.max),100],[\#(ms),\#(ms + 60_000),200]],"#
            + #""pauses":[[\#(Int64.min),\#(Int64.min)],[\#(Int64.max),\#(Int64.max)],[\#(ms + 60_000),\#(ms + 120_000)]]}"#
        let parsed = try XCTUnwrap(JSONSerialization.jsonObject(with: Data(json.utf8)) as? [String: Any])
        let w = try XCTUnwrap(WorkoutRecord(json: parsed))
        XCTAssertEqual(w.laps.count, 1)
        XCTAssertEqual(w.pauses.count, 1)
        XCTAssertEqual(w.pausedSeconds, 60)
        XCTAssertEqual(w.activeSeconds, 540)
        XCTAssertEqual(w.activeSeconds(at: end), 540)
    }

    func testSamplesStillRoundTrip() throws {
        let sample = HealthSample(kind: .steps, start: ms - 1000, end: ms, value: 12)
        let message = GBMessage.samples(batchId: UUID().uuidString, items: [sample])
        XCTAssertEqual(try GBMessage.decode(message.encoded(), now: now), message)
    }

    func testWeatherCarriesTheForecast() throws {
        let days = (25...29).map { ForecastDay(date: "2026-12-\($0)", highC: 22, lowC: 11, code: 3, rain: $0 == 25 ? nil : 40) }
        let w = WeatherReport(place: "Rotorua", tempC: 18.5, highC: 22, lowC: 11, code: 3, at: ms, days: days)
        let o = try XCTUnwrap(JSONSerialization.jsonObject(with: GBMessage.weather(w).encoded()) as? [String: Any])
        XCTAssertEqual(o["temp"] as? Double, 18.5)
        let sent = try XCTUnwrap(o["days"] as? [[String: Any]])
        XCTAssertEqual(sent.map { $0["d"] as? String }, ["2026-12-25", "2026-12-26", "2026-12-27"])
        XCTAssertNil(sent[0]["rain"])
        XCTAssertEqual(sent[1]["rain"] as? Int, 40)
    }

    private func days(_ steps: [Double?]) -> [HealthDay] {
        steps.enumerated().map { i, s in var d = HealthDay(day: String(format: "2026-12-%02d", i + 1)); d.steps = s; return d }
    }

    func testGoalRuns() {
        typealias P = HealthArchive.GoalProgress
        XCTAssertEqual(HealthArchive.goalProgress(days([10, 10, 10, 2, 10, 10]), goal: 10), P(current: 2, best: 3, met: 5))
        // today isn't over yet, so it doesn't end the run
        XCTAssertEqual(HealthArchive.goalProgress(days([10, 10, 3]), goal: 10), P(current: 2, best: 2, met: 2))
        XCTAssertEqual(HealthArchive.goalProgress(days([10, nil, 3]), goal: 10), P(current: 0, best: 1, met: 1))
        XCTAssertEqual(HealthArchive.goalProgress(days([10]), goal: 0), P())
        XCTAssertEqual(HealthArchive.goalProgress([], goal: 10), P())
    }

    func testWeekOnWeekChange() {
        XCTAssertEqual(HealthArchive.change(days([100, 100, 100, 150, 150, 150]), \.steps), 50)
        XCTAssertEqual(HealthArchive.change(days([200, 200, 200, 150, 150, 150]), \.steps), -25)
        XCTAssertNil(HealthArchive.change(days([100, nil, nil, 150, 150, 150]), \.steps))
        XCTAssertNil(HealthArchive.change(days([0, 0, 0, 1, 1, 1]), \.steps))
    }
}
