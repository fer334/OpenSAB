// SPDX-License-Identifier: GPL-3.0-or-later
import XCTest
@testable import OpenSABProtocol

final class CommunicationDraftTests: XCTestCase {
    func testDialFormattingAndSafety() {
        XCTAssertEqual(CommunicationDraft.dialNumber("(0981) 234-567"), "0981234567")
        XCTAssertEqual(CommunicationDraft.dialNumber("+595 981 234 567"), "+595981234567")
        for invalid in ["", "+", "*123#", "123;456", "123,456", "123abc", "+1+23", "１２３", "1234567890123456"] {
            XCTAssertNil(CommunicationDraft.dialNumber(invalid))
        }
    }

    func testWhatsAppRequiresExplicitInternationalNumber() throws {
        XCTAssertNil(CommunicationDraft.whatsAppURL(recipient: "0981 234567", text: "Hello"))
        XCTAssertNil(CommunicationDraft.whatsAppURL(recipient: "+00000000", text: "Hello"))
        let draft = "Hola & ¡llego en 5! + 😄\n#nosvemos"
        let url = try XCTUnwrap(CommunicationDraft.whatsAppURL(recipient: "+595 981 234 567", text: draft))
        let parts = try XCTUnwrap(URLComponents(url: url, resolvingAgainstBaseURL: false))
        XCTAssertEqual(parts.scheme, "https")
        XCTAssertEqual(parts.host, "wa.me")
        XCTAssertEqual(parts.path, "/595981234567")
        XCTAssertEqual(parts.queryItems, [URLQueryItem(name: "text", value: draft)])
    }
}
