// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

/// Only user-entered or explicitly picked numbers and outbound drafts. No incoming notification data.
struct FavoriteContact: Codable, Hashable, Identifiable {
    let label: String
    let number: String
    var id: String { number }
}

enum CommunicationDraft {
    static let quickReplies = [
        "I'm riding right now. I'll reply when I stop.",
        "I'll call you back when I can.",
        "I'm on my way."
    ]

    /// Accept common visual formatting, but never turn a string containing other
    /// characters into a dialable number (e.g. post-dial sequences or USSD).
    static func dialNumber(_ raw: String) -> String? {
        let formatting = CharacterSet(charactersIn: " ()-.\u{00a0}\u{202f}")
        let number = String(raw.unicodeScalars.filter { !formatting.contains($0) })
        let digits = number.hasPrefix("+") ? String(number.dropFirst()) : number
        guard (1...15).contains(digits.count),
              digits.utf8.allSatisfy({ (48...57).contains($0) }) else { return nil }
        return number
    }

    /// WhatsApp's documented click-to-chat URL needs an explicit international
    /// number. No guess at a country code and no browser fallback.
    static func whatsAppURL(recipient: String, text: String) -> URL? {
        guard let number = dialNumber(recipient), number.hasPrefix("+") else { return nil }
        let digits = String(number.dropFirst())
        guard (7...15).contains(digits.count), digits.first != "0" else { return nil }
        var link = URLComponents()
        link.scheme = "https"
        link.host = "wa.me"
        link.path = "/" + digits
        if !text.isEmpty {
            link.queryItems = [URLQueryItem(name: "text", value: text)]
            // Preserve literal + for form-style decoders as well as RFC 3986 parsers.
            link.percentEncodedQuery = link.percentEncodedQuery?.replacingOccurrences(of: "+", with: "%2B")
        }
        return link.url
    }
}
