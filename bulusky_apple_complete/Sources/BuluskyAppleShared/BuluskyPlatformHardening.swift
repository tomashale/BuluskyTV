import Foundation
import SwiftUI
import AVKit
import Security
import CoreMedia
import BuluskyCore
#if os(iOS) || os(tvOS)
import UIKit
#endif

// Apple platform hardening batch (13 items). Every entry is wired to a real
// call site; platform-limited features degrade honestly instead of faking UI.

// MARK: - 2. Version (single source: bundle, set from project.yml)

public enum BuluskyVersionInfo {
    public static var marketing: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleShortVersionString") as? String ?? "0.0.0"
    }
    public static var build: String {
        Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "0"
    }
    public static var display: String { "\(marketing) (\(build))" }

    /// Numeric dotted compare; "2.12.39" > "2.12.9". Non-numeric parts = 0.
    public static func isNewer(_ candidate: String, than current: String) -> Bool {
        func parts(_ s: String) -> [Int] {
            s.split(separator: ".").map { Int($0.filter(\.isNumber)) ?? 0 }
        }
        let a = parts(candidate), b = parts(current)
        for i in 0..<max(a.count, b.count) {
            let x = i < a.count ? a[i] : 0
            let y = i < b.count ? b[i] : 0
            if x != y { return x > y }
        }
        return false
    }
}

// MARK: - 3. Config schema versioning (preserve on upgrade/downgrade)

public enum BuluskyConfigSchema {
    /// Bump only with a decode-compatible migration. Older builds reading a
    /// newer file must not rewrite it (unknown fields would be lost), so
    /// AppState checks `isFromNewerBuild` and skips persist in that case.
    public static let current = 1
    public static func isFromNewerBuild(_ schemaVersion: Int) -> Bool {
        schemaVersion > current
    }
}

// MARK: - 4. Error classification (Chinese, actionable, no raw URLs)

public enum BuluskyErrorKind: String {
    case network, tlsCertificate, timeout, unauthorized, notFound
    case unsupportedFormat, server, cancelled, unknown

    public var chineseMessage: String {
        switch self {
        case .network: return "网络连接失败，请检查网络后重试。"
        case .tlsCertificate: return "服务器证书异常（可能已过期），请核对地址或联系源提供方。"
        case .timeout: return "连接超时，请稍后重试或切换线路。"
        case .unauthorized: return "账号或密码不正确，请重新填写。"
        case .notFound: return "地址不存在或已失效，请核对后重试。"
        case .unsupportedFormat: return "暂不支持该格式，请换一个源文件。"
        case .server: return "服务器暂时不可用，请稍后重试。"
        case .cancelled: return "已取消。"
        case .unknown: return "操作失败，请稍后重试。"
        }
    }

    public static func classify(_ error: Error) -> BuluskyErrorKind {
        let ns = error as NSError
        if ns.domain == NSURLErrorDomain {
            switch ns.code {
            case NSURLErrorCancelled: return .cancelled
            case NSURLErrorTimedOut: return .timeout
            case NSURLErrorSecureConnectionFailed, NSURLErrorServerCertificateHasBadDate,
                 NSURLErrorServerCertificateUntrusted, NSURLErrorServerCertificateHasUnknownRoot,
                 NSURLErrorServerCertificateNotYetValid, NSURLErrorClientCertificateRejected:
                return .tlsCertificate
            case NSURLErrorUserAuthenticationRequired, NSURLErrorUserCancelledAuthentication:
                return .unauthorized
            case NSURLErrorFileDoesNotExist, NSURLErrorResourceUnavailable:
                return .notFound
            case NSURLErrorNotConnectedToInternet, NSURLErrorNetworkConnectionLost,
                 NSURLErrorCannotConnectToHost, NSURLErrorCannotFindHost, NSURLErrorDNSLookupFailed:
                return .network
            default: return .unknown
            }
        }
        return .unknown
    }

    public static func classify(httpStatus: Int) -> BuluskyErrorKind {
        switch httpStatus {
        case 401, 403: return .unauthorized
        case 404, 410: return .notFound
        case 408, 504: return .timeout
        case 500...599: return .server
        default: return .unknown
        }
    }
}

// MARK: - 5. Performance guard (memory pressure -> shed caches, keep config)

public enum BuluskyPerformanceGuard {
    private static var observer: NSObjectProtocol?

    /// URLCache capped by the user's poster-cache setting; memory warning
    /// drops in-memory caches only. Config/subscriptions/mounts untouched.
    public static func install(posterCacheLimitMB: Int) {
        let mb = max(16, posterCacheLimitMB)
        URLCache.shared = URLCache(
            memoryCapacity: min(64, mb / 4) * 1024 * 1024,
            diskCapacity: mb * 1024 * 1024
        )
        #if os(iOS) || os(tvOS)
        if observer == nil {
            observer = NotificationCenter.default.addObserver(
                forName: UIApplication.didReceiveMemoryWarningNotification,
                object: nil, queue: .main
            ) { _ in
                URLCache.shared.removeAllCachedResponses()
            }
        }
        #endif
    }
}

// MARK: - 6/7. PiP + AirPlay (AVPlayer route only; VLCKit has no PiP surface)

#if os(iOS) || os(tvOS)
public struct BuluskyAirPlayButton: UIViewRepresentable {
    public init() {}
    public func makeUIView(context: Context) -> AVRoutePickerView {
        let view = AVRoutePickerView()
        view.prioritizesVideoDevices = true
        view.tintColor = .white
        view.activeTintColor = .systemCyan
        return view
    }
    public func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
#endif

public enum BuluskyPiP {
    #if os(iOS)
    public static var isSupported: Bool { AVPictureInPictureController.isPictureInPictureSupported() }
    #else
    public static var isSupported: Bool { false }
    #endif
}

// MARK: - 8. tvOS frame-rate / HDR display criteria matching

public enum BuluskyDisplayMatching {
    /// Asks the TV to switch refresh rate / dynamic range to the content
    /// (tvOS 17 AVDisplayManager). No-op elsewhere; cleared on stop so the
    /// UI returns to the system default mode.
    public static func apply(playerItem: AVPlayerItem) {
        #if os(tvOS)
        Task { @MainActor in
            guard let window = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first?.windows.first else { return }
            let tracks = try? await playerItem.asset.loadTracks(withMediaType: .video)
            guard let track = tracks?.first else { return }
            let rate = track.nominalFrameRate
            // Real tvOS 17 signature: the format description itself carries
            // the dynamic range (SDR/HDR10/HLG/Dolby Vision). Without one
            // there is nothing truthful to request, so stay a no-op.
            guard rate > 0, let raw = track.formatDescriptions.first, CFGetTypeID(raw as CFTypeRef) == CMFormatDescriptionGetTypeID() else { return }
            let desc = raw as! CMFormatDescription
            window.avDisplayManager.preferredDisplayCriteria =
                AVDisplayCriteria(refreshRate: rate, formatDescription: desc)
        }
        #endif
    }

    public static func clear() {
        #if os(tvOS)
        Task { @MainActor in
            let window = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first?.windows.first
            window?.avDisplayManager.preferredDisplayCriteria = nil
        }
        #endif
    }
}

// MARK: - 9. Safe area / overscan

public struct BuluskyOverscanSafeModifier: ViewModifier {
    public init() {}
    public func body(content: Content) -> some View {
        #if os(tvOS)
        // TVs may crop edges (overscan); keep floating controls inside the
        // title-safe area instead of flush to the screen edge.
        content.padding(.horizontal, 48).padding(.vertical, 27)
        #else
        content
        #endif
    }
}

public extension View {
    func buluskyOverscanSafe() -> some View { modifier(BuluskyOverscanSafeModifier()) }
}

// MARK: - 10. TLS certificate expiry probe (https sources/mounts)

public struct BuluskyCertificateInfo: Equatable {
    public let host: String
    public let notAfter: Date?
    public var daysRemaining: Int? {
        guard let notAfter else { return nil }
        return Int(notAfter.timeIntervalSinceNow / 86400)
    }
    public var needsWarning: Bool {
        guard let daysRemaining else { return false }
        return daysRemaining < 30
    }
}

private final class BuluskyCertProbeDelegate: NSObject, URLSessionDelegate {
    var captured: BuluskyCertificateInfo?
    func urlSession(_ session: URLSession, didReceive challenge: URLAuthenticationChallenge,
                    completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void) {
        if let trust = challenge.protectionSpace.serverTrust,
           let chain = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
           let leaf = chain.first {
            // SecCertificateCopyValues is macOS-only; parse the DER
            // validity window directly so iOS/tvOS get the same answer.
            let der = SecCertificateCopyData(leaf) as Data
            let notAfter = BuluskyCertificateProbe.notAfter(fromDER: der)
            captured = BuluskyCertificateInfo(host: challenge.protectionSpace.host, notAfter: notAfter)
        }
        // Default handling: system trust evaluation decides; we only read.
        completionHandler(.performDefaultHandling, nil)
    }
}

public enum BuluskyCertificateProbe {
    /// HEAD probe that reports leaf-certificate expiry. Never bypasses trust
    /// evaluation; an untrusted/expired cert fails the probe as TLS error.

    /// Minimal X.509 DER walk: Certificate -> tbsCertificate -> validity
    /// SEQUENCE { notBefore, notAfter }. Returns nil on any malformed input
    /// rather than guessing. UTCTime (tag 0x17, YYMMDDHHMMSSZ, 1950-2049)
    /// and GeneralizedTime (tag 0x18, YYYYMMDDHHMMSSZ) both supported.
    static func notAfter(fromDER der: Data) -> Date? {
        let bytes = [UInt8](der)
        // Reads one TLV at `offset`; returns (tag, valueRange, nextOffset).
        func tlv(_ offset: Int) -> (UInt8, Range<Int>, Int)? {
            guard offset + 2 <= bytes.count else { return nil }
            let tag = bytes[offset]
            var pos = offset + 1
            var length = Int(bytes[pos]); pos += 1
            if length & 0x80 != 0 {
                let count = length & 0x7F
                guard count >= 1, count <= 4, pos + count <= bytes.count else { return nil }
                length = 0
                for i in 0..<count { length = (length << 8) | Int(bytes[pos + i]) }
                pos += count
            }
            guard pos + length <= bytes.count else { return nil }
            return (tag, pos..<(pos + length), pos + length)
        }
        // Certificate SEQUENCE, then tbsCertificate SEQUENCE inside it.
        guard let cert = tlv(0), cert.0 == 0x30,
              let tbs = tlv(cert.1.lowerBound), tbs.0 == 0x30 else { return nil }
        var pos = tbs.1.lowerBound
        // Optional [0] EXPLICIT version, then serial, signature, issuer.
        guard let first = tlv(pos) else { return nil }
        pos = first.2
        if first.0 == 0xA0 {
            guard let serial = tlv(pos) else { return nil }
            pos = serial.2
        }
        for _ in 0..<2 { // signature algorithm, issuer name
            guard let field = tlv(pos) else { return nil }
            pos = field.2
        }
        guard let validity = tlv(pos), validity.0 == 0x30,
              let notBefore = tlv(validity.1.lowerBound),
              let notAfterField = tlv(notBefore.2) else { return nil }
        let digits = bytes[notAfterField.1].map { Int($0) - 48 }
        guard digits.last == 42, digits.dropLast().allSatisfy({ (0...9).contains($0) }) else { return nil }
        func num(_ range: Range<Int>) -> Int {
            digits[range].reduce(0) { $0 * 10 + $1 }
        }
        var components = DateComponents()
        components.timeZone = TimeZone(secondsFromGMT: 0)
        switch notAfterField.0 {
        case 0x17 where digits.count >= 12: // UTCTime YY... 00-49=20xx, 50-99=19xx
            let yy = num(0..<2)
            components.year = yy < 50 ? 2000 + yy : 1900 + yy
            components.month = num(2..<4); components.day = num(4..<6)
            components.hour = num(6..<8); components.minute = num(8..<10)
            components.second = num(10..<12)
        case 0x18 where digits.count >= 14: // GeneralizedTime YYYY...
            components.year = num(0..<4)
            components.month = num(4..<6); components.day = num(6..<8)
            components.hour = num(8..<10); components.minute = num(10..<12)
            components.second = num(12..<14)
        default:
            return nil
        }
        var calendar = Calendar(identifier: .gregorian)
        calendar.timeZone = TimeZone(secondsFromGMT: 0)!
        return calendar.date(from: components)
    }

    public static func probe(url: URL) async -> BuluskyCertificateInfo? {
        guard url.scheme?.lowercased() == "https" else { return nil }
        let delegate = BuluskyCertProbeDelegate()
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 10
        let session = URLSession(configuration: config, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.httpMethod = "HEAD"
        _ = try? await session.data(for: request)
        return delegate.captured
    }
}

// MARK: - 11. Diagnostics ring + export view (desensitized by construction)

public final class BuluskyDiagnosticsRecorder {
    public static let shared = BuluskyDiagnosticsRecorder()
    private let lock = NSLock()
    private var rows: [BuluskyDiagnosticRow] = []
    private init() {}

    public func record(kind: String, result: String, elapsedMs: Int,
                       errorCode: String = "", itemCount: Int = 0) {
        lock.lock(); defer { lock.unlock() }
        rows.append(BuluskyDiagnosticRow(kind: kind, result: result, elapsedMs: elapsedMs,
                                         errorCode: errorCode, itemCount: itemCount))
        if rows.count > 200 { rows = Array(rows.suffix(200)) }
    }

    public func exportText() -> String {
        lock.lock(); defer { lock.unlock() }
        return BuluskyDiagnosticsExport.text(rows: rows, appVersion: BuluskyVersionInfo.display)
    }
}

public struct BuluskyDiagnosticsExportView: View {
    public init() {}
    public var body: some View {
        let text = BuluskyDiagnosticsRecorder.shared.exportText()
        VStack(alignment: .leading, spacing: 12) {
            Text("脱敏诊断").font(.headline)
            Text("只含类型、结果、耗时、错误码与数量，不含地址、账号、密码或订阅链接。")
                .font(.footnote).foregroundStyle(.secondary)
            ScrollView {
                Text(text).font(.system(.footnote, design: .monospaced))
                    .frame(maxWidth: .infinity, alignment: .leading)
            }
            #if os(tvOS)
            // tvOS has no ShareLink / share sheet; show the text read-only
            // instead of a dead export button.
            Text("tvOS 无系统分享通道，诊断文本仅供本机查看；需要导出请在手机/电脑端打开同一页面。")
                .font(.footnote).foregroundStyle(.secondary)
            #else
            ShareLink(item: text) { Label("导出诊断", systemImage: "square.and.arrow.up") }
            #endif
        }
        .padding()
    }
}

// MARK: - 12. Safe mode banner (launch hook in AppState init)

public struct BuluskySafeModeBanner: View {
    public init() {}
    public var body: some View {
        if BuluskySafeMode.isActive {
            HStack(spacing: 8) {
                Image(systemName: "exclamationmark.shield")
                Text("安全模式：已暂停自动刷新，配置未改动。稳定运行后自动恢复。")
                    .font(.footnote)
                Spacer()
                Button("退出安全模式") { BuluskySafeMode.markStable() }
                    .font(.footnote)
            }
            .padding(10)
            .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 12))
        }
    }
}
