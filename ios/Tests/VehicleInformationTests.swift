import Foundation
import XCTest
@testable import OpenSABProtocol

final class VehicleInformationTests: XCTestCase {
    func testSeriesLittleEndian() {
        XCTAssertEqual(VehicleField.series.decode(Data([0x36, 0x05])), "0536")
        XCTAssertNil(VehicleField.series.decode(Data([0x36])))
        XCTAssertNil(VehicleField.series.decode(Data([0x36, 0x05, 0x01])))
    }
    func testCapabilitiesDoNotInventFlags() {
        XCTAssertEqual(VehicleField.displayCapability.decode(Data([0x03])), "Indicator, Pop-up (0x03)")
        XCTAssertEqual(VehicleField.displayCapability.decode(Data([0x80])), "No recognized flags (0x80)")
        XCTAssertNil(VehicleField.displayCapability.decode(Data()))
    }
    func testUnknownAndMalformedValues() {
        XCTAssertEqual(VehicleField.switchType.decode(Data([0x02])), "Type B (2)")
        XCTAssertEqual(VehicleField.switchType.decode(Data([0xFE])), "Unknown (0xFE)")
        XCTAssertNil(VehicleField.vehicleType.decode(Data()))
        XCTAssertNil(VehicleField.category.decode(Data([0x01, 0x02])))
        XCTAssertEqual(VehicleField.destination.decode(Data([0xFF])), "255 (0xFF)")
    }
    func testUniqueAllowlistedUUIDs() {
        XCTAssertEqual(Set(VehicleField.allCases.map(\.uuid)).count, 6)
        XCTAssertTrue(VehicleField.allCases.allSatisfy { UUID(uuidString: $0.uuid) != nil })
    }
}
