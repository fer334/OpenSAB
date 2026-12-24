// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

/// An ANCS permission measurement is not proof of notification delivery.
/// No notification title, message, or app identifier is stored here.
enum ANCSProbeState: Equatable {
    case inactive
    case connecting
    case connected(authorized: Bool)
    case disconnected(lastAuthorized: Bool?)
    var label: String {
        switch self {
        case .inactive: return "ANCS not requested for this connection"
        case .connecting: return "ANCS test: waiting for Bluetooth connection / iOS permission"
        case .connected(true): return "ANCS authorized by iOS — delivery not yet verified"
        case .connected(false): return "ANCS not authorized (may be pending or unsupported)"
        case .disconnected(let last):
            switch last {
            case true?: return "Disconnected — last ANCS authorization was granted"
            case false?: return "Disconnected — last ANCS authorization was not granted"
            case nil: return "Disconnected before ANCS authorization could be checked"
            }
        }
    }
    mutating func update(authorized: Bool) {
        switch self {
        case .connecting, .connected: self = .connected(authorized: authorized)
        default: break // stale events cannot start a probe
        }
    }
    mutating func end() {
        switch self {
        case .connecting: self = .disconnected(lastAuthorized: nil)
        case .connected(let authorized): self = .disconnected(lastAuthorized: authorized)
        default: break
        }
    }
}
