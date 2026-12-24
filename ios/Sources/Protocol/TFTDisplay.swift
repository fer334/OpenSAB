// SPDX-License-Identifier: GPL-3.0-or-later
// Companion display types ported from OpenSAB's published projection frames.
// Icon IDs are scoped to the content slot, never used as native vehicle controls.
import Foundation

enum TFTContentIcon: UInt8 {
    case navigation = 2, music = 3, message = 4, weather = 90, noWeather = 91
    case straight = 39, arrive = 40, depart = 41, turnRight = 44, sharpRight = 45, slightRight = 46
    case uTurn = 47, roundabout = 49, turnLeft = 53, sharpLeft = 54, slightLeft = 55, uTurnLeft = 56
    case musicPlayer = 111
}

enum TFTMenuItem: String, CaseIterable {
    case navigation = "Navigation", music = "Music", weather = "Weather", messages = "Messages", info = "OpenSAB"
    var icon: TFTContentIcon? {
        switch self {
        case .navigation: return .navigation
        case .music: return .music
        case .weather: return .weather
        case .messages: return .message
        case .info: return nil
        }
    }
    var unavailable: String {
        switch self {
        case .navigation: return "Start route on iPhone"
        case .music: return "Authorize Apple Music"
        case .weather: return "Refresh on iPhone"
        case .messages: return "Phone notification access unavailable"
        case .info: return "iOS companion"
        }
    }
}

struct TFTCard: Equatable {
    let header: String
    let line1: String
    let line2: String
    var icon: TFTContentIcon? = nil
    var menu = false
    func encode(id: UInt8) -> Data {
        if menu {
            return SABProjectionCodec.menuCard(id: id, header: header, line1: line1, line2: line2, icon: icon)
        }
        return SABProjectionCodec.liveCard(id: id, header: header, line1: line1, line2: line2, icon: icon)
    }
}

struct TFTMenu {
    private(set) var index = 0
    var item: TFTMenuItem { TFTMenuItem.allCases[index] }
    mutating func move(_ delta: Int) {
        let count = TFTMenuItem.allCases.count
        index = (index + delta % count + count) % count
    }
    var card: TFTCard {
        TFTCard(header: "OpenSAB", line1: item.rawValue, line2: "\(index+1)/\(TFTMenuItem.allCases.count)", icon: item.icon, menu: true)
    }
}
