// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

struct RidePoint: Codable, Equatable {
    let latitude: Double
    let longitude: Double
    let altitude: Double
    let timestamp: Date

    var valid: Bool {
        latitude.isFinite && longitude.isFinite && altitude.isFinite &&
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
    var distanceMeters: Double {
        zip(points, points.dropFirst()).reduce(0) { $0 + $1.0.distance(to: $1.1) }
    }
    var duration: TimeInterval { max(0, (end ?? points.last?.timestamp ?? start).timeIntervalSince(start)) }
    var elevationGain: Double {
        zip(points, points.dropFirst()).reduce(0) { $0 + max(0, $1.1.altitude - $1.0.altitude) }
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

    struct PrivacyZone: Codable, Equatable {
        let center: RidePoint
        let radiusMeters: Double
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
        for (a,b) in zip(points, points.dropFirst()) {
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
        let trim = max(0, trimMeters)
        guard let first = points.first, let last = points.last else { return [] }
        var segments: [[RidePoint]] = []
        var current: [RidePoint] = []
        for point in points {
            let hidden = (trim > 0 && (first.distance(to: point) < trim || last.distance(to: point) < trim))
                || zones.contains { $0.radiusMeters > 0 && $0.center.distance(to: point) < $0.radiusMeters }
            if hidden {
                if !current.isEmpty { segments.append(current); current = [] }
            } else { current.append(point) }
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
        let p = segments.flatMap { $0 }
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
            let rows = p.map { "\(iso.string(from: $0.timestamp)),\($0.latitude),\($0.longitude),\($0.altitude)" }
            return Data((["time,latitude,longitude,altitude_m"] + rows).joined(separator: "\n").utf8)
        }
    }
}
