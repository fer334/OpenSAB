// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

struct RouteCoordinate: Equatable {
    let latitude: Double
    let longitude: Double
}
struct RouteLeg {
    let instruction: String
    let path: [RouteCoordinate]
}
struct RouteProgress {
    struct Position {
        let leg: Int
        let distanceToEnd: Double
        let crossTrack: Double
    }
    static func nearest(to fix: RouteCoordinate, legs: [RouteLeg], startingAt start: Int) -> Position? {
        guard legs.indices.contains(start) else { return nil }
        let metersPerDegree = 111_195.0
        let longitudeScale = metersPerDegree * cos(fix.latitude * .pi / 180)
        func local(_ c: RouteCoordinate) -> (Double, Double) {
            var longitudeDelta = c.longitude - fix.longitude
            if longitudeDelta > 180 { longitudeDelta -= 360 }
            if longitudeDelta < -180 { longitudeDelta += 360 }
            return (longitudeDelta * longitudeScale, (c.latitude - fix.latitude) * metersPerDegree)
        }
        var best: Position?
        // Restrict matching to current and next leg; ambiguous parallel paths never skip ahead.
        for index in start...min(start + 1, legs.count - 1) {
            let points = legs[index].path.map(local)
            guard points.count >= 2 else { continue }
            var remainingAfter = 0.0
            for j in stride(from: points.count - 2, through: 0, by: -1) {
                let a = points[j], b = points[j+1]
                let dx = b.0-a.0, dy = b.1-a.1
                let length = hypot(dx,dy)
                guard length > 0.01 else { continue }
                let t = max(0.0,min(1.0,-(a.0*dx+a.1*dy)/(length*length)))
                let cross = hypot(a.0+t*dx,a.1+t*dy)
                let candidate = Position(leg: index, distanceToEnd: remainingAfter + (1-t)*length, crossTrack: cross)
                if best == nil || cross + 4 < best!.crossTrack { best = candidate }
                remainingAfter += length
            }
        }
        return best
    }
}
