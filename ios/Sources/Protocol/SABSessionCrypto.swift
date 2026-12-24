#if canImport(Security) && canImport(CommonCrypto)
// SPDX-License-Identifier: GPL-3.0-or-later
import Foundation
import Security
import CommonCrypto

enum SABSessionCrypto {
    enum Failure: Error { case unsupported, malformed, rejected, keychain }
    static func generateKey() throws -> (privateKey: SecKey, modulus: Data) {
        let attrs: [String: Any] = [kSecAttrKeyType as String: kSecAttrKeyTypeRSA,
                                    kSecAttrKeySizeInBits as String: 1024,
                                    kSecAttrIsPermanent as String: false]
        guard let privateKey = SecKeyCreateRandomKey(attrs as CFDictionary, nil),
              let publicKey = SecKeyCopyPublicKey(privateKey),
              let der = SecKeyCopyExternalRepresentation(publicKey, nil) as Data?,
              let modulus = SABSessionCodec.modulus(fromPKCS1: der),
              SecKeyIsAlgorithmSupported(privateKey, .decrypt, .rsaEncryptionRaw) else { throw Failure.unsupported }
        return (privateKey, modulus)
    }
    static func decryptExchange(_ ciphertext: Data, using privateKey: SecKey) throws -> Data {
        guard ciphertext.count == 128,
              let raw = SecKeyCreateDecryptedData(privateKey, .rsaEncryptionRaw, ciphertext as CFData, nil) as Data?,
              raw.count <= 128 else { throw Failure.malformed }
        let block = Data(repeating: 0, count: 128 - raw.count) + raw
        guard let key = SABSessionCodec.exchangeKey(from: block) else { throw Failure.malformed }
        return key
    }
    static func aes(_ data: Data, key: Data, encrypt: Bool) throws -> Data {
        guard key.count == 16, !data.isEmpty, encrypt || data.count % 16 == 0 else { throw Failure.malformed }
        // The upstream Bluetooth protocol requires ECB. Do not use this helper for storage.
        let capacity = data.count + kCCBlockSizeAES128
        var output = Data(count: capacity)
        var written = 0
        let status = output.withUnsafeMutableBytes { out in
            data.withUnsafeBytes { input in
                key.withUnsafeBytes { secret in
                    CCCrypt(CCOperation(encrypt ? kCCEncrypt : kCCDecrypt),
                            CCAlgorithm(kCCAlgorithmAES),
                            CCOptions(kCCOptionECBMode | (encrypt ? kCCOptionPKCS7Padding : 0)),
                            secret.baseAddress, key.count, nil, input.baseAddress, data.count,
                            out.baseAddress, capacity, &written)
                }
            }
        }
        guard status == kCCSuccess else { throw Failure.malformed }
        output.count = written
        if !encrypt, let last = output.last, last >= 1, last <= 16,
           output.count >= Int(last), output.suffix(Int(last)).allSatisfy({ $0 == last }) {
            output.removeLast(Int(last))
        }
        return output
    }
    private static func query(_ id: UUID) -> [String: Any] {
        [kSecClass as String: kSecClassGenericPassword,
         kSecAttrService as String: "org.opensab.ios.tft-session",
         kSecAttrAccount as String: id.uuidString]
    }
    static func load(_ id: UUID) -> Data? {
        var request = query(id)
        request[kSecReturnData as String] = true
        request[kSecMatchLimit as String] = kSecMatchLimitOne
        var result: CFTypeRef?
        guard SecItemCopyMatching(request as CFDictionary, &result) == errSecSuccess,
              let value = result as? Data, value.count == 16 else { return nil }
        return value
    }
    static func store(_ key: Data, for id: UUID) throws {
        guard key.count == 16 else { throw Failure.malformed }
        let request = query(id)
        let status = SecItemUpdate(request as CFDictionary, [kSecValueData as String: key] as CFDictionary)
        if status == errSecItemNotFound {
            var item = request
            item[kSecValueData as String] = key
            item[kSecAttrAccessible as String] = kSecAttrAccessibleWhenUnlockedThisDeviceOnly
            guard SecItemAdd(item as CFDictionary, nil) == errSecSuccess else { throw Failure.keychain }
        } else if status != errSecSuccess { throw Failure.keychain }
    }
}

#endif
