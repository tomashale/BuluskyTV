import Foundation
import BuluskyCore
import SwiftUI

/// Confirmed quality steps. These cap the rendition the player may pick;
/// they never upscale a lower-quality line.
public enum QualityPreset: String, CaseIterable, Identifiable {
    case auto = "自动"
    case p720 = "720P"
    case p1080 = "1080P"
    case p2k = "2K"
    case uhd4kHdr = "4K HDR"

    public var id: String { rawValue }

    public var maxResolution: CGSize? {
        switch self {
        case .auto: return nil
        case .p720: return CGSize(width: 1280, height: 720)
        case .p1080: return CGSize(width: 1920, height: 1080)
        case .p2k: return CGSize(width: 2560, height: 1440)
        case .uhd4kHdr: return CGSize(width: 3840, height: 2160)
        }
    }
}

public enum BuluskyDecodeMode: String, CaseIterable, Identifiable {
    case smart = "smart"
    case hardware = "hardware"
    case software = "software"
    public var id: String { rawValue }
    public var displayName: String {
        switch self {
        case .smart: return "智能"
        case .hardware: return "硬解"
        case .software: return "软解"
        }
    }
}

public enum BuluskyBufferMode: String, CaseIterable, Identifiable {
    case lowLatency = "low"
    case balanced = "balanced"
    case smooth = "smooth"
    public var id: String { rawValue }
    public var displayName: String {
        switch self {
        case .lowLatency: return "低延迟"
        case .balanced: return "均衡"
        case .smooth: return "流畅"
        }
    }
    public var forwardBufferSeconds: Double {
        switch self {
        case .lowLatency: return 2
        case .balanced: return 8
        case .smooth: return 20
        }
    }
    public var vlcNetworkCachingMs: Int {
        switch self {
        case .lowLatency: return 1000
        case .balanced: return 3000
        case .smooth: return 8000
        }
    }
}

/// Shared state for all four Apple platforms.
/// Final-spec behaviour: fixed categories, merged same-name lines, multi-source
/// subscriptions (M3U/TXT/JSON/Xtream) with 6h auto-refresh that keeps the old
/// list on failure, dead-route removal, hidden privacy section, atomic config
/// persistence, smart decode memory, My = history + liked.
@MainActor
public final class BuluskyAppState: ObservableObject {
    @Published public var channels: [Channel] = []
    @Published public var favoriteKeys: Set<String> = []
    @Published public var recentChannelKeys: [String] = []
    @Published public var selectedFixedCategory: FixedLiveCategory = .all
    @Published public var selectedChannel: Channel?
    @Published public var searchText: String = ""
    @Published public var qualityPreset: QualityPreset = .auto {
        didSet { if !isLoading { persist() } }
    }
    @Published public var dolbyVisionMode: DolbyVisionMode = .auto
    @Published public var subscriptions: [SubscriptionRefreshState] = []
    @Published public var protectedChannelKeys: Set<String> = []
    @Published public var privacyUnlocked: Bool = false
    @Published public var deadRoutes: [String: DeadRouteEntry] = [:]
    @Published public var softDecodeChannelKeys: Set<String> = []
    @Published public var glassMode: BuluskyGlassMode = .liquidGlass {
        didSet { if !isLoading { persist() } }
    }
    @Published public var themeMode: BuluskyThemeMode = .followSystem {
        didSet { if !isLoading { persist() } }
    }
    @Published public var webDavConfigs: [WebDavConfig] = []
    /// Unified 8-kind mounts (v20). Passwords/tokens live in the Keychain.
    @Published public var mounts: [BuluskyMountConfig] = []
    @Published public var favoriteLibraryIds: Set<String> = []
    @Published public var decodeMode: BuluskyDecodeMode = .smart {
        didSet { if !isLoading { persist() } }
    }
    @Published public var bufferMode: BuluskyBufferMode = .balanced {
        didSet { if !isLoading { persist() } }
    }
    @Published public var autoPlayNext: Bool = true {
        didSet { if !isLoading { persist() } }
    }
    @Published public var defaultVolume: Double = 1.0 {
        didSet { if !isLoading { persist() } }
    }
    @Published public var subtitleEnabled: Bool = true {
        didSet { if !isLoading { persist() } }
    }
    @Published public var audioLanguage: String = "" {
        didSet { if !isLoading { persist() } }
    }
    @Published public var glassIntensity: Double = 0.5 {
        didSet { if !isLoading { persist() } }
    }
    @Published public var subscriptionRefreshHours: Int = 6 {
        didSet { if !isLoading { persist() } }
    }
    @Published public var posterCacheLimitMB: Int = 512 {
        didSet { if !isLoading { persist() } }
    }
    @Published public var autoCheckUpdate: Bool = true {
        didSet { if !isLoading { persist() } }
    }
    @Published public var lastImportReport: ImportReport?
    @Published public var diagnosticLogs: [String] = []
    @Published public var statusMessage: String = ""

    // Legacy compatibility (older views / ProtectionGateView).
    @Published public var showAllChannels: Bool = true
    @Published public var selectedCategory: ChannelCategory = .domestic
    @Published public var overseasProtectionEnabled: Bool = true
    @Published public var adultProtectionEnabled: Bool = true
    @Published public var adultCategoryVisible: Bool = false
    @Published public var overseasUnlocked: Bool = false
    @Published public var adultUnlocked: Bool = false

    public let libraryStore = BuluskyLibraryStore()
    /// Episode queue for auto-play-next (library detail playback).
    public var libraryQueue: [AppleLibraryEpisode] = []
    public var libraryQueueItem: AppleLibraryItem?
    public var libraryQueueIndex: Int = 0

    public let playerAdapter = AVPlayerAdapter()
    public let failover = AutoFailoverCoordinator()
    public let aiSubtitles = AiSubtitleController()

    private var isLoading = false
    private var loadedSchemaVersion = 0
    private var refreshTask: Task<Void, Never>?

    public init() {
        BuluskyCrashLog.install()
        BuluskySafeMode.recordLaunch()
        isLoading = true
        if let saved = BuluskyConfigStore.load(BuluskyPersistedState.self) {
            loadedSchemaVersion = saved.schemaVersion
            channels = saved.channels
            favoriteKeys = Set(saved.favoriteKeys)
            recentChannelKeys = saved.recentChannelKeys
            subscriptions = saved.subscriptions
            protectedChannelKeys = Set(saved.protectedChannelKeys)
            deadRoutes = saved.deadRoutes
            softDecodeChannelKeys = Set(saved.softDecodeChannelKeys)
            glassMode = saved.glassMode
            themeMode = saved.themeMode
            webDavConfigs = saved.webDavConfigs
            mounts = saved.mounts
            favoriteLibraryIds = Set(saved.favoriteLibraryIds)
            qualityPreset = QualityPreset(rawValue: saved.qualityPresetRaw) ?? .auto
            decodeMode = BuluskyDecodeMode(rawValue: saved.decodeModeRaw) ?? .smart
            bufferMode = BuluskyBufferMode(rawValue: saved.bufferModeRaw) ?? .balanced
            autoPlayNext = saved.autoPlayNext
            defaultVolume = saved.defaultVolume
            subtitleEnabled = saved.subtitleEnabled
            audioLanguage = saved.audioLanguage
            glassIntensity = saved.glassIntensity
            subscriptionRefreshHours = max(1, saved.subscriptionRefreshHours)
            posterCacheLimitMB = max(16, saved.posterCacheLimitMB)
            autoCheckUpdate = saved.autoCheckUpdate
        }
        // Migrate pre-v20 WebDAV configs into unified mounts without losing
        // anything: the old records stay in place, passwords move to the
        // mount Keychain slots, and already-migrated mounts are not duplicated.
        var migratedMounts = false
        if mounts.isEmpty, !webDavConfigs.isEmpty {
            migratedMounts = true
            for config in webDavConfigs {
                var mount = BuluskyMountConfig(
                    id: config.id,
                    name: config.name,
                    kind: .webdav,
                    address: config.buildUrl()?.absoluteString ?? "",
                    username: config.username
                )
                mount.address = BuluskyMountKind.webdav.normalizedAddress(mount.address)
                mounts.append(mount)
                let password = webDavPassword(for: config)
                if !password.isEmpty {
                    _ = SecurityStore.saveSecret(
                        account: "mount_\(mount.id.uuidString)_password", secret: password
                    )
                }
            }
        }
        isLoading = false
        // Only write back when a migration actually changed something; a
        // failed load must never overwrite the existing config file.
        if migratedMounts { persist() }
        playerAdapter.onSanitizedError = { [weak self] safeMessage in
            Task { @MainActor in
                self?.log(BuluskyChineseError.message(forRaw: safeMessage))
            }
        }
        BuluskyPerformanceGuard.install(posterCacheLimitMB: posterCacheLimitMB)
        if BuluskySafeMode.isActive {
            // Degraded launch: no auto-refresh storm, prefs untouched.
            log("安全模式已启用：暂停自动刷新，配置未改动。")
        } else {
            startAutoRefreshLoop()
        }
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 60 * 1_000_000_000)
            BuluskySafeMode.markStable()
        }
    }

    public func log(_ message: String) {
        diagnosticLogs.insert("[\(Date().formatted(date: .omitted, time: .shortened))] \(message)", at: 0)
        if diagnosticLogs.count > 80 { diagnosticLogs = Array(diagnosticLogs.prefix(80)) }
    }

    // MARK: Persistence (atomic write + backup, see BuluskyConfigStore)

    public func persist() {
        // Config written by a newer build: never rewrite it from this build,
        // unknown fields would be dropped. Read-only until upgraded.
        guard !BuluskyConfigSchema.isFromNewerBuild(loadedSchemaVersion) else { return }
        var saved = BuluskyPersistedState()
        saved.channels = channels
        saved.favoriteKeys = Array(favoriteKeys)
        saved.recentChannelKeys = recentChannelKeys
        saved.subscriptions = subscriptions
        saved.protectedChannelKeys = Array(protectedChannelKeys)
        saved.deadRoutes = deadRoutes
        saved.softDecodeChannelKeys = Array(softDecodeChannelKeys)
        saved.glassMode = glassMode
        saved.themeMode = themeMode
        // WebDAV passwords live in Keychain, never in the JSON config.
        saved.webDavConfigs = webDavConfigs.map { config in
            var copy = config
            copy.password = ""
            return copy
        }
        // Mounts carry no password/token fields at all (Keychain only).
        saved.mounts = mounts
        saved.favoriteLibraryIds = Array(favoriteLibraryIds)
        saved.qualityPresetRaw = qualityPreset.rawValue
        saved.decodeModeRaw = decodeMode.rawValue
        saved.bufferModeRaw = bufferMode.rawValue
        saved.autoPlayNext = autoPlayNext
        saved.defaultVolume = defaultVolume
        saved.subtitleEnabled = subtitleEnabled
        saved.audioLanguage = audioLanguage
        saved.glassIntensity = glassIntensity
        saved.subscriptionRefreshHours = subscriptionRefreshHours
        saved.posterCacheLimitMB = posterCacheLimitMB
        saved.autoCheckUpdate = autoCheckUpdate
        BuluskyConfigStore.save(saved)
    }

    // MARK: Privacy (hidden section; protected never leaks while locked)

    public func isProtected(_ channel: Channel) -> Bool {
        channel.category == .adult || protectedChannelKeys.contains(channel.channelKey)
    }

    public var isPrivacyVisible: Bool { privacyUnlocked }

    public func lockPrivacy() {
        privacyUnlocked = false
        adultUnlocked = false
        overseasUnlocked = false
        adultCategoryVisible = false
    }

    /// Password is optional: with no password set, the hidden trigger alone unlocks.
    public func unlockPrivacy(password: String) -> Bool {
        guard let stored = SecurityStore.readSecret(account: "privacy_pass_hash") else {
            privacyUnlocked = true
            adultUnlocked = true
            adultCategoryVisible = true
            return true
        }
        let ok = SecurityStore.sha256Hex(password) == stored
        if ok {
            privacyUnlocked = true
            adultUnlocked = true
            adultCategoryVisible = true
        }
        return ok
    }

    public var hasPrivacyPassword: Bool {
        SecurityStore.readSecret(account: "privacy_pass_hash") != nil
    }

    public func setPrivacyPassword(_ newPassword: String) -> Bool {
        if newPassword.isEmpty {
            SecurityStore.deleteSecret(account: "privacy_pass_hash")
            return true
        }
        guard newPassword.count >= 4 else { return false }
        return SecurityStore.saveSecret(account: "privacy_pass_hash", secret: SecurityStore.sha256Hex(newPassword))
    }

    public func toggleProtected(_ channel: Channel) {
        if protectedChannelKeys.contains(channel.channelKey) {
            protectedChannelKeys.remove(channel.channelKey)
        } else {
            protectedChannelKeys.insert(channel.channelKey)
        }
        persist()
    }

    // Legacy category-lock API kept for ProtectionGateView compatibility.
    public var visibleCategories: [ChannelCategory] {
        ChannelCategory.allCases.filter { $0 != .adult || adultCategoryVisible }
    }

    public func isCategoryLocked(_ category: ChannelCategory) -> Bool {
        switch category {
        case .overseas: return overseasProtectionEnabled && !overseasUnlocked
        case .adult: return !privacyUnlocked
        default: return false
        }
    }

    public func hasProtectionPassword(category: ChannelCategory) -> Bool { hasPrivacyPassword }

    public func verifyUnlock(category: ChannelCategory, inputPassword: String) -> Bool {
        let ok = unlockPrivacy(password: inputPassword)
        if ok { overseasUnlocked = true }
        return ok
    }

    public func setProtectionPassword(category: ChannelCategory, newPassword: String) -> Bool {
        setPrivacyPassword(newPassword)
    }

    public func changeProtectionPassword(
        category: ChannelCategory,
        currentPassword: String,
        newPassword: String,
        confirmPassword: String
    ) -> (success: Bool, message: String, newRecoveryCode: String?) {
        if hasPrivacyPassword && !unlockPrivacy(password: currentPassword) {
            return (false, "原密码不正确。", nil)
        }
        guard newPassword.count >= 4 else { return (false, "新密码至少需要 4 位。", nil) }
        guard newPassword == confirmPassword else { return (false, "两次输入的新密码不一致。", nil) }
        return setPrivacyPassword(newPassword)
            ? (true, "密码已更新。", nil)
            : (false, "保存密码失败。", nil)
    }

    public func resetProtectionPassword(
        category: ChannelCategory,
        recoveryCode: String,
        newPassword: String,
        confirmPassword: String
    ) -> (success: Bool, message: String, newRecoveryCode: String?) {
        (false, "请在隐藏的安全与隐私栏目中重新设置密码。", nil)
    }

    public func setOverseasProtection(enabled: Bool, verificationPassword: String = "") -> (success: Bool, message: String) {
        overseasProtectionEnabled = enabled
        if !enabled { overseasUnlocked = true }
        return (true, enabled ? "已开启保护。" : "已关闭保护。")
    }

    // MARK: Filtering / grouping

    private func isVisible(_ channel: Channel) -> Bool {
        if isProtected(channel) && !privacyUnlocked { return false }
        if DeadRoutePolicy.isBlocked(deadRoutes[channel.streamUrl]) { return false }
        return true
    }

    public var filteredChannels: [Channel] {
        let query = searchText.trimmingCharacters(in: .whitespaces)
        return channels.filter { ch in
            guard isVisible(ch) else { return false }
            if selectedFixedCategory != .all && FixedCategoryClassifier.classify(ch) != selectedFixedCategory {
                return false
            }
            return query.isEmpty || BuluskyPinyinSearch.matches(query: query, text: ch.name)
        }
    }

    /// One row per same-name channel, with switchable lines.
    public var filteredGroups: [ChannelGroup] {
        ChannelMerger.merge(filteredChannels)
    }

    public func group(for channel: Channel) -> ChannelGroup? {
        let key = ChannelMerger.normalizedKey(channel.name)
        let lines = channels.filter {
            ChannelMerger.normalizedKey($0.name) == key && isVisible($0)
        }
        guard !lines.isEmpty else { return nil }
        return ChannelGroup(key: key, name: channel.name, logoUrl: channel.logoUrl, lines: lines)
    }

    public func selectFixedCategory(_ category: FixedLiveCategory) {
        selectedFixedCategory = category
        showAllChannels = category == .all
    }

    public func selectAllChannels() { selectFixedCategory(.all) }

    public func selectCategory(_ category: ChannelCategory) {
        selectedCategory = category
        switch category {
        case .sports: selectFixedCategory(.sports)
        case .news: selectFixedCategory(.news)
        case .movies, .tvSeries: selectFixedCategory(.movies)
        case .kids: selectFixedCategory(.kids)
        case .domestic, .overseas, .hkMoTw: selectFixedCategory(.country)
        default: selectFixedCategory(.all)
        }
    }

    // MARK: My = history + liked (protected excluded while locked)

    public var likedGroups: [ChannelGroup] {
        ChannelMerger.merge(channels.filter { favoriteKeys.contains($0.channelKey) && isVisible($0) })
    }

    public var historyGroups: [ChannelGroup] {
        let byKey = Dictionary(channels.filter { isVisible($0) }.map { ($0.channelKey, $0) },
                               uniquingKeysWith: { first, _ in first })
        let ordered = recentChannelKeys.compactMap { byKey[$0] }
        return ChannelMerger.merge(ordered)
    }

    public func toggleFavorite(_ channel: Channel) {
        if favoriteKeys.contains(channel.channelKey) {
            favoriteKeys.remove(channel.channelKey)
        } else {
            favoriteKeys.insert(channel.channelKey)
        }
        persist()
    }

    // MARK: Playback / smart decode / dead routes

    public func playChannel(_ channel: Channel) {
        if BuluskyTvBusGate.isTvBusUrl(channel.streamUrl) {
            statusMessage = BuluskyTvBusGate.disabledNotice
            return
        }
        if isProtected(channel) && !privacyUnlocked {
            statusMessage = "该频道受保护，请先解锁。"
            return
        }
        // Switching from a protected channel to a normal one auto-locks.
        if let current = selectedChannel, isProtected(current), !isProtected(channel) {
            lockPrivacy()
        }
        selectedChannel = channel
        recentChannelKeys.removeAll { $0 == channel.channelKey }
        recentChannelKeys.insert(channel.channelKey, at: 0)
        if recentChannelKeys.count > 60 { recentChannelKeys = Array(recentChannelKeys.prefix(60)) }
        playerAdapter.dolbyVisionMode = dolbyVisionMode
        persist()
    }

    /// Play an external media item (WebDAV file) through the same surface.
    public func playExternal(name: String, url: String, headers: [String: String] = [:]) {
        let channel = SubscriptionParser.makeChannel(
            name: name, url: url, group: "挂载", logo: nil,
            headers: headers, subscriptionId: "mount", index: 0
        )
        if let current = selectedChannel, isProtected(current) { lockPrivacy() }
        selectedChannel = channel
        recentChannelKeys.removeAll { $0 == channel.channelKey }
        recentChannelKeys.insert(channel.channelKey, at: 0)
        persist()
    }

    public func stepChannel(offset: Int) {
        let groups = filteredGroups
        guard !groups.isEmpty else { return }
        guard let current = selectedChannel,
              let idx = groups.firstIndex(where: { $0.key == ChannelMerger.normalizedKey(current.name) }) else {
            if let first = groups.first?.lines.first { playChannel(first) }
            return
        }
        let next = groups[(idx + offset + groups.count) % groups.count]
        if let line = next.lines.first { playChannel(line) }
    }

    public func prefersSoftDecode(_ channel: Channel) -> Bool {
        softDecodeChannelKeys.contains(channel.channelKey)
    }

    public func rememberSoftDecode(_ channel: Channel) {
        softDecodeChannelKeys.insert(channel.channelKey)
        persist()
    }

    public func recordPlaybackSuccess(_ channel: Channel) {
        BuluskyLineHealth.shared.record(channelKey: channel.channelKey, url: channel.streamUrl, success: true)
        if deadRoutes[channel.streamUrl] != nil {
            deadRoutes[channel.streamUrl] = nil
            persist()
        }
    }

    public func recordPlaybackFailure(_ channel: Channel) {
        BuluskyLineHealth.shared.record(channelKey: channel.channelKey, url: channel.streamUrl, success: false)
        deadRoutes[channel.streamUrl] = DeadRoutePolicy.recordingFailure(deadRoutes[channel.streamUrl])
        if DeadRoutePolicy.isBlocked(deadRoutes[channel.streamUrl]) {
            log("线路多次播放失败，已暂时移除 7 天：\(channel.name)")
        }
        persist()
    }

    // MARK: Subscriptions (multi-source, 6h auto-refresh, keep old on failure)

    private func startAutoRefreshLoop() {
        refreshTask?.cancel()
        refreshTask = Task { [weak self] in
            await self?.refreshDueSubscriptions()
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 30 * 60 * 1_000_000_000)
                if Task.isCancelled { break }
                guard let self else { break }
                await self.refreshDueSubscriptions()
            }
        }
    }

    public func refreshDueSubscriptions() async {
        for sub in subscriptions where sub.needsRefresh() {
            await refreshSubscription(id: sub.id)
        }
    }

    public func refreshSubscription(id: String) async {
        guard let sub = subscriptions.first(where: { $0.id == id }) else { return }
        let fetchUrl = SubscriptionParser.xtreamLiveApiUrl(from: sub.url) ?? sub.url
        var fetchState = sub
        fetchState.url = fetchUrl
        switch await SubscriptionAutoRefresh.fetchIfChanged(state: fetchState) {
        case .updated(let content, var next):
            let parsed = SubscriptionParser.parse(content: content, subscriptionId: sub.id, sourceUrl: sub.url)
            guard !parsed.isEmpty else {
                log("订阅更新内容为空，已保留旧列表。")
                return
            }
            channels.removeAll { $0.subscriptionId == sub.id }
            channels.append(contentsOf: parsed)
            next.url = sub.url
            next.refreshIntervalHours = subscriptionRefreshHours
            replaceSubscription(next)
            log("订阅已自动更新：\(sub.name)，共 \(parsed.count) 个频道。")
            BuluskyDiagnosticsRecorder.shared.record(
                kind: "subscription", result: "ok", elapsedMs: 0, itemCount: parsed.count)
            persist()
        case .unchanged(var next):
            next.url = sub.url
            replaceSubscription(next)
            persist()
        case .failedKeepExisting(let reason, _):
            log(BuluskyChineseError.message(forRaw: reason) + "已保留旧列表。")
            BuluskyDiagnosticsRecorder.shared.record(
                kind: "subscription", result: "fail", elapsedMs: 0,
                errorCode: BuluskyErrorKind.unknown.rawValue)
            if let url = URL(string: sub.url), url.scheme == "https" {
                Task { [weak self] in
                    if let info = await BuluskyCertificateProbe.probe(url: url), info.needsWarning {
                        await MainActor.run {
                            self?.log("订阅服务器证书将在 \(info.daysRemaining ?? 0) 天内到期，请联系源提供方续期。")
                        }
                    }
                }
            }
        }
    }

    private func replaceSubscription(_ next: SubscriptionRefreshState) {
        if let idx = subscriptions.firstIndex(where: { $0.id == next.id }) {
            subscriptions[idx] = next
        }
    }

    public func removeSubscription(id: String) {
        subscriptions.removeAll { $0.id == id }
        channels.removeAll { $0.subscriptionId == id }
        persist()
    }

    /// Adds a subscription by URL (M3U/TXT/JSON/Xtream player_api) and fetches it now.
    public func addSubscription(url rawUrl: String, name: String = "") async {
        let trimmed = rawUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") else {
            statusMessage = "请输入有效的订阅地址。"
            return
        }
        let sub = SubscriptionRefreshState(
            name: name.isEmpty ? "订阅 \(subscriptions.count + 1)" : name,
            url: trimmed,
            refreshIntervalHours: subscriptionRefreshHours,
            lastUpdatedTs: 0
        )
        subscriptions.append(sub)
        persist()
        await refreshSubscription(id: sub.id)
        statusMessage = channels.contains(where: { $0.subscriptionId == sub.id })
            ? "订阅添加成功。"
            : "订阅拉取失败，已保留原有频道。"
    }

    /// Imports pasted text or a single URL in any supported format.
    public func importAnyText(_ content: String) {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.contains("\n"),
           trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") {
            Task { await addSubscription(url: trimmed) }
            return
        }
        let subId = UUID().uuidString
        let parsed = SubscriptionParser.parse(content: content, subscriptionId: subId)
        guard !parsed.isEmpty else {
            statusMessage = "未能识别该列表，请确认格式后重试。"
            return
        }
        channels.append(contentsOf: parsed)
        statusMessage = "导入成功，共 \(parsed.count) 个频道。"
        log(statusMessage)
        persist()
    }

    // Legacy entry point used by older views.
    public func importM3uText(_ content: String, subscriptionId: String = UUID().uuidString) {
        let trimmed = content.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.contains("\n"),
           trimmed.hasPrefix("http://") || trimmed.hasPrefix("https://") {
            Task { await addSubscription(url: trimmed) }
            return
        }
        let parsed = SubscriptionParser.parse(content: content, subscriptionId: subscriptionId)
        guard !parsed.isEmpty else {
            statusMessage = "未能识别该列表，请确认格式后重试。"
            return
        }
        channels.removeAll { $0.subscriptionId == subscriptionId }
        channels.append(contentsOf: parsed)
        statusMessage = "导入成功，共 \(parsed.count) 个频道。"
        persist()
    }

    // MARK: WebDAV configs (password in Keychain)

    public func saveWebDavConfig(_ config: WebDavConfig) {
        if !config.password.isEmpty {
            _ = SecurityStore.saveSecret(account: "webdav_\(config.id.uuidString)", secret: config.password)
        }
        if let idx = webDavConfigs.firstIndex(where: { $0.id == config.id }) {
            webDavConfigs[idx] = config
        } else {
            webDavConfigs.append(config)
        }
        persist()
    }

    public func webDavPassword(for config: WebDavConfig) -> String {
        if !config.password.isEmpty { return config.password }
        return SecurityStore.readSecret(account: "webdav_\(config.id.uuidString)") ?? ""
    }

    public func removeWebDavConfig(id: UUID) {
        webDavConfigs.removeAll { $0.id == id }
        SecurityStore.deleteSecret(account: "webdav_\(id.uuidString)")
        persist()
    }

    // MARK: Unified mounts (passwords/tokens in Keychain only)

    public func mountPassword(for mount: BuluskyMountConfig) -> String {
        SecurityStore.readSecret(account: "mount_\(mount.id.uuidString)_password") ?? ""
    }

    public func mountToken(for mount: BuluskyMountConfig) -> String {
        SecurityStore.readSecret(account: "mount_\(mount.id.uuidString)_token") ?? ""
    }

    public func saveMountToken(id: UUID, token: String) {
        if token.isEmpty {
            SecurityStore.deleteSecret(account: "mount_\(id.uuidString)_token")
        } else {
            _ = SecurityStore.saveSecret(account: "mount_\(id.uuidString)_token", secret: token)
        }
    }

    public func updateMountUserId(id: UUID, userId: String) {
        guard let idx = mounts.firstIndex(where: { $0.id == id }) else { return }
        mounts[idx].userId = userId
        persist()
    }

    /// Save (add or edit) a mount. The password goes to the Keychain; an
    /// empty password on edit keeps the stored one. Returns false when the
    /// Keychain write fails so the form can say so instead of faking success.
    @discardableResult
    public func saveMount(_ mount: BuluskyMountConfig, password: String) -> Bool {
        var mount = mount
        mount.address = mount.kind.normalizedAddress(mount.address)
        if !password.isEmpty {
            guard SecurityStore.saveSecret(
                account: "mount_\(mount.id.uuidString)_password", secret: password
            ) else { return false }
            // A changed password invalidates any stored media-server token.
            saveMountToken(id: mount.id, token: "")
            mount.userId = ""
        }
        if let idx = mounts.firstIndex(where: { $0.id == mount.id }) {
            mounts[idx] = mount
        } else if let idx = mounts.firstIndex(where: { $0.isSameMount(as: mount) }) {
            mount.id = mounts[idx].id
            mounts[idx] = mount
        } else {
            mounts.append(mount)
        }
        // Keep the legacy WebDAV list in sync for older views.
        if mount.kind == .webdav {
            var legacy = WebDavConfig()
            legacy.id = mount.id
            legacy.name = mount.displayName
            legacy.username = mount.username
            legacy.applySmartPaste(mount.address)
            legacy.password = ""
            if let idx = webDavConfigs.firstIndex(where: { $0.id == mount.id }) {
                webDavConfigs[idx] = legacy
            } else {
                webDavConfigs.append(legacy)
            }
        }
        persist()
        return true
    }

    public func setMountEnabled(id: UUID, enabled: Bool) {
        guard let idx = mounts.firstIndex(where: { $0.id == id }) else { return }
        mounts[idx].enabled = enabled
        persist()
    }

    public func removeMount(id: UUID) {
        mounts.removeAll { $0.id == id }
        webDavConfigs.removeAll { $0.id == id }
        SecurityStore.deleteSecret(account: "mount_\(id.uuidString)_password")
        SecurityStore.deleteSecret(account: "mount_\(id.uuidString)_token")
        SecurityStore.deleteSecret(account: "webdav_\(id.uuidString)")
        libraryStore.removeMountItems(mountId: id)
        persist()
    }

    public func toggleFavoriteLibrary(_ item: AppleLibraryItem) {
        if favoriteLibraryIds.contains(item.id) {
            favoriteLibraryIds.remove(item.id)
        } else {
            favoriteLibraryIds.insert(item.id)
        }
        persist()
    }

    /// Called by the player surface when an episode finishes.
    public func handlePlaybackEnded() {
        guard autoPlayNext, let item = libraryQueueItem,
              libraryQueueIndex + 1 < libraryQueue.count else { return }
        let nextIndex = libraryQueueIndex + 1
        libraryStore.play(
            item: item,
            episode: libraryQueue[nextIndex],
            queue: libraryQueue,
            queueIndex: nextIndex,
            state: self
        )
    }

    // MARK: LAN sync apply (no cloud)

    public func applyLanSync(subscriptions incoming: [SubscriptionRefreshState],
                             favoriteKeys incomingFavorites: [String]) {
        for sub in incoming where !subscriptions.contains(where: { $0.url == sub.url }) {
            var copy = sub
            copy.id = UUID().uuidString
            copy.refreshIntervalHours = subscriptionRefreshHours
            copy.lastUpdatedTs = 0
            subscriptions.append(copy)
        }
        favoriteKeys.formUnion(incomingFavorites)
        persist()
        Task { await refreshDueSubscriptions() }
    }
}
