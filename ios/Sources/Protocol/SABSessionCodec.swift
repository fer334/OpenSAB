// SPDX-License-Identifier: GPL-3.0-or-later
// Port of the open-source OpenSAB protocol codec. Algorithm choices are legacy
// wire compatibility, never used to protect unrelated local app data.
import Foundation

enum SABSessionCodec {
    static func crc16(_ bytes: Data) -> UInt16 {
        var crc: UInt16 = 0
        for byte in bytes {
            crc ^= UInt16(byte)
            for _ in 0..<8 { crc = crc & 1 == 1 ? (crc >> 1) ^ 0xA001 : crc >> 1 }
        }
        return crc
    }
    static func crcBytes(_ bytes: Data) -> Data {
        let crc = crc16(bytes)
        return Data([UInt8(truncatingIfNeeded: crc), UInt8(truncatingIfNeeded: crc >> 8)])
    }
    static func exchangeKey(from block: Data) -> Data? {
        guard block.count == 128 else { return nil }
        let key = Data(block.dropFirst(110).prefix(16))
        guard crcBytes(key) == Data(block.suffix(2)) else { return nil }
        return key
    }
    static var validationPlaintext: Data { Data([3]) + crcBytes(Data([3])) }
    static func acceptedCounter(_ response: Data) -> UInt32? {
        let b = Array(response)
        guard b.count >= 5, b[0] == 1 else { return nil }
        return UInt32(b[1]) | (UInt32(b[2]) << 8) | (UInt32(b[3]) << 16) | (UInt32(b[4]) << 24)
    }
    static func modulus(fromPKCS1 data: Data) -> Data? {
        let bytes = Array(data)
        var i = 0
        func tlv(_ tag: UInt8) -> Range<Int>? {
            guard i + 2 <= bytes.count, bytes[i] == tag else { return nil }
            i += 1
            let first = Int(bytes[i]); i += 1
            var length = first
            if first & 0x80 != 0 {
                let count = first & 0x7f
                guard count > 0, count <= 2, i + count <= bytes.count else { return nil }
                length = 0
                for _ in 0..<count { length = length * 256 + Int(bytes[i]); i += 1 }
            }
            guard length >= 0, i + length <= bytes.count else { return nil }
            let range = i..<(i + length); i += length
            return range
        }
        guard let sequence = tlv(0x30), sequence.upperBound == bytes.count else { return nil }
        i = sequence.lowerBound
        guard let modulus = tlv(0x02), let exponent = tlv(0x02),
              i == sequence.upperBound, Array(bytes[exponent]) == [1, 0, 1] else { return nil }
        var result = Array(bytes[modulus])
        if result.count == 129 && result.first == 0 { result.removeFirst() }
        return result.count == 128 && (result.first ?? 0) >= 0x80 ? Data(result) : nil
    }
}
