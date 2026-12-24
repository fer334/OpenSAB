import XCTest
import Foundation
@testable import OpenSABProtocol

final class RideDataTests: XCTestCase {
    func testDistanceAndFiltering() {
        let t = Date(timeIntervalSince1970: 1000)
        let a = RidePoint(latitude: 0, longitude: 0, altitude: 0, timestamp: t)
        let b = RidePoint(latitude: 0, longitude: 0.001, altitude: 10, timestamp: t.addingTimeInterval(10))
        XCTAssertEqual(a.distance(to: b), 111.2, accuracy: 0.5)
        var ride = RideRecord(start: t)
        XCTAssertTrue(ride.append(a))
        XCTAssertFalse(ride.append(a))
        XCTAssertTrue(ride.append(b))
        XCTAssertEqual(ride.elevationGain, 10)
        XCTAssertEqual(ride.duration, 10)
        XCTAssertTrue(ride.exportPoints(trimMeters: 200).isEmpty)
    }
    func testExportFormats() throws {
        let t = Date(timeIntervalSince1970: 1000)
        let ride = RideRecord(start: t, points: [RidePoint(latitude: 1, longitude: 2, altitude: 3, timestamp: t)])
        let json = try XCTUnwrap(JSONSerialization.jsonObject(with: ride.export(.geojson, trimMeters: 0)) as? [String: Any])
        XCTAssertEqual(json["type"] as? String, "Feature")
        XCTAssertTrue(String(decoding: try ride.export(.gpx, trimMeters: 0), as: UTF8.self).contains("<trkpt"))
        XCTAssertTrue(String(decoding: try ride.export(.csv, trimMeters: 0), as: UTF8.self).hasPrefix("time,latitude,longitude"))
    }
    func testPrivacyZoneSeparatesTrackAndSplits() {
        let t = Date(timeIntervalSince1970: 1000)
        let points = (0..<5).map { RidePoint(latitude: 0, longitude: Double($0) * 0.005, altitude: 0, timestamp: t.addingTimeInterval(Double($0)*100)) }
        let record = RideRecord(start: t, points: points)
        let zones = [RideRecord.PrivacyZone(center: points[2], radiusMeters: 100)]
        let trimmed = record.exportSegments(trimMeters: 0, zones: zones)
        XCTAssertEqual(trimmed.map { $0.count }, [2, 2])
        XCTAssertFalse(trimmed.flatMap { $0 }.contains(points[2]))
        XCTAssertEqual(record.kilometerSplits.count, 3)
        XCTAssertEqual(record.kilometerSplits.last?.distanceKm ?? 0, record.distanceMeters/1000, accuracy: 0.001)
    }
}
