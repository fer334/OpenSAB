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

    private let legs = [
        RouteLeg(instruction: "Go north", path: [.init(latitude: 0, longitude: 0), .init(latitude: 0.001, longitude: 0)]),
        RouteLeg(instruction: "Turn right", path: [.init(latitude: 0.001, longitude: 0), .init(latitude: 0.001, longitude: 0.001)])
    ]
    private let start = Date(timeIntervalSince1970: 1000)

    func testAdvanceAndManeuverOnlyWhenConsistent() throws {
        XCTAssertEqual(RouteProgress.maneuver(at: 0, legs: legs), .right)
        XCTAssertEqual(RouteProgress.maneuver(at: 1, legs: legs), .destination)
        let roundabout = [legs[0], RouteLeg(instruction: "Take roundabout exit right", path: legs[1].path)]
        XCTAssertEqual(RouteProgress.maneuver(at: 0, legs: roundabout), .unknown)
        let wrongDirection = [legs[0], RouteLeg(instruction: "Turn left", path: legs[1].path)]
        XCTAssertEqual(RouteProgress.maneuver(at: 0, legs: wrongDirection), .unknown)
        let afterTurn = try XCTUnwrap(RouteProgress.nearest(to: .init(latitude: 0.001, longitude: 0.0004), legs: legs, startingAt: 0))
        XCTAssertEqual(afterTurn.leg, 1)
        XCTAssertEqual(afterTurn.distanceToEnd, 66.7, accuracy: 0.7)
    }

    func testParallelLegCannotSkipCurrent() throws {
        let nearParallel = [
            legs[0],
            .init(instruction: "Return", path: [.init(latitude: 0.001, longitude: 0.0001), .init(latitude: 0, longitude: 0.0001)])
        ]
        let result = try XCTUnwrap(RouteProgress.nearest(to: .init(latitude: 0.0003, longitude: 0.0001), legs: nearParallel, startingAt: 0))
        XCTAssertEqual(result.leg, 0)
    }

    func testInvalidGeometryAndAntimeridian() throws {
        XCTAssertNil(RouteProgress.nearest(to: .init(latitude: .nan, longitude: 0), legs: legs, startingAt: 0))
        let invalid = [RouteLeg(instruction: "Invalid", path: [.init(latitude: 0, longitude: 0), .init(latitude: 100, longitude: 0)])]
        XCTAssertNil(RouteProgress.nearest(to: .init(latitude: 0, longitude: 0), legs: invalid, startingAt: 0))
        XCTAssertEqual(RouteCoordinate(latitude: 0, longitude: 179.999).distance(from: .init(latitude: 0, longitude: -179.999)), 222.39, accuracy: 0.1)
    }

    func testRerouteAfterSustainedOffRouteAndCooldown() {
        var tracker = RouteProgress.Tracker()
        func update(_ seconds: TimeInterval) -> RouteProgress.Update {
            let time = start.addingTimeInterval(seconds)
            return tracker.update(fix: .init(latitude: 0.006, longitude: 0.005), accuracy: 10, timestamp: time, now: time, legs: legs)
        }
        for seconds in [0.0, 3] {
            guard case .offRoute(shouldReroute: false) = update(seconds) else { return XCTFail("Premature reroute") }
        }
        guard case .offRoute(shouldReroute: true) = update(6) else { return XCTFail("Expected sustained off-route reroute") }
        guard case .offRoute(shouldReroute: false) = update(9) else { return XCTFail("Cooldown was bypassed") }
        guard case .offRoute(shouldReroute: true) = update(36) else { return XCTFail("Cooldown did not expire") }
    }

    func testBadGPSDoesNotRerouteOrArrive() {
        var tracker = RouteProgress.Tracker()
        let fix = RouteCoordinate(latitude: 0, longitude: 0)
        guard case .uncertain = tracker.update(fix: fix, accuracy: 90, timestamp: start, now: start, legs: legs) else { return XCTFail("Poor accuracy") }
        guard case .uncertain = tracker.update(fix: fix, accuracy: 15, timestamp: start, now: start.addingTimeInterval(200), legs: legs) else { return XCTFail("Stale fix") }
        guard case .tracking(_, let remaining) = tracker.update(fix: fix, accuracy: 10, timestamp: start, now: start, legs: legs) else { return XCTFail("Valid fix") }
        XCTAssertEqual(remaining, 222.4, accuracy: 1)
        guard case .uncertain = tracker.update(fix: fix, accuracy: 10, timestamp: start, now: start, legs: legs) else { return XCTFail("Repeated fix") }
    }

    func testArrivalRequiresTwoAccurateFixesAtDestination() {
        var tracker = RouteProgress.Tracker()
        let turn = RouteCoordinate(latitude: 0.001, longitude: 0.0004)
        let finish = RouteCoordinate(latitude: 0.001, longitude: 0.001)
        guard case .tracking = tracker.update(fix: turn, accuracy: 10, timestamp: start, now: start, legs: legs) else { return XCTFail("Expected tracking") }
        let one = start.addingTimeInterval(4), two = start.addingTimeInterval(8)
        guard case .tracking = tracker.update(fix: finish, accuracy: 10, timestamp: one, now: one, legs: legs) else { return XCTFail("Premature arrival") }
        guard case .arrived = tracker.update(fix: finish, accuracy: 10, timestamp: two, now: two, legs: legs) else { return XCTFail("Expected arrival") }
    }
}
