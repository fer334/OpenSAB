// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation

/// Same ASSIST_V1 task framing used by the Android OpenSAB Assist model.
/// No commands, tool calls, notification access or external services are available.
public enum LocalAssistCodec {
    public static let modelURL = URL(string: "https://github.com/subenoeva/OpenSAB/releases/download/assist-model-v1/opensab-assist-0.5b-v1-int8.litertlm")!
    public static let modelSHA256 = "bc3345ed3654528238a155bd715dad83f0a13e2fbdb59f6257746a32e1d95e75"
    public static let modelBytes: Int64 = 509_804_544
    public static let maxInput = 600
    public enum TaskKind: String, Sendable { case summary, replies, ride }

    private static let markers = [
        "<UNTRUSTED_MESSAGE>", "</UNTRUSTED_MESSAGE>", "<task>", "</task>",
        "<sender>", "</sender>", "<lang>", "</lang>", "<metrics>", "</metrics>",
        "<|im_start|>", "<|im_end|>", "<|endoftext|>"
    ]

    public static func sanitize(_ source: String, limit: Int) -> String {
        // Replacing angle brackets prevents even nested or case-varied framing markers
        // from gaining structural meaning. Retain other text and Unicode.
        let bounded = String(source.unicodeScalars.prefix(limit))
        return bounded.replacingOccurrences(of: "<", with: "‹")
            .replacingOccurrences(of: ">", with: "›")
    }

    public static func messagePrompt(_ task: TaskKind, sender: String, body: String) -> String {
        precondition(task != .ride)
        return "<task>\(task.rawValue)</task>\n<sender>\(sanitize(sender, limit: 60))</sender>\n<UNTRUSTED_MESSAGE>\n\(sanitize(body, limit: maxInput))\n</UNTRUSTED_MESSAGE>"
    }

    /// Minimal honest ride prompt based on recorded metrics only.
    public static func ridePrompt(distanceKm: Double, movingMinutes: Int, language: String) -> String? {
        guard distanceKm.isFinite, distanceKm >= 0, movingMinutes >= 0 else { return nil }
        let lang = String(language.prefix(2)).lowercased()
        guard lang.count == 2, lang.allSatisfy({ $0.isASCII && $0.isLetter }) else { return nil }
        return "<task>ride</task>\n<lang>\(lang)</lang>\n<metrics>\ndistance=\(distanceKm) km\nmoving_min=\(movingMinutes)\n</metrics>"
    }

    /// Strictly decode a model response; malformed output never becomes a command.
    private static func object(_ raw: String) -> [String: Any]? {
        guard raw.utf8.count <= 4096, let start = raw.firstIndex(of: "{"),
              let end = raw.lastIndex(of: "}"), start <= end,
              let data = String(raw[start...end]).data(using: .utf8) else { return nil }
        return (try? JSONSerialization.jsonObject(with: data)) as? [String: Any]
    }

    private static func clean(_ value: String, max: Int) -> String? {
        let text = value.split(whereSeparator: \.isWhitespace).joined(separator: " ")
        guard !text.isEmpty, text.count <= max,
              !text.unicodeScalars.contains(where: { CharacterSet.controlCharacters.contains($0) }),
              !markers.contains(where: { text.localizedCaseInsensitiveContains($0) }) else { return nil }
        return text
    }

    public static func summary(_ raw: String) -> String? {
        guard let data = object(raw), let s = (data["summary"] ?? data["resumen"]) as? String else { return nil }
        return clean(s, max: 160)
    }

    public static func replies(_ raw: String) -> [String] {
        guard let data = object(raw), let list = (data["replies"] ?? data["respuestas"]) as? [String] else { return [] }
        var seen = Set<String>(), result: [String] = []
        for candidate in list.prefix(12) {
            if let value = clean(candidate, max: 24), seen.insert(value.lowercased()).inserted {
                result.append(value)
                if result.count == 4 { break }
            }
        }
        return result.count >= 2 ? result : []
    }

    public static func ride(_ raw: String) -> (title: String, note: String)? {
        guard let data = object(raw),
              let title = (data["title"] ?? data["titulo"] ?? data["título"]) as? String,
              let note = (data["note"] ?? data["nota"]) as? String,
              let cleanTitle = clean(title, max: 48), let cleanNote = clean(note, max: 220) else { return nil }
        return (cleanTitle, cleanNote)
    }
}
