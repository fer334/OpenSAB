import XCTest
@testable import OpenSABProtocol
final class RouteProgressTests: XCTestCase {
    func testPositionAndOffRoute() throws {
        let legs = [RouteLeg(instruction: "Go north", path: [
            RouteCoordinate(latitude: 0, longitude: 0),
            RouteCoordinate(latitude: 0.001, longitude: 0)]),
            RouteLeg(instruction: "Turn right", path: [
                RouteCoordinate(latitude: 0.001, longitude: 0),
                RouteCoordinate(latitude: 0.001, longitude: 0.001)])]
        let p = try XCTUnwrap(RouteProgress.nearest(to: .init(latitude: 0.0005, longitude: 0), legs: legs, startingAt: 0))
        XCTAssertEqual(p.leg, 0)
        XCTAssertEqual(p.distanceToEnd, 55.6, accuracy: 0.6)
        XCTAssertLessThan(p.crossTrack, 1)
        let distant = try XCTUnwrap(RouteProgress.nearest(to: .init(latitude: 0.01, longitude: 0.01), legs: legs, startingAt: 0))
        XCTAssertGreaterThan(distant.crossTrack, 100)
    }
}
