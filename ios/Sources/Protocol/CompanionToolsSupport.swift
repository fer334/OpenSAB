// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

public enum GarageProximity {
    public static func isNear(distance: Double, accuracy: Double, radius: Double) -> Bool {
        // Be conservative about inaccurate location fixes.
        distance.isFinite && distance >= 0 && accuracy.isFinite && accuracy >= 0 &&
            (50...500).contains(radius) && distance + accuracy <= radius
    }
}

public enum WeatherCondition {
    public static func label(_ code: Int) -> String {
        switch code {
        case 0: return "Clear"
        case 1: return "Mostly clear"
        case 2: return "Partly cloudy"
        case 3: return "Overcast"
        case 45, 48: return "Fog"
        case 51, 53, 55: return "Drizzle"
        case 56, 57: return "Freezing drizzle"
        case 61, 63, 65: return "Rain"
        case 66, 67: return "Freezing rain"
        case 71, 73, 75, 77: return "Snow"
        case 80, 81, 82: return "Rain showers"
        case 85, 86: return "Snow showers"
        case 95: return "Thunderstorm"
        case 96, 99: return "Thunderstorm with hail"
        default: return "Unknown (\(code))"
        }
    }
}

/// Metadata for the fork's immutable per-commit unsigned preview artifacts.
/// This validates exact filenames and URLs, not Apple code signing.
public struct IOSPreviewRelease: Decodable {
    public static let repository = "fer334/OpenSAB"
    public static let ipaName = "OpenSAB-iOS-unsigned.ipa"
    public static let checksumName = ipaName + ".sha256"
    public struct Asset: Decodable {
        public let name: String
        public let browser_download_url: URL
        public let size: Int
        public let digest: String?
    }
    public let tag_name: String
    public let html_url: URL
    public let draft: Bool
    public let prerelease: Bool
    public let assets: [Asset]
    public var expectedPage: String { "https://github.com/\(Self.repository)/releases/tag/\(tag_name)" }

    public static func tag(forSHA sha: String) -> String? {
        guard sha.count == 40, sha.allSatisfy({ "0123456789abcdef".contains($0) }) else { return nil }
        return "ios-preview-" + sha.prefix(12)
    }
    public func verifiedAssets(forSHA sha: String) -> (ipa: Asset, checksum: Asset)? {
        guard !draft, prerelease, tag_name == Self.tag(forSHA: sha),
              html_url.absoluteString == expectedPage else { return nil }
        func asset(_ name: String) -> Asset? {
            let matching = assets.filter { $0.name == name }
            guard matching.count == 1, let item = matching.first, item.size > 0,
                  item.browser_download_url.absoluteString == "https://github.com/\(Self.repository)/releases/download/\(tag_name)/\(name)" else { return nil }
            return item
        }
        guard let ipa = asset(Self.ipaName), let checksum = asset(Self.checksumName),
              checksum.size < 4096 else { return nil }
        return (ipa, checksum)
    }
    public static func checksum(from data: Data, fileName: String = ipaName) -> String? {
        guard data.count < 4096, let text = String(data: data, encoding: .utf8) else { return nil }
        let fields = text.split(whereSeparator: \.isWhitespace)
        guard fields.count == 2, fields[1] == fileName || fields[1] == "*" + fileName,
              fields[0].count == 64, fields[0].allSatisfy({ "0123456789abcdefABCDEF".contains($0) }) else { return nil }
        return fields[0].lowercased()
    }
}
