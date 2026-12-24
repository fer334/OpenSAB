// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

struct RouteCoordinate: Equatable {
    let latitude: Double
    let longitude: Double
    var valid: Bool { latitude.isFinite && longitude.isFinite && abs(latitude) <= 90 && abs(longitude) <= 180 }

    func offset(from origin: RouteCoordinate) -> (Double, Double) {
        let metersPerDegree = 111_195.0
        var longitudeDelta = longitude - origin.longitude
        if longitudeDelta > 180 { longitudeDelta -= 360 }
        if longitudeDelta < -180 { longitudeDelta += 360 }
        return (longitudeDelta * metersPerDegree * cos(origin.latitude * .pi / 180),
                (latitude - origin.latitude) * metersPerDegree)
    }

    func distance(from origin: RouteCoordinate) -> Double {
        let (x, y) = offset(from: origin)
        return hypot(x, y)
    }
}
struct RouteLeg {
    let instruction: String
    let path: [RouteCoordinate]
    var length: Double {
        zip(path, path.dropFirst()).reduce(0) { $0 + $1.1.distance(from: $1.0) }
    }
}
struct RouteProgress {
    struct Position {
        let leg: Int
        let distanceToEnd: Double
        let crossTrack: Double
    }

    enum Maneuver: String {
        case left, right, straight, uTurn, unknown, destination
    }

    static func nearest(to fix: RouteCoordinate, legs: [RouteLeg], startingAt start: Int) -> Position? {
        guard fix.valid, legs.indices.contains(start) else { return nil }
        let sameLeg = closest(to: fix, leg: legs[start], index: start)
        guard let current = sameLeg else { return nil }
        guard start + 1 < legs.count else { return current }
        // Never jump to a geographically close later road before reaching the junction.
        guard let next = closest(to: fix, leg: legs[start + 1], index: start + 1),
              current.distanceToEnd < 25,
              next.distanceToEnd < legs[start + 1].length - 5,
              next.crossTrack + 5 < current.crossTrack else { return current }
        return next
    }

    private static func closest(to fix: RouteCoordinate, leg: RouteLeg, index: Int) -> Position? {
        let path = leg.path
        guard path.count >= 2, path.allSatisfy({ $0.valid }) else { return nil }
        let points = path.map { $0.offset(from: fix) }
        var best: Position?
        var remainingAfter = 0.0
        for j in stride(from: points.count - 2, through: 0, by: -1) {
            let a = points[j], b = points[j + 1]
            let dx = b.0 - a.0, dy = b.1 - a.1
            let length = hypot(dx, dy)
            guard length > 0.01 else { continue }
            let t = max(0.0, min(1.0, -(a.0 * dx + a.1 * dy) / (length * length)))
            let candidate = Position(leg: index, distanceToEnd: remainingAfter + (1 - t) * length,
                                     crossTrack: hypot(a.0 + t * dx, a.1 + t * dy))
            // On an overlapping segment prefer the earlier section rather than skip ahead.
            if best == nil || candidate.crossTrack <= best!.crossTrack + 2 { best = candidate }
            remainingAfter += length
        }
        return best
    }

    static func maneuver(at index: Int, legs: [RouteLeg]) -> Maneuver {
        guard legs.indices.contains(index) else { return .unknown }
        guard index + 1 < legs.count else { return .destination }
        let before = legs[index].path, after = legs[index + 1].path
        guard let junction = before.last, let start = after.first, junction.distance(from: start) < 20,
              let entry = before.reversed().first(where: { $0.distance(from: junction) >= 8 }),
              let exit = after.first(where: { $0.distance(from: start) >= 8 }),
              [junction, start, entry, exit].allSatisfy({ $0.valid }) else { return .unknown }
        let (inX, inY) = entry.offset(from: junction)
        let (outX, outY) = exit.offset(from: start)
        let angle = atan2((-inX) * outY - (-inY) * outX, (-inX) * outX + (-inY) * outY) * 180 / .pi
        // A geometry-only estimate cannot distinguish lane changes, roundabouts or exits.
        let geometric: Maneuver
        if abs(angle) >= 150 { geometric = .uTurn }
        else if abs(angle) <= 25 { geometric = .straight }
        else { geometric = angle > 0 ? .left : .right }
        // The text is the authoritative MapKit instruction. Only draw a matching
        // simple maneuver when text and geometry agree; don't guess at junctions.
        let instruction = legs[index + 1].instruction.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
        guard !["roundabout", "rotonda", "glorieta", "exit", "salida", "merge", "incorpora", "fork", "bifurca", "ramp", "rampa"].contains(where: { instruction.contains($0) })
        else { return .unknown }
        let left = instruction.contains("left") || instruction.contains("izquierda")
        let right = instruction.contains("right") || instruction.contains("derecha")
        switch geometric {
        case .left where left && !right, .right where right && !left: return geometric
        case .straight where instruction.contains("straight") || instruction.contains("recto"): return geometric
        case .uTurn where instruction.contains("u-turn") || instruction.contains("en u"): return geometric
        default: return .unknown
        }
    }

    enum Update {
        case tracking(Position, totalRemaining: Double)
        case uncertain
        case offRoute(shouldReroute: Bool)
        case arrived
    }

    // Hysteresis prevents a single bad GPS fix from triggering an online directions request.
    struct Tracker {
        private(set) var currentLeg = 0
        private var lastTimestamp: Date?
        private var consecutiveOffRoute = 0
        private var consecutiveArrival = 0
        private var farSince: Date?
        private var lastReroute: Date?
        private var lastDistanceToEnd: Double?

        mutating func update(fix: RouteCoordinate, accuracy: Double, timestamp: Date, now: Date, legs: [RouteLeg]) -> Update {
            guard fix.valid, accuracy.isFinite, (0...40).contains(accuracy),
                  abs(timestamp.timeIntervalSince(now)) <= 10,
                  lastTimestamp.map({ timestamp > $0 }) ?? true,
                  let match = RouteProgress.nearest(to: fix, legs: legs, startingAt: currentLeg)
            else {
                consecutiveOffRoute = 0; farSince = nil; consecutiveArrival = 0
                return .uncertain
            }
            lastTimestamp = timestamp
            let backwards = match.leg == currentLeg && (lastDistanceToEnd.map {
                match.distanceToEnd > $0 + max(40, accuracy * 2)
            } ?? false)
            if match.crossTrack > max(45, accuracy * 2) || backwards {
                consecutiveArrival = 0; consecutiveOffRoute += 1
                if farSince == nil { farSince = now }
                let outsideLongEnough = now.timeIntervalSince(farSince ?? now) >= 6
                let cooldownComplete = lastReroute.map { now.timeIntervalSince($0) >= 30 } ?? true
                let reroute = consecutiveOffRoute >= 3 && outsideLongEnough && cooldownComplete
                if reroute { lastReroute = now }
                return .offRoute(shouldReroute: reroute)
            }
            consecutiveOffRoute = 0; farSince = nil
            guard match.crossTrack <= max(20, accuracy * 1.5) else {
                consecutiveArrival = 0; return .uncertain
            }
            currentLeg = match.leg; lastDistanceToEnd = match.distanceToEnd
            if currentLeg == legs.count - 1,
               match.distanceToEnd < 18, accuracy <= 20,
               let destination = legs.last?.path.last, destination.distance(from: fix) < 22 {
                consecutiveArrival += 1
                if consecutiveArrival >= 2 { return .arrived }
            } else { consecutiveArrival = 0 }
            let total = match.distanceToEnd + legs.dropFirst(match.leg + 1).reduce(0) { $0 + $1.length }
            return .tracking(match, totalRemaining: total)
        }
    }
}
