// SPDX-License-Identifier: GPL-3.0-or-later
import XCTest
@testable import OpenSABProtocol

final class CompanionToolsSupportTests: XCTestCase {
    func testGarageProximityIncludesUncertainty() {
        XCTAssertTrue(GarageProximity.isNear(distance: 30, accuracy: 15, radius: 50))
        XCTAssertFalse(GarageProximity.isNear(distance: 40, accuracy: 15, radius: 50))
        XCTAssertFalse(GarageProximity.isNear(distance: 0, accuracy: -1, radius: 100))
        XCTAssertFalse(GarageProximity.isNear(distance: .nan, accuracy: 0, radius: 100))
        XCTAssertFalse(GarageProximity.isNear(distance: 0, accuracy: 0, radius: 999))
    }
    func testWeatherConditions() {
        XCTAssertEqual(WeatherCondition.label(0), "Clear")
        XCTAssertEqual(WeatherCondition.label(67), "Freezing rain")
        XCTAssertEqual(WeatherCondition.label(99), "Thunderstorm with hail")
        XCTAssertEqual(WeatherCondition.label(123), "Unknown (123)")
    }
    func testChecksumParser() {
        let hash = String(repeating: "a", count: 64)
        XCTAssertEqual(IOSPreviewRelease.checksum(from: Data("\(hash)  OpenSAB-iOS-unsigned.ipa\n".utf8)), hash)
        XCTAssertNil(IOSPreviewRelease.checksum(from: Data("\(hash)  other.ipa".utf8)))
        XCTAssertNil(IOSPreviewRelease.checksum(from: Data("bad hash".utf8)))
        XCTAssertNil(IOSPreviewRelease.checksum(from: Data("\(hash)  OpenSAB-iOS-unsigned.ipa\n\(hash) other.ipa".utf8)))
    }
    func testReleaseAssetsRestrictedToExactForkAndTag() throws {
        let sha = String(repeating: "a", count: 40)
        let tag = try XCTUnwrap(IOSPreviewRelease.tag(forSHA: sha))
        let page = "https://github.com/fer334/OpenSAB/releases/tag/\(tag)"
        let download = "https://github.com/fer334/OpenSAB/releases/download/\(tag)"
        let json = """
        {"tag_name":"\(tag)","html_url":"\(page)","draft":false,"prerelease":true,"assets":[
           {"name":"OpenSAB-iOS-unsigned.ipa","browser_download_url":"\(download)/OpenSAB-iOS-unsigned.ipa","size":10000},
           {"name":"OpenSAB-iOS-unsigned.ipa.sha256","browser_download_url":"\(download)/OpenSAB-iOS-unsigned.ipa.sha256","size":90}
        ]}
        """
        let decoder = JSONDecoder()
        let valid = try decoder.decode(IOSPreviewRelease.self, from: Data(json.utf8))
        XCTAssertNotNil(valid.verifiedAssets(forSHA: sha))
        XCTAssertNil(valid.verifiedAssets(forSHA: String(repeating: "b", count: 40)))
        let invalid = try decoder.decode(IOSPreviewRelease.self, from: Data(json.replacingOccurrences(of: "https://github.com", with: "https://example.test").utf8))
        XCTAssertNil(invalid.verifiedAssets(forSHA: sha))
        XCTAssertNil(IOSPreviewRelease.tag(forSHA: "../bad"))
    }
}
