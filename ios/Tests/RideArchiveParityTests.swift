import XCTest
import Foundation
@testable import OpenSABProtocol

final class RideArchiveParityTests: XCTestCase {
    func testCheckpointRecoveryAndDeduplication() throws {
        let location = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: location, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: location) }
        let archive = RideArchive(directory: location)
        let start = Date(timeIntervalSince1970: 1000)
        let ride = RideRecord(start: start, points: [.init(latitude: 1, longitude: 2, altitude: 1, timestamp: start)])
        try archive.saveCheckpoint(ride)
        let recovered = try archive.loadRecords()
        XCTAssertEqual(recovered.map(\.id), [ride.id])
        XCTAssertEqual(recovered[0].end, start)
        // Simulate failure to clear a checkpoint after committing history.
        try archive.saveCheckpoint(ride)
        XCTAssertEqual(try archive.loadRecords().map(\.id), [ride.id])
        try archive.saveRecords([])
        XCTAssertTrue(try archive.loadRecords().isEmpty)
    }
    func testCrossingPrivacyZoneAndPersistence() throws {
        let location = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: location, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: location) }
        let archive = RideArchive(directory: location)
        let start = Date(timeIntervalSince1970: 1000)
        func point(_ lon: Double) -> RidePoint {
            .init(latitude: 0, longitude: lon, altitude: 0, timestamp: start)
        }
        let zone = RideRecord.PrivacyZone(center: point(0), radiusMeters: 100)
        try archive.saveZones([zone])
        XCTAssertEqual(try archive.loadZones(), [zone])
        let ride = RideRecord(start: start, points: [point(-0.005), point(0.005)])
        let segments = ride.exportSegments(trimMeters: 0, zones: try archive.loadZones())
        XCTAssertEqual(segments.map(\.count), [1, 1])
        let csv = String(decoding: try ride.export(.csv, trimMeters: 0, zones: [zone]), as: UTF8.self)
        XCTAssertTrue(csv.contains("altitude_m,segment"))
        XCTAssertTrue(csv.hasSuffix(",2"))
        XCTAssertTrue(ride.exportSegments(trimMeters: .nan).isEmpty)
    }
    func testCorruptionNeverSilentlyDropsHistoryOrZones() throws {
        let location = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: location, withIntermediateDirectories: true)
        defer { try? FileManager.default.removeItem(at: location) }
        let archive = RideArchive(directory: location)
        let file = location.appendingPathComponent("rides.json")
        let broken = Data("broken".utf8)
        try broken.write(to: file)
        XCTAssertThrowsError(try archive.loadRecords())
        XCTAssertEqual(try Data(contentsOf: file), broken)
        try broken.write(to: location.appendingPathComponent("ride-private-zones.json"))
        XCTAssertThrowsError(try archive.loadZones())
    }
    func testMovingEstimateExcludesLongGaps() {
        let start = Date(timeIntervalSince1970: 1000)
        let points = [
            RidePoint(latitude: 0, longitude: 0, altitude: 0, timestamp: start),
            RidePoint(latitude: 0, longitude: 0.001, altitude: 0, timestamp: start.addingTimeInterval(10)),
            RidePoint(latitude: 0, longitude: 0.01, altitude: 0, timestamp: start.addingTimeInterval(180))
        ]
        let stats = RideRecord(start: start, points: points).movingStatistics
        XCTAssertEqual(stats.seconds, 10)
        XCTAssertEqual(stats.distanceMeters, 111.2, accuracy: 0.5)
        XCTAssertEqual(stats.averageKmh ?? 0, 40.03, accuracy: 0.2)
    }
    func testMergePreservesPrivateGapsAndMetadata() throws {
        let time = Date(timeIntervalSince1970: 1000)
        func point(_ lon: Double, _ seconds: Double) -> RidePoint {
            .init(latitude: 0, longitude: lon, altitude: 0, timestamp: time.addingTimeInterval(seconds))
        }
        let first = RideRecord(start: time, end: time.addingTimeInterval(10),
                               points: [point(0, 0), point(0.001, 10)], name: "Morning", notes: "Sunny")
        let second = RideRecord(start: time.addingTimeInterval(100), end: time.addingTimeInterval(110),
                                points: [point(0.1, 100), point(0.101, 110)], name: "Evening", notes: "Rain")
        let joined = try XCTUnwrap(RideRecord.merged([second, first]))
        XCTAssertEqual(joined.trackSegments.map(\.count), [2, 2])
        XCTAssertEqual(joined.exportSegments(trimMeters: 0).map(\.count), [2, 2])
        XCTAssertEqual(joined.duration, 20)
        XCTAssertEqual(joined.distanceMeters, first.distanceMeters + second.distanceMeters, accuracy: 0.01)
        XCTAssertTrue(joined.notes?.contains("Rain") == true)
        XCTAssertNil(RideRecord.merged([first, first]))
        let roundtrip = try JSONDecoder().decode(RideRecord.self, from: JSONEncoder().encode(joined))
        XCTAssertEqual(roundtrip.trackSegments.map(\.count), [2, 2])
    }
    func testDirectionChangeEstimate() {
        let t = Date(timeIntervalSince1970: 1000)
        let points = [
            RidePoint(latitude: 0, longitude: 0, altitude: 0, timestamp: t),
            RidePoint(latitude: 0, longitude: 0.001, altitude: 0, timestamp: t.addingTimeInterval(10)),
            RidePoint(latitude: 0.001, longitude: 0.001, altitude: 0, timestamp: t.addingTimeInterval(20))
        ]
        XCTAssertEqual(RideRecord(start: t, points: points).observedDirectionChanges, 1)
        var broken = points; broken[2].breakBefore = true
        XCTAssertEqual(RideRecord(start: t, points: broken).observedDirectionChanges, 0)
    }
}
