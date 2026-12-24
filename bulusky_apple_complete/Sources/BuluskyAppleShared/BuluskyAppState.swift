import Foundation
import BuluskyCore
import SwiftUI

public enum QualityPreset: String, CaseIterable, Identifiable {
    case auto = "自动"
    case uhd4k = "4K UHD"
    case p1080 = "1080P"
    case p720 = "720P"
    case p480 = "480P"
    case original = "原始画质"

    public var id: String { rawValue }
}

@MainActor
public final class BuluskyAppState: ObservableObject {
    @Published public var channels: [Channel] = []
    @Published public var favoriteKeys: Set<String> = []
    @Published public var recentChannelKeys: [String] = []
    /// 默认展示「全部频道」（仅包含可见且未加锁分类）；保留 selectedCategory 为非可选以兼容现有视图。
    @Published public var showAllChannels: Bool = true
    @Published public var selectedCategory: ChannelCategory = .domestic {
        didSet {
            showAllChannels = false
        }
    }
    @Published public var selectedChannel: Channel?
    @Published public var searchText: String = ""
    @Published public var qualityPreset: QualityPreset = .auto
    @Published public var dolbyVisionMode: DolbyVisionMode = .auto
    @Published public var overseasProtectionEnabled: Bool = true
    @Published public var adultProtectionEnabled: Bool = true
    @Published public var adultCategoryVisible: Bool = false

    public var visibleCategories: [ChannelCategory] {
        ChannelCategory.allCases.filter { category in
            category != .adult || adultCategoryVisible
        }
    }
    @Published public var overseasUnlocked: Bool = false
    @Published public var adultUnlocked: Bool = false
    @Published public var lastImportReport: ImportReport?
    @Published public var diagnosticLogs: [String] = []

    public let playerAdapter = AVPlayerAdapter()
    public let failover = AutoFailoverCoordinator()
    public let aiSubtitles = AiSubtitleController()

    public init() {
        channels = []
        playerAdapter.onSanitizedError = { [weak self] safeMessage in
            Task { @MainActor in
                self?.diagnosticLogs.insert(
                    "[\(Date().formatted(date: .omitted, time: .shortened))] \(safeMessage)",
                    at: 0
                )
            }
        }
    }

    private func passwordStorageKey(for category: ChannelCategory) -> String {
        category == .adult ? "adult_pass_hash" : "overseas_pass_hash"
    }

    private func recoveryStorageKey(for category: ChannelCategory) -> String {
        category == .adult ? "adult_recovery_hash" : "overseas_recovery_hash"
    }

    private func generateRecoveryCode() -> String {
        let chars = Array("ABCDEFGHJKLMNPQRSTUVWXYZ23456789")
        let part1 = (0..<4).map { _ in String(chars.randomElement()!) }.joined()
        let part2 = (0..<4).map { _ in String(chars.randomElement()!) }.joined()
        return "\(part1)-\(part2)"
    }

    public func isCategoryLocked(_ category: ChannelCategory) -> Bool {
        switch category {
        case .overseas: return overseasProtectionEnabled && !overseasUnlocked
        case .adult: return adultProtectionEnabled && !adultUnlocked
        default: return false
        }
    }

    public func hasProtectionPassword(category: ChannelCategory) -> Bool {
        SecurityStore.readSecret(account: passwordStorageKey(for: category)) != nil
    }

    public func verifyUnlock(category: ChannelCategory, inputPassword: String) -> Bool {
        let key = passwordStorageKey(for: category)
        guard let storedHash = SecurityStore.readSecret(account: key) else {
            return false
        }
        let ok = SecurityStore.sha256Hex(inputPassword) == storedHash
        if ok {
            if category == .adult { adultUnlocked = true }
            if category == .overseas { overseasUnlocked = true }
            diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] 已解锁分类：\(category.displayName)", at: 0)
        }
        return ok
    }

    public func setProtectionPassword(category: ChannelCategory, newPassword: String) -> Bool {
        guard newPassword.count >= 4 else { return false }
        let key = passwordStorageKey(for: category)
        return SecurityStore.saveSecret(account: key, secret: SecurityStore.sha256Hex(newPassword))
    }

    /// Supports first-time password setup (returning a one-time recovery code) and verified self-service password changes.
    public func changeProtectionPassword(
        category: ChannelCategory,
        currentPassword: String,
        newPassword: String,
        confirmPassword: String
    ) -> (success: Bool, message: String, newRecoveryCode: String?) {
        let key = passwordStorageKey(for: category)
        let recKey = recoveryStorageKey(for: category)
        let existingHash = SecurityStore.readSecret(account: key)

        if let existingHash {
            guard !currentPassword.isEmpty else {
                return (false, "请输入原密码。", nil)
            }
            guard SecurityStore.sha256Hex(currentPassword) == existingHash else {
                return (false, "原密码不正确。", nil)
            }
        }

        guard newPassword.count >= 4 else {
            return (false, "新密码长度至少为 4 位。", nil)
        }
        guard newPassword == confirmPassword else {
            return (false, "两次输入的新密码不一致。", nil)
        }

        let saved = SecurityStore.saveSecret(account: key, secret: SecurityStore.sha256Hex(newPassword))
        guard saved else {
            return (false, "保存密码到系统钥匙串失败。", nil)
        }

        var issuedCode: String?
        if existingHash == nil {
            let code = generateRecoveryCode()
            if SecurityStore.saveSecret(account: recKey, secret: SecurityStore.sha256Hex(code)) {
                issuedCode = code
            }
        }

        diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] 已更新分类保护密码：\(category.displayName)", at: 0)
        let msg = existingHash == nil
            ? "保护密码已设置，请妥善保存一次性重置恢复码。"
            : "保护密码已更新，请使用新密码解锁。"
        return (true, msg, issuedCode)
    }

    /// Safe forgot-password reset flow verified against hashed one-time recovery code stored in Keychain.
    public func resetProtectionPassword(
        category: ChannelCategory,
        recoveryCode: String,
        newPassword: String,
        confirmPassword: String
    ) -> (success: Bool, message: String, newRecoveryCode: String?) {
        let normalized = recoveryCode.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        let recKey = recoveryStorageKey(for: category)
        guard let storedRecHash = SecurityStore.readSecret(account: recKey) else {
            return (false, "当前分类未找到可用的重置恢复码。", nil)
        }
        guard SecurityStore.sha256Hex(normalized) == storedRecHash else {
            return (false, "重置恢复码不正确。", nil)
        }
        guard newPassword.count >= 4 else {
            return (false, "新密码长度至少为 4 位。", nil)
        }
        guard newPassword == confirmPassword else {
            return (false, "两次输入的新密码不一致。", nil)
        }

        let key = passwordStorageKey(for: category)
        guard SecurityStore.saveSecret(account: key, secret: SecurityStore.sha256Hex(newPassword)) else {
            return (false, "保存新密码失败。", nil)
        }

        // Rotate recovery code after every successful reset.
        let rotated = generateRecoveryCode()
        let recSaved = SecurityStore.saveSecret(account: recKey, secret: SecurityStore.sha256Hex(rotated))
        diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] 已通过恢复码重置分类密码：\(category.displayName)", at: 0)
        return (true, "密码已重置，恢复码已轮换，请保存新恢复码。", recSaved ? rotated : nil)
    }

    /// Independently disable or re-enable overseas channel protection. Disabling requires current password when set.
    public func setOverseasProtection(enabled: Bool, verificationPassword: String = "") -> (success: Bool, message: String) {
        if enabled {
            overseasProtectionEnabled = true
            overseasUnlocked = false
            diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] 已开启海外频道密码保护", at: 0)
            return (true, "已开启海外频道密码保护。")
        }

        if hasProtectionPassword(category: .overseas) {
            guard verifyUnlock(category: .overseas, inputPassword: verificationPassword) else {
                return (false, "请先输入正确的海外频道密码以关闭保护。")
            }
        }
        overseasProtectionEnabled = false
        overseasUnlocked = true
        diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] 已关闭海外频道密码保护", at: 0)
        return (true, "已独立关闭海外频道密码保护（不影响成人频道保护）。")
    }

    public var filteredChannels: [Channel] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        if showAllChannels {
            return channels.filter { ch in
                let visible = ch.category != .adult || adultCategoryVisible
                guard visible, !isCategoryLocked(ch.category) else { return false }
                return query.isEmpty || ch.name.localizedCaseInsensitiveContains(query)
            }
        }
        guard !isCategoryLocked(selectedCategory) else { return [] }
        return channels.filter { ch in
            let matchesCategory = ch.category == selectedCategory
            let matchesQuery = query.isEmpty || ch.name.localizedCaseInsensitiveContains(query)
            return matchesCategory && matchesQuery
        }
    }

    public func selectAllChannels() {
        showAllChannels = true
    }

    public func selectCategory(_ category: ChannelCategory) {
        selectedCategory = category
    }

    public func toggleFavorite(_ channel: Channel) {
        if favoriteKeys.contains(channel.channelKey) {
            favoriteKeys.remove(channel.channelKey)
        } else {
            favoriteKeys.insert(channel.channelKey)
        }
    }

    public func playChannel(_ channel: Channel) {
        selectedChannel = channel
        recentChannelKeys.removeAll { $0 == channel.channelKey }
        recentChannelKeys.insert(channel.channelKey, at: 0)
        playerAdapter.dolbyVisionMode = dolbyVisionMode
        playerAdapter.play(channel: channel)
    }

    public func stepChannel(offset: Int) {
        let list = filteredChannels
        guard !list.isEmpty else { return }
        guard let current = selectedChannel,
              let idx = list.firstIndex(where: { $0.id == current.id }) else {
            playChannel(list[0])
            return
        }
        let nextIdx = (idx + offset + list.count) % list.count
        playChannel(list[nextIdx])
    }

    public func importM3uText(_ content: String, subscriptionId: String = UUID().uuidString) {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.contains("\n"),
           (trimmed.lowercased().hasPrefix("http://") || trimmed.lowercased().hasPrefix("https://")),
           let url = URL(string: trimmed) {
            diagnosticLogs.insert("正在联网拉取订阅：\(trimmed)", at: 0)
            Task { @MainActor in
                do {
                    var req = URLRequest(url: url, timeoutInterval: 20)
                    req.setValue("Mozilla/5.0 (iPhone; CPU iPhone OS 17_0 like Mac OS X) AppleWebKit/605.1.15", forHTTPHeaderField: "User-Agent")
                    let (data, response) = try await URLSession.shared.data(for: req)
                    if let http = response as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
                        self.diagnosticLogs.insert("订阅拉取失败：HTTP \(http.statusCode)", at: 0)
                        return
                    }
                    let body = String(data: data, encoding: .utf8)
                        ?? String(data: data, encoding: .isoLatin1)
                        ?? ""
                    guard !body.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
                        self.diagnosticLogs.insert("订阅内容为空：\(trimmed)", at: 0)
                        return
                    }
                    self.applyImportedM3uContent(body, subscriptionId: subscriptionId)
                } catch {
                    self.diagnosticLogs.insert("订阅拉取异常：\(error.localizedDescription)", at: 0)
                }
            }
            return
        }
        applyImportedM3uContent(content, subscriptionId: subscriptionId)
    }

    private func applyImportedM3uContent(_ content: String, subscriptionId: String) {
        let (parsed, report) = M3uParser.parse(content: content, subscriptionId: subscriptionId)
        channels.removeAll { $0.subscriptionId == subscriptionId }
        channels.append(contentsOf: parsed)
        lastImportReport = report
        if !showAllChannels && !parsed.isEmpty && !parsed.contains(where: { $0.category == selectedCategory }) {
            if let firstAvailable = parsed.first(where: { ($0.category != .adult || adultCategoryVisible) && !isCategoryLocked($0.category) }) {
                selectedCategory = firstAvailable.category
            }
        }
        diagnosticLogs.insert(
            "导入完成：识别 \(report.detectedFormat)，成功 \(report.parsedChannels)，跳过异常 \(report.skippedInvalid)",
            at: 0
        )
    }
}
