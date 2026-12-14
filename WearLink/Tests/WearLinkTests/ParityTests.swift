import XCTest
@testable import WearLink

final class ParityTests: XCTestCase {
    func testDistanceUnits() {
        XCTAssertEqual(DistanceUnit.kilometres.format(5000), "5.00 km")
        XCTAssertEqual(DistanceUnit.miles.format(1609.344), "1.00 mi")
        XCTAssertEqual(DistanceUnit.miles.distance(5000), 3.107, accuracy: 0.001)
        XCTAssertEqual(DistanceUnit.kilometres.format(-5), "0.00 km")
    }

    func testPaceMatchesWatch() {
        // Same cases as ParityTest.pace() in the watch app.
        XCTAssertEqual(DistanceUnit.kilometres.formatPace(seconds: 1500, metres: 5000), "5:00 /km")
        XCTAssertEqual(DistanceUnit.miles.formatPace(seconds: 1500, metres: 5000), "8:03 /mi")
        XCTAssertEqual(DistanceUnit.kilometres.formatPace(seconds: 60, metres: 0), "-- /km")
        XCTAssertEqual(DistanceUnit.kilometres.formatPace(seconds: 6000, metres: 20), "-- /km")
    }

    func testUnitsSettingRoundTrip() throws {
        let data = try GBMessage.set(key: .units, value: 1).encoded()
        let json = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(json?["key"] as? String, "units")
        XCTAssertEqual(json?["value"] as? Int, 1)
        XCTAssertEqual(WatchSetting.units.range, 0...1)
        XCTAssertEqual(WatchSetting.phoneMode.rawValue, "phone")
    }

    func testStatusKeepsNewSettings() throws {
        let json = """
        {"t":"status","model":"SM-R890","os":"Wear OS","app":"1.2.0","pct":80,"charging":false,
         "settings":{"units":1,"phone":1,"bogus":3},"perms":{"system":true,"dnd":true,"ancs":true}}
        """
        guard case let .status(s) = try GBMessage.decode(Data(json.utf8)) else { return XCTFail() }
        XCTAssertEqual(s.settings["units"], 1)
        XCTAssertEqual(s.settings["phone"], 1)
        XCTAssertNil(s.settings["bogus"])
    }

    func testBundleIds() {
        XCTAssertTrue(AppIconProtocol.isBundleId("com.apple.MobileSMS"))
        XCTAssertTrue(AppIconProtocol.isBundleId("net.whatsapp.WhatsApp"))
        XCTAssertFalse(AppIconProtocol.isBundleId("noDots"))
        XCTAssertFalse(AppIconProtocol.isBundleId("../../etc"))
        XCTAssertFalse(AppIconProtocol.isBundleId("com..x"))
        XCTAssertFalse(AppIconProtocol.isBundleId("com.é.x"))
        XCTAssertFalse(AppIconProtocol.isBundleId("a." + String(repeating: "b", count: 200)))
        XCTAssertNil(AppIconProtocol.request(["app": 5]))
        XCTAssertEqual(AppIconProtocol.request(["app": "com.a.b"]), "com.a.b")
    }

    func testIconReplyMessages() throws {
        XCTAssertTrue(GBFeature.fromWatch.contains("iconReq"))
        let ok = AppIconProtocol.reply(app: "com.a.b", png: Data([1, 2, 3]))
        XCTAssertEqual(ok["png"] as? String, "AQID")
        let big = AppIconProtocol.reply(app: "com.a.b", png: Data(count: AppIconProtocol.maxPNGBytes + 1))
        XCTAssertEqual(big["ok"] as? Bool, false)
        XCTAssertNil(big["png"])
        guard case let .raw(type, data)? = GBFeature.message("appIcon", ok) else { return XCTFail() }
        XCTAssertEqual(type, "appIcon")
        let decoded = try JSONSerialization.jsonObject(with: data) as? [String: Any]
        XCTAssertEqual(decoded?["t"] as? String, "appIcon")
    }

    func testBatteryAlertsOncePerCharge() {
        var a = BatteryAlerts()
        XCTAssertNil(a.update(percent: 90, charging: true))
        XCTAssertEqual(a.update(percent: 100, charging: true), .full)
        XCTAssertNil(a.update(percent: 100, charging: true))
        XCTAssertNil(a.update(percent: 100, charging: false)) // unplugged
        XCTAssertNil(a.update(percent: 97, charging: false))
        XCTAssertEqual(a.update(percent: 100, charging: true), .full) // a new charge
        // Low: once, and not while charging.
        XCTAssertEqual(a.update(percent: 15, charging: false), .low(15))
        XCTAssertNil(a.update(percent: 12, charging: false))
        XCTAssertNil(a.update(percent: 25, charging: false))
        XCTAssertNil(a.update(percent: 10, charging: true))
        XCTAssertEqual(a.update(percent: 10, charging: false), .low(10))
    }

    func testRestTimerMessages() {
        XCTAssertEqual(RestTimerProtocol.start(90)?["sec"] as? Int, 90)
        XCTAssertNil(RestTimerProtocol.start(0))
        XCTAssertNil(RestTimerProtocol.start(100_000))
        XCTAssertNotNil(GBFeature.message("restTimer", RestTimerProtocol.cancel))
    }
}
