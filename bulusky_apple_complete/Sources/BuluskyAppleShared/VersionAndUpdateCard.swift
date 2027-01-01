import BuluskyCore
import CryptoKit
import SwiftUI
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif

/// Real update check against GitHub Releases (self-hosted, no App Store).
/// Apple packages are unsigned: iPhone/iPad/Apple TV download the package and
/// re-sign it themselves (in-app install is impossible and never faked);
/// macOS downloads and manually replaces the app. When there is no formal
/// release, or no package for this platform, that is shown honestly.
public struct VersionAndUpdateCard: View {
    public let device: DeviceVersionInfo
    public let releaseNotesSummary: String
    public var autoCheck: Bool = false

    @State private var checkMessage = "点击下方按钮从 GitHub Releases 检查更新"
    @State private var isChecking = false
    @State private var isDownloading = false
    @State private var downloadProgress = ""
    @State private var availableAsset: ReleaseAsset?
    @State private var availableTag = ""
    @State private var downloadedFile: URL?
    @State private var didAutoCheck = false

    public init(
        device: DeviceVersionInfo,
        releaseNotesSummary: String = "Bulusky 为纯播放器，不上架应用商店；更新通过 GitHub Releases 发布未签名包。无遥测、无第三方统计。",
        autoCheck: Bool = false
    ) {
        self.device = device
        self.releaseNotesSummary = releaseNotesSummary
        self.autoCheck = autoCheck
    }

    private struct ReleaseAsset: Equatable {
        var name: String
        var downloadUrl: String
        var size: Int64
        var digest: String?
    }

    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            HStack {
                Text("版本信息与在线升级")
                    .font(.headline)
                Spacer()
                Text("v\(device.appVersionName) (\(device.appVersionCode))")
                    .font(.caption.monospacedDigit())
                    .padding(.horizontal, 8)
                    .padding(.vertical, 3)
                    .background(BuluskyTheme.accent.opacity(0.2))
                    .foregroundStyle(BuluskyTheme.accent)
                    .clipShape(Capsule())
            }

            HStack(spacing: 14) {
                Label("系统 \(device.osVersion)", systemImage: "cpu")
                Label("架构 \(device.architecture)", systemImage: "memorychip")
                Label(device.platform.appleDisplayName, systemImage: "display")
            }
            .font(.caption)
            .foregroundStyle(.secondary)

            Text(releaseNotesSummary)
                .font(.caption)

            Text(checkMessage)
                .font(.caption2)
                .foregroundStyle(.secondary)
            if !downloadProgress.isEmpty {
                Text(downloadProgress)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
            }

            HStack(spacing: 12) {
                Button(isChecking ? "检查中…" : "检查更新") {
                    Task { await checkForUpdate() }
                }
                .disabled(isChecking || isDownloading)
                .font(.caption)
                .buttonStyle(.bordered)

                if let asset = availableAsset {
                    Button(isDownloading ? "下载中…" : "下载 \(asset.name)") {
                        Task { await download(asset) }
                    }
                    .disabled(isDownloading)
                    .font(.caption)
                    .buttonStyle(.borderedProminent)
                }
                if let downloadedFile {
                    Button(openButtonTitle) { openDownloaded(downloadedFile) }
                        .font(.caption)
                        .buttonStyle(.bordered)
                }
                Spacer()
            }
        }
        .padding(.vertical, 4)
        .task {
            if autoCheck && !didAutoCheck {
                didAutoCheck = true
                await checkForUpdate()
            }
        }
    }

    private var openButtonTitle: String {
        device.platform == .macos ? "在访达中显示" : "分享安装包"
    }

    // MARK: - Release lookup

    private func checkForUpdate() async {
        isChecking = true
        defer { isChecking = false }
        availableAsset = nil
        downloadedFile = nil
        downloadProgress = ""
        guard let url = URL(
            string: "https://api.github.com/repos/tomashale/BuluskyTV/releases?per_page=20"
        ) else {
            checkMessage = "更新地址无效"
            return
        }
        do {
            var req = URLRequest(url: url, timeoutInterval: 20)
            req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse else {
                checkMessage = "检查失败：网络不可用"
                return
            }
            if http.statusCode == 404 {
                checkMessage = "暂无正式发布版本"
                return
            }
            guard http.statusCode == 200,
                  let releases = try JSONSerialization.jsonObject(with: data) as? [[String: Any]] else {
                checkMessage = "检查失败：暂无已发布版本或网络不可用"
                return
            }
            // Formal releases only: drafts and prereleases never count.
            let formal = releases.filter {
                ($0["draft"] as? Bool) != true && ($0["prerelease"] as? Bool) != true
            }
            guard let latest = formal.first,
                  let tag = latest["tag_name"] as? String else {
                checkMessage = "暂无正式发布版本"
                return
            }
            availableTag = tag
            let latestVersion = Self.parseVersion(tag)
            let currentVersion = Self.parseVersion(device.appVersionName)
            guard currentVersion.lexicographicallyPrecedes(latestVersion) else {
                checkMessage = "已是最新版本（\(device.appVersionName)）"
                return
            }
            let assets = (latest["assets"] as? [[String: Any]] ?? []).compactMap { row -> ReleaseAsset? in
                guard let name = row["name"] as? String,
                      let download = row["browser_download_url"] as? String else { return nil }
                return ReleaseAsset(
                    name: name,
                    downloadUrl: download,
                    size: (row["size"] as? NSNumber)?.int64Value ?? 0,
                    digest: row["digest"] as? String
                )
            }
            guard let asset = assets.first(where: { Self.matchesPlatform($0.name, platform: device.platform) }) else {
                checkMessage = "发现新版本 \(tag)，但该版本没有\(device.platform.appleDisplayName)安装包"
                return
            }
            availableAsset = asset
            checkMessage = "发现新版本 \(tag)：\(installHint)"
        } catch {
            checkMessage = "检查失败：\(BuluskyChineseError.message(for: error))"
            BuluskyCrashLog.record(category: "update-check", error: error)
        }
    }

    private var installHint: String {
        switch device.platform {
        case .macos:
            return "下载后手动替换应用（未签名包，首次打开需在系统设置中允许）"
        case .ios, .ipados, .tvos:
            return "下载未签名包后自行签名安装（应用内不能直接安装）"
        default:
            return "下载后手动安装"
        }
    }

    /// Match this platform's package by asset name; other platforms' and
    /// checksum/signature sidecar files never match.
    private static func matchesPlatform(_ name: String, platform: BuluskyPlatform) -> Bool {
        let lower = name.lowercased()
        if lower.hasSuffix(".sha256") || lower.hasSuffix(".sig")
            || lower.hasSuffix(".txt") || lower.hasSuffix(".json") {
            return false
        }
        switch platform {
        case .ios:
            return (lower.contains("iphone") || lower.contains("ios"))
                && !lower.contains("ipad") && !lower.contains("tvos")
                && (lower.hasSuffix(".ipa") || lower.hasSuffix(".zip"))
        case .ipados:
            return lower.contains("ipad")
                && (lower.hasSuffix(".ipa") || lower.hasSuffix(".zip"))
        case .tvos:
            return (lower.contains("tvos") || lower.contains("appletv") || lower.contains("apple-tv"))
                && (lower.hasSuffix(".ipa") || lower.hasSuffix(".zip"))
        case .macos:
            return (lower.contains("macos") || lower.contains("mac"))
                && (lower.hasSuffix(".dmg") || lower.hasSuffix(".zip") || lower.hasSuffix(".app.tar.gz"))
        default:
            return false
        }
    }

    // MARK: - Download + verification

    private func download(_ asset: ReleaseAsset) async {
        isDownloading = true
        defer { isDownloading = false }
        downloadProgress = "正在下载 \(asset.name)…"
        guard let url = URL(string: asset.downloadUrl) else {
            downloadProgress = "下载地址无效"
            return
        }
        do {
            let (tempUrl, resp) = try await URLSession.shared.download(from: url)
            guard let http = resp as? HTTPURLResponse,
                  (200...299).contains(http.statusCode) else {
                downloadProgress = "下载失败：服务器响应异常"
                return
            }
            let data = try Data(contentsOf: tempUrl)
            // Size check against the release metadata, then SHA-256 when
            // GitHub provides a digest for the asset.
            if asset.size > 0, Int64(data.count) != asset.size {
                downloadProgress = "下载校验失败：文件大小与发布记录不一致，已丢弃"
                return
            }
            if let digest = asset.digest, digest.hasPrefix("sha256:") {
                let expected = String(digest.dropFirst("sha256:".count)).lowercased()
                let actual = SHA256.hash(data: data)
                    .map { String(format: "%02x", $0) }.joined()
                guard actual == expected else {
                    downloadProgress = "下载校验失败：SHA-256 不一致，已丢弃"
                    return
                }
                downloadProgress = "下载完成，SHA-256 校验通过"
            } else {
                downloadProgress = "下载完成（该发布未提供校验摘要，仅校验了文件大小）"
            }
            let directory = FileManager.default.urls(
                for: .documentDirectory, in: .userDomainMask
            ).first ?? FileManager.default.temporaryDirectory
            let destination = directory.appendingPathComponent(asset.name)
            try? FileManager.default.removeItem(at: destination)
            try data.write(to: destination, options: [.atomic])
            downloadedFile = destination
            checkMessage = "新版本 \(availableTag) 已下载：\(installHint)"
        } catch {
            downloadProgress = "下载失败：\(BuluskyChineseError.message(for: error))"
            BuluskyCrashLog.record(category: "update-download", error: error)
        }
    }

    private func openDownloaded(_ file: URL) {
        #if os(macOS)
        NSWorkspace.shared.activateFileViewerSelecting([file])
        #elseif os(iOS)
        guard let scene = UIApplication.shared.connectedScenes
                .compactMap({ $0 as? UIWindowScene }).first,
              let root = scene.windows.first(where: \.isKeyWindow)?.rootViewController else {
            return
        }
        let sheet = UIActivityViewController(activityItems: [file], applicationActivities: nil)
        if let popover = sheet.popoverPresentationController {
            popover.sourceView = root.view
            popover.sourceRect = CGRect(
                x: root.view.bounds.midX, y: root.view.bounds.midY, width: 1, height: 1
            )
        }
        root.present(sheet, animated: true)
        #elseif os(tvOS)
        checkMessage = "已下载：\(file.lastPathComponent)，tvOS 请通过电脑侧载安装"
        #endif
    }

    // Comparable incl. -fixNN segment: 2.12.39-fix84 < 2.12.39-fix85.
    private static func parseVersion(_ v: String) -> [Int] {
        var s = v.trimmingCharacters(in: .whitespaces)
        if s.hasPrefix("v") || s.hasPrefix("V") { s.removeFirst() }
        var fix = 0
        if let dash = s.firstIndex(of: "-") {
            let suffix = String(s[dash...])
            if let r = suffix.range(of: #"fix(\d+)"#, options: .regularExpression) {
                fix = Int(suffix[r].dropFirst(3)) ?? 0
            }
            s = String(s[..<dash])
        }
        var parts = s.split(separator: ".").map { Int($0) ?? 0 }
        while parts.count < 3 { parts.append(0) }
        parts.append(fix)
        return parts
    }
}
