import BuluskyCore
import SwiftUI

public struct VersionAndUpdateCard: View {
    @EnvironmentObject private var appState: BuluskyAppState
    @State private var versionTapCount = 0
    @State private var lastTapTime = Date.distantPast
    @State private var showAdultUnlockSheet = false
    public let device: DeviceVersionInfo
    public let releaseNotesSummary: String
    @State private var checkMessage: String = "点击下方按钮从 GitHub Releases 检查更新"
    @State private var isChecking = false

    public init(
        device: DeviceVersionInfo,
        releaseNotesSummary: String = "Bulusky 为纯播放器，不上架应用商店；更新通过 GitHub Releases 发布未签名包，需自行签名后安装。无遥测、无第三方统计。"
    ) {
        self.device = device
        self.releaseNotesSummary = releaseNotesSummary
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
                    .onTapGesture {
                        let now = Date()
                        if now.timeIntervalSince(lastTapTime) > 3.0 {
                            versionTapCount = 1
                        } else {
                            versionTapCount += 1
                        }
                        lastTapTime = now
                        if versionTapCount >= 7 {
                            versionTapCount = 0
                            showAdultUnlockSheet = true
                        }
                    }
            }

            HStack(spacing: 14) {
                Label("系统 \(device.osVersion)", systemImage: "cpu")
                Label("架构 \(device.architecture)", systemImage: "memorychip")
                Label(device.platform.rawValue, systemImage: "display")
            }
            .font(.caption)
            .foregroundStyle(.secondary)

            Text(releaseNotesSummary)
                .font(.caption)
                .foregroundStyle(.primary)

            HStack {
                Text(checkMessage)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                Spacer()
                Button(isChecking ? "检查中…" : "检查更新") {
                    Task { await checkForUpdate() }
                }
                .disabled(isChecking)
                .font(.caption)
                .buttonStyle(.bordered)
            }
        }
        .padding()
        .background(BuluskyTheme.card)
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .sheet(isPresented: $showAdultUnlockSheet) {
            ProtectionGateView(
                        category: .adult,
                        hasExistingPassword: appState.hasProtectionPassword(category: .adult),
                        onUnlock: { pwd in
                            let ok = appState.verifyUnlock(category: .adult, inputPassword: pwd)
                            if ok {
                                appState.adultCategoryVisible = true
                                showAdultUnlockSheet = false
                            }
                            return ok
                        },
                        onChangePassword: { current, newPwd, confirm in
                            guard newPwd == confirm else {
                                return (false, "两次输入的新密码不一致", nil)
                            }
                            let ok = appState.setProtectionPassword(category: .adult, newPassword: newPwd)
                            if ok {
                                appState.adultCategoryVisible = true
                                showAdultUnlockSheet = false
                                return (true, "密码已更新", nil)
                            }
                            return (false, "密码设置失败", nil)
                        },
                        onResetPassword: { _, newPwd, confirm in
                            guard newPwd == confirm else {
                                return (false, "两次输入的新密码不一致", nil)
                            }
                            let ok = appState.setProtectionPassword(category: .adult, newPassword: newPwd)
                            if ok {
                                appState.adultCategoryVisible = true
                                showAdultUnlockSheet = false
                                return (true, "密码已重置", nil)
                            }
                            return (false, "密码重置失败", nil)
                        },
                        onDisableOverseasProtection: nil
                    )
        }
    }

    // Real update check against GitHub Releases (self-hosted OTA, no App Store).
    // Apple packages are unsigned; user re-signs with their own tool/certificate.
    private func checkForUpdate() async {
        isChecking = true
        defer { isChecking = false }
        guard let url = URL(string: "https://api.github.com/repos/tomashale/BuluskyTV/releases/latest") else {
            checkMessage = "更新地址无效"
            return
        }
        do {
            var req = URLRequest(url: url)
            req.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard (resp as? HTTPURLResponse)?.statusCode == 200,
                  let obj = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let tag = obj["tag_name"] as? String else {
                checkMessage = "检查失败：暂无已发布版本或网络不可用"
                return
            }
            let latest = Self.parseVersion(tag)
            let current = Self.parseVersion(device.appVersionName)
            if latest.lexicographicallyPrecedes(current) == false && latest != current {
                checkMessage = "发现新版本 \(tag)：请到 GitHub Releases 下载未签名包，自行签名后安装"
            } else {
                checkMessage = "已是最新版本（\(device.appVersionName)）"
            }
        } catch {
            checkMessage = "检查失败：\(error.localizedDescription)"
        }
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
