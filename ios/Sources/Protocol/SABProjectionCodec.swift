// SPDX-License-Identifier: GPL-3.0-or-later
// Port of the GPL OpenSAB assignment and Mystery Box live-card subset.
// No firmware, arbitrary commands, blind writes, or native gauge controls.
import Foundation

enum SABProjectionCodec {
    static var assignments: [Data] {
        var records = [Data([1,0,1,5,1,7,0x80,0]), Data([1,0,2,6,1,7,0x81,0])]
        let functions: [UInt8] = [1,2,3,4,7,8,9,10]
        for function in functions {
            records.append(Data([1,0,UInt8(records.count + 1),function,2]))
        }
        let colors: [[UInt8]] = [
            [0xD6,0x47,0x47],[0x38,0xA8,0x43],[0x30,0x9A,0x87],[0x24,0x73,0x65],[0x0B,0x27,0x22],
            [0x78,0x46,0xA3],[0x57,0x32,0x7A],[0x27,0x16,0x37],[0x45,0x7A,0xB1],[0x34,0x5C,0x86],
            [0x12,0x1F,0x2C],[0xD8,0x84,0x2B],[0xAA,0x69,0x27],[0x4C,0x28,0x0A],[0x71,0x71,0x71],
            [0x4B,0x4B,0x4B],[0x27,0x27,0x27]]
        for (index, rgb) in colors.enumerated() {
            records.append(Data([2,0,UInt8(records.count + 1),UInt8(index + 2)] + rgb))
        }
        return records
    }
    enum Answer: Equatable { case unrelated, accepted, rejected }
    static func assignmentAnswer(_ response: Data, to record: Data) -> Answer {
        let received = Array(response), sent = Array(record)
        guard (4...5).contains(received.count), sent.count >= 3,
              received[0] == sent[0], received[1] == sent[1], received[2] == sent[2] else { return .unrelated }
        return [UInt8(1), 0x0d].contains(received[3]) ? .accepted : .rejected
    }
    static func receipt(_ response: Data, command: UInt8, id: UInt8) -> Answer {
        let b = Array(response)
        guard (3...4).contains(b.count), b[0] == command, b[1] == id else { return .unrelated }
        return b[2] == 0 || b[2] == 1 ? .accepted : .rejected
    }
    static func requestMode(id: UInt8) -> Data { Data([0x0a, id]) }
    static func textTLV(_ text: String) -> Data {
        let safe = text.unicodeScalars.filter { !CharacterSet.controlCharacters.contains($0) }
        var bytes = Data()
        for scalar in safe {
            let encoded = Data(String(scalar).utf8)
            if bytes.count + encoded.count > 30 { break }
            bytes += encoded
        }
        if bytes.isEmpty { return Data([0]) }
        return Data([UInt8(bytes.count)]) + bytes + Data([0]) // fixed white
    }
    static func liveCard(id: UInt8, header: String, line1: String, line2: String, icon: TFTContentIcon? = nil) -> Data {
        // fixed black backgrounds, no action icons; content icon uses its slot-specific tint.
        Data([1,id,1]) + textTLV(header) + Data([2,1,0,0,1]) + iconBytes(icon) + textTLV(line1) + textTLV(line2)
    }
    // Fixed colors, slot-correct optional tints. No unknown action IDs.
    private static func iconBytes(_ icon: TFTContentIcon?) -> Data {
        icon.map { Data([$0.rawValue, 0]) } ?? Data([0])
    }

    static func menuCard(id: UInt8, header: String, line1: String, line2: String, icon: TFTContentIcon?) -> Data {
        // Body type 1, arrows up/down/back/select with white tint.
        Data([1,id,1]) + textTLV(header) + Data([1,1,3,0,4,0,1,0,2,0])
            + iconBytes(icon) + textTLV(line1) + textTLV(line2)
    }
}
