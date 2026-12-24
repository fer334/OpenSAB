import Foundation
import XCTest
@testable import OpenSABProtocol

final class SABSessionCodecTests: XCTestCase {
    func testCRCAndValidation() {
        XCTAssertEqual(SABSessionCodec.crc16(Data("123456789".utf8)), 0xbb3d)
        XCTAssertEqual(SABSessionCodec.validationPlaintext, Data([3, 0x40, 0x01]))
    }
    func testExchangeIntegrityAndRejectedStatus() {
        let key = Data((0..<16).map(UInt8.init))
        var block = Data(repeating: 0, count: 110) + key + SABSessionCodec.crcBytes(key)
        XCTAssertEqual(SABSessionCodec.exchangeKey(from: block), key)
        block[127] ^= 1
        XCTAssertNil(SABSessionCodec.exchangeKey(from: block))
        XCTAssertNil(SABSessionCodec.acceptedCounter(Data([0, 1, 2, 3, 4])))
        XCTAssertEqual(SABSessionCodec.acceptedCounter(Data([1, 1, 2, 3, 4])), 0x04030201)
    }
    func testDERPublicKey() {
        let modulo = Data(repeating: 0x91, count: 128)
        let der = Data([0x30, 0x81, 0x89, 0x02, 0x81, 0x81, 0]) + modulo + Data([0x02, 3, 1, 0, 1])
        XCTAssertEqual(SABSessionCodec.modulus(fromPKCS1: der), modulo)
        XCTAssertNil(SABSessionCodec.modulus(fromPKCS1: Data([0x30, 0x81, 0x89])))
    }
}

#if canImport(Security) && canImport(CommonCrypto)
import Security
final class AppleSABCryptoTests: XCTestCase {
    func testAppleAESWireRoundTrip() throws {
        let key = Data(repeating: 0x11, count: 16)
        let plaintext = SABSessionCodec.validationPlaintext
        let encrypted = try SABSessionCrypto.aes(plaintext, key: key, encrypt: true)
        XCTAssertEqual(encrypted.count, 16)
        XCTAssertEqual(try SABSessionCrypto.aes(encrypted, key: key, encrypt: false), plaintext)
    }
    func testEphemeralExchangeRoundTrip() throws {
        let pair = try SABSessionCrypto.generateKey()
        XCTAssertEqual(pair.modulus.count, 128)
        let key = Data(repeating: 0x76, count: 16)
        let plain = Data(repeating: 0, count: 110) + key + SABSessionCodec.crcBytes(key)
        let publicKey = try XCTUnwrap(SecKeyCopyPublicKey(pair.privateKey))
        let encrypted = try XCTUnwrap(SecKeyCreateEncryptedData(publicKey, .rsaEncryptionRaw, plain as CFData, nil) as Data?)
        XCTAssertEqual(try SABSessionCrypto.decryptExchange(encrypted, using: pair.privateKey), key)
    }
}
#endif
