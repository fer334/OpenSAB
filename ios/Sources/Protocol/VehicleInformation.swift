// SPDX-License-Identifier: GPL-3.0-or-later
// Wire values and interpretation follow OpenSAB's SabGattUuids, VehicleInfoParsers
// and VehicleCapabilities (Kotlin); this is a read-only subset of the protocol.
import Foundation

enum VehicleField: String, CaseIterable, Identifiable {
    case vehicleType, displayCapability, switchType, category, series, destination
    var id: String { rawValue }

    var uuid: String {
        switch self {
        case .vehicleType: return "5738696D-45B3-475F-81D8-CC685D56EC18"
        case .displayCapability: return "0AD39E0B-B78D-4252-9917-1AA31A915DA7"
        case .switchType: return "DDD14E97-636D-4338-A798-94CF7CE13667"
        case .category: return "3F033888-0211-472E-9405-6525D4E4DDC7"
        case .series: return "5074E0E8-006F-41AC-AA0F-DE6E4649A830"
        case .destination: return "55F7910B-8CDA-458B-9B54-8A7DA8CD79D4"
        }
    }

    var title: String {
        switch self {
        case .vehicleType: return "Vehicle type"
        case .displayCapability: return "Display capabilities"
        case .switchType: return "Switch type"
        case .category: return "Category"
        case .series: return "Series code"
        case .destination: return "Destination code"
        }
    }

    func decode(_ data: Data) -> String? {
        let bytes = Array(data)
        guard let first = bytes.first else { return nil }
        switch self {
        case .displayCapability:
            let labels = [(0x01, "Indicator"), (0x02, "Pop-up"), (0x04, "Mystery box")]
                .filter { Int(first) & $0.0 != 0 }.map { $0.1 }
            let summary = labels.isEmpty ? "No recognized flags" : labels.joined(separator: ", ")
            return summary + String(format: " (0x%02X)", Int(first))
        case .series:
            guard bytes.count == 2 else { return nil }
            return String(format: "%04X", Int(first) | (Int(bytes[1]) << 8))
        case .switchType:
            guard bytes.count == 1 else { return nil }
            switch first {
            case 0: return "Reserved (0)"
            case 1: return "Type A (1)"
            case 2: return "Type B (2)"
            default: return String(format: "Unknown (0x%02X)", Int(first))
            }
        default:
            guard bytes.count == 1 else { return nil }
            return String(format: "%d (0x%02X)", Int(first), Int(first))
        }
    }
}
