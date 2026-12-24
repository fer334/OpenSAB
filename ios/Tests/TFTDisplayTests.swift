import Foundation
import XCTest
@testable import OpenSABProtocol

final class TFTDisplayTests: XCTestCase {
    func testLiveIconTintAndMenuGolden() {
        let live = TFTCard(header: "N", line1: "L", line2: "", icon: .turnLeft)
        XCTAssertEqual(live.encode(id: 7), Data([1,7,1,1,78,0,2,1,0,0,1,53,0,1,76,0,0]))
        let menu = TFTCard(header: "M", line1: "N", line2: "", icon: .navigation, menu: true)
        XCTAssertEqual(menu.encode(id: 8), Data([1,8,1,1,77,0,1,1,3,0,4,0,1,0,2,0,2,0,1,78,0,0]))
    }
    func testMenuWrapAndRender() {
        var menu = TFTMenu()
        XCTAssertEqual(menu.item, .navigation)
        menu.move(-1)
        XCTAssertEqual(menu.item, .info)
        menu.move(1)
        XCTAssertEqual(menu.item, .navigation)
        menu.move(3)
        XCTAssertEqual(menu.item, .messages)
        XCTAssertEqual(menu.card.icon, .message)
        XCTAssertTrue(menu.card.menu)
    }
}
