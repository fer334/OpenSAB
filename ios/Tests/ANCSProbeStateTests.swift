import XCTest
@testable import OpenSABProtocol

final class ANCSProbeStateTests: XCTestCase {
    func testNoPermissionRequestByDefault() {
        var state = ANCSProbeState.inactive
        state.update(authorized: true)
        XCTAssertEqual(state, .inactive)
        state.end()
        XCTAssertEqual(state, .inactive)
    }
    func testAuthorizedAndRevoked() {
        var state = ANCSProbeState.connecting
        state.update(authorized: false)
        XCTAssertEqual(state, .connected(authorized: false))
        state.update(authorized: true)
        XCTAssertEqual(state, .connected(authorized: true))
        XCTAssertTrue(state.label.contains("delivery not yet verified"))
        state.update(authorized: false)
        XCTAssertEqual(state, .connected(authorized: false))
        state.end()
        XCTAssertEqual(state, .disconnected(lastAuthorized: false))
        state.update(authorized: true)
        XCTAssertEqual(state, .disconnected(lastAuthorized: false))
    }
    func testDisconnectBeforeSystemStatus() {
        var state = ANCSProbeState.connecting
        state.end()
        XCTAssertEqual(state, .disconnected(lastAuthorized: nil))
    }
}
