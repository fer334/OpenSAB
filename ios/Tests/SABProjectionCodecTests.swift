import Foundation
import XCTest
@testable import OpenSABProtocol
final class SABProjectionCodecTests: XCTestCase {
    func testAssignments() {
        let records = SABProjectionCodec.assignments
        XCTAssertEqual(records.count, 27)
        XCTAssertEqual(records.first, Data([1,0,1,5,1,7,0x80,0]))
        XCTAssertEqual(records.last, Data([2,0,27,18,0x27,0x27,0x27]))
        XCTAssertEqual(SABProjectionCodec.assignmentAnswer(Data([1,0,1,1]), to: records[0]), .accepted)
        XCTAssertEqual(SABProjectionCodec.assignmentAnswer(Data([1,0,1,0x0c]), to: records[0]), .rejected)
        XCTAssertEqual(SABProjectionCodec.assignmentAnswer(Data([1,0,2,1]), to: records[0]), .unrelated)
    }
    func testFrameAndReceipt() {
        XCTAssertEqual(SABProjectionCodec.liveCard(id: 7, header: "H", line1: "A", line2: ""),
                       Data([1,7,1,1,72,0,2,1,0,0,1,0,1,65,0,0]))
        XCTAssertEqual(SABProjectionCodec.receipt(Data([1,7,1]), command: 1, id: 7), .accepted)
        XCTAssertEqual(SABProjectionCodec.receipt(Data([1,7,0x0b]), command: 1, id: 7), .rejected)
        XCTAssertEqual(SABProjectionCodec.textTLV(String(repeating: "🚦", count: 10)).first, 28)
    }
}
