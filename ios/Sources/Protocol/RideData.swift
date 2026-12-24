// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

struct RidePoint: Codable, Equatable {
    let latitude: Double
    let longitude: Double
    let altitude: Double
    let timestamp: Date
    var breakBefore: Bool? = nil

    var valid: Bool {
        latitude.isFinite && longitude.isFinite && altitude.isFinite && timestamp.timeIntervalSinceReferenceDate.isFinite &&
        (-90...90).contains(latitude) && (-180...180).contains(longitude)
    }

    func distance(to other: RidePoint) -> Double {
        let radians = Double.pi / 180
        let a = latitude * radians, b = other.latitude * radians
        let dl = (other.longitude - longitude) * radians
        let dp = b - a
        let h = pow(sin(dp / 2), 2) + cos(a) * cos(b) * pow(sin(dl / 2), 2)
        return 6_371_000 * 2 * asin(sqrt(min(1, max(0, h))))
    }
}

struct RideRecord: Codable, Identifiable {
    var id = UUID()
    var start: Date
    var end: Date?
    var points: [RidePoint] = []
    var name: String?
    var notes: String?
    var excludedGapSeconds: Double?
    var trackSegments: [[RidePoint]] {
        var segments: [[RidePoint]] = []
        for point in points {
            if segments.isEmpty || point.breakBefore == true { segments.append([]) }
            segments[segments.count - 1].append(point)
        }
        return segments
    }
    private var connectedPairs: [(RidePoint, RidePoint)] {
        zip(points, points.dropFirst()).filter { $0.1.breakBefore != true }
    }
    /// Combining copies of completed, disjoint records preserves all fixes
    /// and inserts a track break instead of inventing travel between rides.
    static func merged(_ input: [RideRecord]) -> RideRecord? {
        let ordered = input.sorted { $0.start < $1.start }
        guard ordered.count >= 2, Set(ordered.map(\.id)).count == ordered.count,
              ordered.allSatisfy({ $0.end != nil && $0.end! >= $0.start && !$0.points.isEmpty }),
              ordered.reduce(0, { $0 + $1.points.count }) <= 100_000 else { return nil }
        var result = ordered[0]
        result.id = UUID()
        result.name = "Merged ride"
        result.notes = ordered.map { [$0.name, $0.notes].compactMap { $0 }.joined(separator: "\n") }
            .filter { !$0.isEmpty }.joined(separator: "\n\n")
        for next in ordered.dropFirst() {
            guard let priorEnd = result.end, priorEnd <= next.start,
                  let priorFix = result.points.last, let nextFix = next.points.first,
                  priorFix.timestamp < nextFix.timestamp else { return nil }
            var points = next.points
            points[0].breakBefore = true
            result.points += points
            result.excludedGapSeconds = (result.excludedGapSeconds ?? 0) + (next.excludedGapSeconds ?? 0) + next.start.timeIntervalSince(priorEnd)
            result.end = next.end
        }
        return result
    }
    var distanceMeters: Double {
        connectedPairs.reduce(0) { $0 + $1.0.distance(to: $1.1) }
    }
    var duration: TimeInterval { max(0, (end ?? points.last?.timestamp ?? start).timeIntervalSince(start) - (excludedGapSeconds ?? 0)) }
    var elevationGain: Double {
        connectedPairs.reduce(0) { $0 + max(0, $1.1.altitude - $1.0.altitude) }
    }

    mutating func append(_ point: RidePoint) -> Bool {
        guard point.valid, points.count < 100_000, point.timestamp >= start else { return false }
        if let last = points.last {
            let delta = point.timestamp.timeIntervalSince(last.timestamp)
            guard delta >= 1, last.distance(to: point) >= 3, last.distance(to: point) / delta < 100 else { return false }
        }
        points.append(point)
        return true
    }

    /// GPS-only estimates. Long observation gaps are not treated as continuous travel.
    var movingStatistics: MovingStatistics {
        var moving = 0.0, distance = 0.0, fastest = 0.0
        for (a, b) in connectedPairs {
            let seconds = b.timestamp.timeIntervalSince(a.timestamp)
            guard seconds >= 1, seconds <= 30 else { continue }
            let segment = a.distance(to: b)
            let speed = segment / seconds
            guard speed >= 1.5, speed < 100 else { continue }
            moving += seconds; distance += segment; fastest = max(fastest, speed)
        }
        return MovingStatistics(seconds: moving, distanceMeters: distance,
                                averageKmh: moving > 0 ? 3.6 * distance / moving : nil,
                                fastestKmh: moving > 0 ? 3.6 * fastest : nil)
    }

    /// Count well-spaced changes of GPS track heading, not actual road
    /// curves or motorcycle lean. Two legs must be short in time and long
    /// enough in distance to reduce stationary and single-fix noise.
    var observedDirectionChanges: Int {
        var count = 0
        for segment in trackSegments where segment.count >= 3 {
            for i in 1..<(segment.count - 1) {
                let a = segment[i - 1], b = segment[i], c = segment[i + 1]
                let firstTime = b.timestamp.timeIntervalSince(a.timestamp)
                let nextTime = c.timestamp.timeIntervalSince(b.timestamp)
                guard (1...30).contains(firstTime), (1...30).contains(nextTime),
                      a.distance(to: b) >= 40, b.distance(to: c) >= 40 else { continue }
                func bearing(_ x: RidePoint, _ y: RidePoint) -> Double {
                    let rad = Double.pi / 180
                    let p = x.latitude * rad, q = y.latitude * rad
                    let l = (y.longitude - x.longitude) * rad
                    return atan2(sin(l) * cos(q), cos(p) * sin(q) - sin(p) * cos(q) * cos(l))
                }
                let difference = abs(bearing(a, b) - bearing(b, c)).truncatingRemainder(dividingBy: 2 * Double.pi)
                let turn = min(difference, 2 * Double.pi - difference)
                if turn >= .pi / 4 { count += 1 }
            }
        }
        return count
    }

    struct MovingStatistics {
        let seconds: Double
        let distanceMeters: Double
        let averageKmh: Double?
        let fastestKmh: Double?
    }

    struct PrivacyZone: Codable, Equatable {
        let center: RidePoint
        let radiusMeters: Double
        var valid: Bool { center.valid && radiusMeters.isFinite && (1...100_000).contains(radiusMeters) }
    }
    struct Split: Identifiable {
        let id: Int
        let distanceKm: Double
        let seconds: Double
    }
    var kilometerSplits: [Split] {
        var splits: [Split] = []
        var distance = 0.0
        var elapsed = 0.0
        var total = 0.0
        for (a,b) in connectedPairs {
            var segment = a.distance(to: b)
            var seconds = max(0, b.timestamp.timeIntervalSince(a.timestamp))
            while distance + segment >= 1000, segment > 0 {
                let used = 1000 - distance
                let fraction = used / segment
                elapsed += seconds * fraction
                total += used
                splits.append(Split(id: splits.count + 1, distanceKm: total / 1000, seconds: elapsed))
                segment -= used; seconds *= 1 - fraction; distance = 0; elapsed = 0
            }
            distance += segment; elapsed += seconds; total += segment
        }
        if distance > 0 { splits.append(Split(id: splits.count + 1, distanceKm: total / 1000, seconds: elapsed)) }
        return splits
    }
    // Break the track at hidden points so export does not connect private gaps.
    func exportSegments(trimMeters: Double, zones: [PrivacyZone] = []) -> [[RidePoint]] {
        guard trimMeters.isFinite, trimMeters >= 0, zones.allSatisfy(\.valid),
              !points.isEmpty else { return [] }
        var hiddenZones = zones
        if trimMeters > 0 {
            for segment in trackSegments {
                if let first = segment.first, let last = segment.last {
                    hiddenZones += [.init(center: first, radiusMeters: trimMeters), .init(center: last, radiusMeters: trimMeters)]
                }
            }
        }
        var segments: [[RidePoint]] = []
        var current: [RidePoint] = []
        for point in points {
            if point.breakBefore == true && !current.isEmpty {
                segments.append(current); current = []
            }
            let hidden = !point.valid || hiddenZones.contains { $0.center.distance(to: point) <= $0.radiusMeters }
            if hidden {
                if !current.isEmpty { segments.append(current); current = [] }
            } else {
                // Conservative triangle-inequality check: two visible fixes may still
                // straddle a private circle. Never draw such a connecting segment.
                if let prior = current.last, hiddenZones.contains(where: {
                    $0.center.distance(to: prior) + $0.center.distance(to: point) <= prior.distance(to: point) + 2 * $0.radiusMeters
                }) {
                    segments.append(current); current = []
                }
                current.append(point)
            }
        }
        if !current.isEmpty { segments.append(current) }
        return segments
    }
    func exportPoints(trimMeters: Double) -> [RidePoint] { exportSegments(trimMeters: trimMeters).flatMap { $0 } }

    enum Format: String, CaseIterable {
        case gpx, geojson, csv
    }

    func export(_ format: Format, trimMeters: Double, zones: [PrivacyZone] = []) throws -> Data {
        let segments = exportSegments(trimMeters: trimMeters, zones: zones)
        let iso = ISO8601DateFormatter()
        switch format {
        case .gpx:
            let track = segments.map { points in
                "<trkseg>" + points.map { "<trkpt lat=\"\($0.latitude)\" lon=\"\($0.longitude)\"><ele>\($0.altitude)</ele><time>\(iso.string(from: $0.timestamp))</time></trkpt>" }.joined() + "</trkseg>"
            }.joined()
            return Data(("<?xml version=\"1.0\" encoding=\"UTF-8\"?><gpx version=\"1.1\" creator=\"OpenSAB\" xmlns=\"http://www.topografix.com/GPX/1/1\"><trk>" + track + "</trk></gpx>").utf8)
        case .geojson:
            let geometries: [[String: Any]] = segments.map { segment in
                let coordinates = segment.map { [$0.longitude, $0.latitude, $0.altitude] }
                if coordinates.count == 1 { return ["type": "Point", "coordinates": coordinates[0]] }
                return ["type": "LineString", "coordinates": coordinates]
            }
            let geometry: [String: Any] = ["type": "GeometryCollection", "geometries": geometries]
            return try JSONSerialization.data(withJSONObject: ["type": "Feature", "properties": [:], "geometry": geometry], options: [.sortedKeys])
        case .csv:
            let rows = segments.enumerated().flatMap { index, segment in
                segment.map { "\(iso.string(from: $0.timestamp)),\($0.latitude),\($0.longitude),\($0.altitude),\(index + 1)" }
            }
            return Data((["time,latitude,longitude,altitude_m,segment"] + rows).joined(separator: "\n").utf8)
        }
    }
}
