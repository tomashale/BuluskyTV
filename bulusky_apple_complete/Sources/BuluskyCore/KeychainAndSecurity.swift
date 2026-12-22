import CryptoKit
import Foundation
import Security

public enum SecurityStore {
    private static let service = "com.bulusky.tv.credentials"

    public static func saveSecret(account: String, secret: String) -> Bool {
        guard let data = secret.data(using: .utf8) else { return false }
        deleteSecret(account: account)
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecValueData as String: data,
            kSecAttrAccessible as String: kSecAttrAccessibleWhenUnlockedThisDeviceOnly
        ]
        return SecItemAdd(query as CFDictionary, nil) == errSecSuccess
    }

    public static func readSecret(account: String) -> String? {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        guard SecItemCopyMatching(query as CFDictionary, &result) == errSecSuccess,
              let data = result as? Data else {
            return nil
        }
        return String(data: data, encoding: .utf8)
    }

    public static func deleteSecret(account: String) {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: account
        ]
        SecItemDelete(query as CFDictionary)
    }

    public static func sha256Hex(_ input: String) -> String {
        let digest = SHA256.hash(data: Data(input.utf8))
        return digest.map { String(format: "%02x", $0) }.joined()
    }

    public static func redactUrl(_ rawUrl: String) -> String {
        var output = rawUrl
        let patterns = [
            "://[^@/\\s]+@",
            "(/(?:live|movie|series)/)[^/]+/[^/]+/",
            "(?i)(password|pass|pwd|token|auth|key|sig|username|user)=[^&\\s]+"
        ]
        let replacements = [
            "://***:***@",
            "$1***/***/",
            "$1=***"
        ]
        for (pat, rep) in zip(patterns, replacements) {
            if let regex = try? NSRegularExpression(pattern: pat) {
                let range = NSRange(output.startIndex..<output.endIndex, in: output)
                output = regex.stringByReplacingMatches(in: output, range: range, withTemplate: rep)
            }
        }
        return output
    }
}
