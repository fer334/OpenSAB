// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

/// Two atomic files, not a single periodically rewritten history. The active
/// snapshot is intentionally independent of the archive and never restored twice.
struct RideArchive {
    let directory: URL
    private var history: URL { directory.appendingPathComponent("rides.json") }
    private var checkpoint: URL { directory.appendingPathComponent("active-ride.json") }
    private var privacy: URL { directory.appendingPathComponent("ride-private-zones.json") }

    private func decoder() -> JSONDecoder { JSONDecoder() }
    private func read<T: Decodable>(_ type: T.Type, from url: URL) throws -> T? {
        guard FileManager.default.fileExists(atPath: url.path) else { return nil }
        return try decoder().decode(type, from: Data(contentsOf: url))
    }
    private func write<T: Encodable>(_ value: T, to url: URL) throws {
        let data = try JSONEncoder().encode(value)
        #if os(iOS)
        try data.write(to: url, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        #else
        try data.write(to: url, options: .atomic)
        #endif
    }
    func loadRecords() throws -> [RideRecord] {
        // Legacy history may contain an unfinished record.
        let saved = try read([RideRecord].self, from: history) ?? []
        var records = saved.map { record -> RideRecord in
            var ride = record
            if ride.end == nil { ride.end = ride.points.last?.timestamp ?? ride.start }
            return ride
        }
        let pending = try read(RideRecord.self, from: checkpoint)
        if var ride = pending, !records.contains(where: { $0.id == ride.id }) {
            ride.end = ride.end ?? ride.points.last?.timestamp ?? ride.start
            records.insert(ride, at: 0)
        }
        if pending != nil || saved.contains(where: { $0.end == nil }) {
            try saveRecords(records)
            try clearCheckpoint()
        }
        return records
    }
    func saveRecords(_ records: [RideRecord]) throws { try write(records, to: history) }
    func saveCheckpoint(_ ride: RideRecord) throws { try write(ride, to: checkpoint) }
    func clearCheckpoint() throws {
        if FileManager.default.fileExists(atPath: checkpoint.path) {
            try FileManager.default.removeItem(at: checkpoint)
        }
    }
    func loadZones() throws -> [RideRecord.PrivacyZone] {
        let zones = try read([RideRecord.PrivacyZone].self, from: privacy) ?? []
        guard zones.allSatisfy(\.valid) else { throw CocoaError(.fileReadCorruptFile) }
        return zones
    }
    func saveZones(_ zones: [RideRecord.PrivacyZone]) throws {
        guard zones.allSatisfy(\.valid) else { throw CocoaError(.fileWriteUnknown) }
        try write(zones, to: privacy)
    }
}
