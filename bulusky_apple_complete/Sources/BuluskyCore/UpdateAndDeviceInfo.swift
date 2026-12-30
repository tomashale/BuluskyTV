import Foundation
#if canImport(UIKit)
import UIKit
#endif

public struct DeviceVersionInfo: Equatable {
    public let platform: BuluskyPlatform
    public let osVersion: String
    public let architecture: String
    public let appVersionName: String
    public let appVersionCode: Int
}

public struct OtaManifest: Codable, Equatable {
    public let platform: BuluskyPlatform
    public let versionName: String
    public let versionCode: Int
    public let downloadUrl: String
    public let sha256: String
    public let packageName: String
    public let minOSVersion: String
    public let releaseNotes: String
    public let mandatory: Bool
    public let publishedAt: String
}

public struct UpdateCheckResult: Equatable {
    public let hasUpdate: Bool
    public let isCompatible: Bool
    public let message: String
    public let manifest: OtaManifest?
}

public enum AppleDeviceDetector {
    public static func detect(for platform: BuluskyPlatform) -> DeviceVersionInfo {
        let os = ProcessInfo.processInfo.operatingSystemVersion
        let osString = "\(os.majorVersion).\(os.minorVersion).\(os.patchVersion)"
        #if arch(arm64)
        let arch = "arm64"
        #elseif arch(x86_64)
        let arch = "x86_64"
        #else
        let arch = "unknown"
        #endif
        let info = Bundle.main.infoDictionary
        let versionName = info?["CFBundleShortVersionString"] as? String ?? "1.0.0"
        let versionCode = Int(info?["CFBundleVersion"] as? String ?? "100") ?? 100
        return DeviceVersionInfo(
            platform: platform,
            osVersion: osString,
            architecture: arch,
            appVersionName: versionName,
            appVersionCode: versionCode
        )
    }
}

public enum UpdateEvaluator {
    /// Checks version compatibility without bypassing App Store / Developer ID security rules.
    public static func evaluate(manifest: OtaManifest, device: DeviceVersionInfo) -> UpdateCheckResult {
        guard manifest.platform == device.platform else {
            return UpdateCheckResult(hasUpdate: false, isCompatible: false, message: "更新清单平台不匹配。", manifest: nil)
        }
        guard manifest.downloadUrl.lowercased().hasPrefix("https://") else {
            return UpdateCheckResult(hasUpdate: false, isCompatible: false, message: "更新地址必须使用 HTTPS。", manifest: nil)
        }
        if compareVersion(device.osVersion, manifest.minOSVersion) < 0 {
            return UpdateCheckResult(
                hasUpdate: manifest.versionCode > device.appVersionCode,
                isCompatible: false,
                message: "发现新版本 \(manifest.versionName)，但需系统 ≥ \(manifest.minOSVersion)（当前 \(device.osVersion)）。",
                manifest: manifest
            )
        }
        guard manifest.versionCode > device.appVersionCode else {
            return UpdateCheckResult(hasUpdate: false, isCompatible: true, message: "当前已是最新版本 \(device.appVersionName)。", manifest: manifest)
        }
        let hint: String
        switch device.platform {
        case .ios, .ipados, .tvos:
            hint = "请下载未签名包，自行签名后安装（应用内不能直接安装）。"
        case .macos:
            hint = "请下载后手动替换应用（未签名包，首次打开需在系统设置中允许）。"
        default:
            hint = "请下载新版本后手动安装。"
        }
        return UpdateCheckResult(
            hasUpdate: true,
            isCompatible: true,
            message: "发现新版本 \(manifest.versionName)，\(hint)",
            manifest: manifest
        )
    }

    private static func compareVersion(_ lhs: String, _ rhs: String) -> Int {
        let a = lhs.split(separator: ".").map { Int($0) ?? 0 }
        let b = rhs.split(separator: ".").map { Int($0) ?? 0 }
        let n = max(a.count, b.count)
        for i in 0..<n {
            let va = i < a.count ? a[i] : 0
            let vb = i < b.count ? b[i] : 0
            if va != vb { return va < vb ? -1 : 1 }
        }
        return 0
    }
}

public extension BuluskyPlatform {
    /// Compile-time platform of the running Apple app (tvOS included).
    static var currentApple: BuluskyPlatform {
        #if os(tvOS)
        return .tvos
        #elseif os(macOS)
        return .macos
        #elseif os(iOS)
        #if targetEnvironment(macCatalyst)
        return .macos
        #else
        return UIDevice.current.userInterfaceIdiom == .pad ? .ipados : .ios
        #endif
        #else
        return .ios
        #endif
    }

    var appleDisplayName: String {
        switch self {
        case .ios: return "iPhone"
        case .ipados: return "iPad"
        case .macos: return "macOS"
        case .tvos: return "Apple TV"
        case .androidMobile: return "Android 手机"
        case .androidTV: return "Android TV"
        case .windows: return "Windows"
        }
    }
}
