import SwiftUI
import BuluskyCore
#if os(iOS)
import VisionKit
#endif
#if canImport(UIKit)
import UIKit
#elseif canImport(AppKit)
import AppKit
#endif
#if canImport(CoreImage)
import CoreImage
import CoreImage.CIFilterBuiltins
#endif

// MARK: - Brand / splash / floating top bar

public struct BuluskyLogoView: View {
    var height: CGFloat
    public init(height: CGFloat = 34) { self.height = height }
    public var body: some View {
        Image("BuluskyLogo")
            .resizable()
            .scaledToFit()
            .frame(height: height)
            .accessibilityLabel("Bulusky")
    }
}

/// Icon-only brand mark (no letters) for the phone floating corner and the
/// splash. Drawn as a vector so it never shows a white square backing.
public struct BuluskyIconMarkView: View {
    var size: CGFloat
    public init(size: CGFloat = 34) { self.size = size }
    public var body: some View {
        ZStack {
            RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                .stroke(BuluskyTheme.accent, lineWidth: max(2, size * 0.07))
                .background(
                    Color(red: 0.03, green: 0.10, blue: 0.20).opacity(0.72),
                    in: RoundedRectangle(cornerRadius: size * 0.28, style: .continuous)
                )
            Image(systemName: "play.fill")
                .font(.system(size: size * 0.42, weight: .bold))
                .foregroundStyle(BuluskyTheme.accent)
                .offset(x: size * 0.04)
        }
        .frame(width: size, height: size)
        .accessibilityLabel("Bulusky")
    }
}

/// Brand splash: icon first, then the whole letters B-u-l-u-s-k-y one by
/// one (never half-letter slices). Tappable / remote-select to skip.
public struct BuluskySplashView: View {
    @State private var step = 0
    public init() {}

    private let letters = ["B", "u", "l", "u", "s", "k", "y"]

    public var body: some View {
        ZStack {
            BuluskyAmbientBackground()
            VStack(spacing: 22) {
                BuluskyIconMarkView(size: 96)
                    .scaleEffect(step >= 1 ? 1.0 : 0.8)
                    .opacity(step >= 1 ? 1.0 : 0.0)
                HStack(spacing: 2) {
                    ForEach(Array(letters.enumerated()), id: \.offset) { index, letter in
                        Text(letter)
                            .font(.system(size: 54, weight: .bold, design: .rounded))
                            .foregroundStyle(.primary)
                            .opacity(step >= index + 2 ? 1.0 : 0.0)
                            .offset(y: step >= index + 2 ? 0 : 14)
                    }
                }
            }
        }
        .task {
            // Driven by elapsed steps, not first-frame timing, so heavy
            // first composition cannot skip the sequence.
            for next in 1...8 {
                try? await Task.sleep(nanoseconds: 160_000_000)
                if Task.isCancelled { return }
                withAnimation(.spring(response: 0.45, dampingFraction: 0.8)) {
                    step = next
                }
            }
        }
    }
}

/// Floating brand row with NO tray/bar behind it: the logo sits directly on
/// the continuous whole-screen background. Desktop/tablet keep the letters;
/// phone uses BuluskyFloatingIcon instead (no letters, no bar).
public struct BuluskyFloatingTopBar: View {
    var title: String
    public init(title: String = "") { self.title = title }
    public var body: some View {
        HStack(spacing: 12) {
            BuluskyLogoView(height: 28)
            if !title.isEmpty {
                Text(title)
                    .font(.headline)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 6)
    }
}

/// Phone: icon only, floating at the top-left, no letters and no bar.
public struct BuluskyFloatingIcon: View {
    public init() {}
    public var body: some View {
        BuluskyIconMarkView(size: 34)
            .padding(.leading, 14)
            .padding(.top, 6)
            .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topLeading)
            .allowsHitTesting(false)
    }
}

public struct BuluskyRootContainer<Content: View>: View {
    @ObservedObject var state: BuluskyAppState
    @State private var showSplash = true
    let content: () -> Content

    public init(state: BuluskyAppState, @ViewBuilder content: @escaping () -> Content) {
        self.state = state
        self.content = content
    }

    public var body: some View {
        ZStack {
            BuluskyAmbientBackground()
            // Content stays mounted under the splash so first-frame work
            // cannot swallow the animation; the splash overlays it.
            content()
                // No blind focus movement behind the opaque splash.
                .buluskyTvFocusable(!showSplash)
            if showSplash {
                BuluskySplashView()
                    .transition(.opacity)
                    .contentShape(Rectangle())
                    .onTapGesture { dismissSplash() }
                    #if os(tvOS)
                    .focusable()
                    .onPlayPauseCommand { dismissSplash() }
                    .onExitCommand { dismissSplash() }
                    #endif
            }
        }
        .buluskyGlassMode(state.glassMode)
        .buluskyGlassIntensity(state.glassIntensity)
        .preferredColorScheme(state.themeMode.preferredColorScheme)
        .task {
            try? await Task.sleep(nanoseconds: 1_600_000_000)
            dismissSplash()
        }
    }

    private func dismissSplash() {
        guard showSplash else { return }
        withAnimation(.easeInOut(duration: 0.35)) { showSplash = false }
    }
}

// MARK: - Cached poster image (disk cache, offline after first load)

public struct CachedPosterImage: View {
    let urlString: String?
    var headers: [String: String] = [:]
    var verifyCert: Bool = true
    @State private var data: Data?

    public init(urlString: String?, headers: [String: String] = [:],
                verifyCert: Bool = true) {
        self.urlString = urlString
        self.headers = headers
        self.verifyCert = verifyCert
    }

    public var body: some View {
        Group {
            if let data, let image = platformImage(data) {
                image.resizable().scaledToFill()
            } else {
                ZStack {
                    BuluskyTheme.card
                    Image(systemName: "film")
                        .foregroundStyle(.secondary)
                }
            }
        }
        .task(id: urlString ?? "") {
            guard let urlString, !urlString.isEmpty else { return }
            data = await PosterCache.fetchData(for: urlString, headers: headers, verifyCert: verifyCert)
        }
    }

    private func platformImage(_ data: Data) -> Image? {
        #if canImport(UIKit)
        guard let ui = UIImage(data: data) else { return nil }
        return Image(uiImage: ui)
        #elseif canImport(AppKit)
        guard let ns = NSImage(data: data) else { return nil }
        return Image(nsImage: ns)
        #else
        return nil
        #endif
    }
}

// MARK: - Fixed category chips + channel group row

public struct FixedCategoryRow: View {
    @ObservedObject var state: BuluskyAppState
    var large: Bool = false
    public init(state: BuluskyAppState, large: Bool = false) {
        self.state = state
        self.large = large
    }
    public var body: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: large ? 18 : 8) {
                ForEach(FixedLiveCategory.allCases) { category in
                    let selected = state.selectedFixedCategory == category
                    Button {
                        state.selectFixedCategory(category)
                    } label: {
                        // Unfocused: text only, no dark tray. Selected page
                        // keeps a light accent hint; true remote focus gets
                        // the strong highlight via BuluskyBareChip.
                        Label(category.displayName, systemImage: category.systemImage)
                            .font(large ? .title3.weight(.semibold) : .caption.weight(.medium))
                            .modifier(BuluskyBareChip(
                                selected: selected,
                                horizontal: large ? 22 : 12,
                                vertical: large ? 12 : 7
                            ))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, large ? 48 : 14)
            .padding(.vertical, 8)
        }
        .buluskyFocusSection()
    }
}

public struct ChannelGroupRow: View {
    @ObservedObject var state: BuluskyAppState
    let group: ChannelGroup
    var large: Bool = false

    public init(state: BuluskyAppState, group: ChannelGroup, large: Bool = false) {
        self.state = state
        self.group = group
        self.large = large
    }

    public var body: some View {
        HStack(spacing: 12) {
            Button {
                if let first = group.lines.first { state.playChannel(first) }
            } label: {
                HStack(spacing: 12) {
                    CachedPosterImage(urlString: group.logoUrl)
                        .frame(width: large ? 72 : 44, height: large ? 72 : 44)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    VStack(alignment: .leading, spacing: 3) {
                        Text(group.name)
                            .font(large ? .title3.weight(.semibold) : .body.weight(.medium))
                            .lineLimit(1)
                        Text(group.lines.count > 1 ? "\(group.lines.count) 条线路，可切换" : "直播")
                            .font(large ? .callout : .caption2)
                            .foregroundStyle(.secondary)
                    }
                }
                .padding(.horizontal, 8).padding(.vertical, 6)
                .buluskyTvFocus(cornerRadius: 14, enabled: large)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            Spacer(minLength: 8)
            if group.lines.count > 1 {
                Menu {
                    ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                        Button("线路 \(index + 1)") { state.playChannel(line) }
                    }
                } label: {
                    Label("换线", systemImage: "arrow.triangle.2.circlepath")
                        .font(.caption.weight(.medium))
                        .padding(.horizontal, 10).padding(.vertical, 6)
                        .buluskyTvFocus(cornerRadius: 10, enabled: large)
                }
                .menuStyle(.borderlessButton)
            }
            Button {
                if let first = group.lines.first { state.toggleFavorite(first) }
            } label: {
                Image(systemName: isLiked ? "star.fill" : "star")
                    .foregroundStyle(BuluskyTheme.dolbyGold)
                    .padding(10)
                    .buluskyTvFocus(cornerRadius: 10, enabled: large)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isLiked ? "取消喜欢" : "喜欢")
        }
    }

    private var isLiked: Bool {
        group.lines.contains { state.favoriteKeys.contains($0.channelKey) }
    }
}

// MARK: - My = watch history + liked

public struct BuluskyMyView: View {
    @ObservedObject var state: BuluskyAppState
    var large: Bool = false
    public init(state: BuluskyAppState, large: Bool = false) {
        self.state = state
        self.large = large
    }
    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                section(title: "观看历史", groups: state.historyGroups,
                        empty: "暂无观看历史，播放任意频道后会显示在这里。")
                    .buluskyFocusSection()
                section(title: "我喜欢的", groups: state.likedGroups,
                        empty: "暂无喜欢的频道，点频道旁的星标即可添加。")
                    .buluskyFocusSection()
            }
            .padding(large ? 48 : 16)
        }
    }

    @ViewBuilder
    private func section(title: String, groups: [ChannelGroup], empty: String) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            Text(title).font(large ? .title2.bold() : .headline)
            if groups.isEmpty {
                Text(empty).foregroundStyle(.secondary).font(large ? .title3 : .callout)
            } else {
                ForEach(groups) { group in
                    ChannelGroupRow(state: state, group: group, large: large)
                        .padding(12)
                        .buluskyGlassCard(cornerRadius: 16)
                }
            }
        }
    }
}

// MARK: - Subscriptions manager

public struct SubscriptionManagerView: View {
    @ObservedObject var state: BuluskyAppState
    @State private var newUrl = ""
    @State private var pasteText = ""
    @State private var isWorking = false
    @FocusState private var focusedField: Int?
    public init(state: BuluskyAppState) { self.state = state }

    public var body: some View {
        Form {
            Section("添加订阅（M3U / TXT / JSON / Xtream）") {
                TextField("订阅地址", text: $newUrl)
                    .autocorrectionDisabled(true)
                    .focused($focusedField, equals: 0)
                Button(isWorking ? "正在拉取…" : "添加并拉取") {
                    isWorking = true
                    Task {
                        await state.addSubscription(url: newUrl)
                        newUrl = ""
                        isWorking = false
                    }
                }
                .disabled(isWorking || newUrl.trimmingCharacters(in: .whitespaces).isEmpty)
                Text("每 6 小时自动更新，更新失败保留旧列表。")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("粘贴列表文本") {
                TextField("粘贴 M3U / TXT / JSON 列表", text: $pasteText, axis: .vertical)
                    .lineLimit(4...8)
                Button("解析并导入") {
                    state.importAnyText(pasteText)
                    pasteText = ""
                }
                .disabled(pasteText.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
            }
            Section("我的订阅") {
                if state.subscriptions.isEmpty {
                    Text("暂无订阅").foregroundStyle(.secondary)
                }
                ForEach(state.subscriptions) { sub in
                    HStack {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(sub.name)
                            Text("\(state.channels.filter { $0.subscriptionId == sub.id }.count) 个频道 · 每 6 小时更新")
                                .font(.caption).foregroundStyle(.secondary)
                        }
                        Spacer()
                        Button("立即更新") {
                            Task { await state.refreshSubscription(id: sub.id) }
                        }
                        Button(role: .destructive) {
                            state.removeSubscription(id: sub.id)
                        } label: {
                            Image(systemName: "trash")
                                .padding(8)
                                .buluskyTvFocus(cornerRadius: 10)
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
            if !state.statusMessage.isEmpty {
                Section { Text(state.statusMessage).font(.callout) }
            }
        }
        .navigationTitle("订阅")
        .defaultFocus($focusedField, 0)
    }
}

// MARK: - Hidden safety & privacy section

public struct HiddenPrivacyView: View {
    @ObservedObject var state: BuluskyAppState
    @State private var newPassword = ""
    @State private var message = ""
    public init(state: BuluskyAppState) { self.state = state }

    public var body: some View {
        Form {
            Section("安全与隐私") {
                Text("受保护频道在锁定时不会出现在直播、搜索、收藏、历史和首页推荐中；解锁后在直播可见，切到普通频道自动上锁。")
                    .font(.caption).foregroundStyle(.secondary)
                if state.privacyUnlocked {
                    Button("立即上锁") { state.lockPrivacy() }
                }
            }
            Section(state.hasPrivacyPassword ? "修改密码（留空保存则取消密码）" : "设置密码（可选）") {
                SecureField("新密码，至少 4 位", text: $newPassword)
                Button("保存") {
                    if state.setPrivacyPassword(newPassword) {
                        message = newPassword.isEmpty ? "已取消密码，隐藏触发即可解锁。" : "密码已保存。"
                        newPassword = ""
                    } else {
                        message = "密码至少需要 4 位。"
                    }
                }
                if !message.isEmpty { Text(message).font(.caption) }
            }
            Section("选择受保护频道") {
                if state.channels.isEmpty {
                    Text("暂无频道").foregroundStyle(.secondary)
                }
                ForEach(ChannelMerger.merge(state.channels)) { group in
                    if let first = group.lines.first {
                        Toggle(group.name, isOn: Binding(
                            get: { state.isProtected(first) },
                            set: { _ in state.toggleProtected(first) }
                        ))
                    }
                }
            }
        }
        .navigationTitle("安全与隐私")
    }
}

// MARK: - Settings: eight confirmed categories, original Form layout
// 播放与画质 / 订阅与节目单 / 影视库与网盘 / 声音与字幕 / 主题 /
// 网络与缓存 / 更新与关于 / 支持与打赏. Hidden safety section stays hidden
// (version row x5 within 3s; tvOS Menu x5 while the row is focused).

/// tvOS has no Stepper/Slider: a focusable minus/value/plus row that really
/// adjusts the bound value (remote-focusable buttons, bounds disable).
private struct BuluskyValueAdjustRow: View {
    var title: String
    var valueText: String
    var canDecrement: Bool
    var canIncrement: Bool
    var onDecrement: () -> Void
    var onIncrement: () -> Void

    var body: some View {
        HStack(spacing: 16) {
            Text(title)
            Spacer()
            Button { onDecrement() } label: {
                Image(systemName: "minus").frame(width: 44, height: 36)
            }
            .buttonStyle(BuluskyGlassButtonStyle())
            .disabled(!canDecrement)
            .accessibilityLabel("\(title)减少")
            Text(valueText)
                .font(.body.monospacedDigit())
                .frame(minWidth: 72)
            Button { onIncrement() } label: {
                Image(systemName: "plus").frame(width: 44, height: 36)
            }
            .buttonStyle(BuluskyGlassButtonStyle())
            .disabled(!canIncrement)
            .accessibilityLabel("\(title)增加")
        }
    }
}

public struct BuluskySettingsView: View {
    @ObservedObject var state: BuluskyAppState
    var formFactor: BuluskyFormFactor = .phone
    /// tvOS only: a lone Menu press on the focused version row exits to the
    /// live tab (Menu is also Back, so x5 is counted before exiting).
    var onTvMenuExit: (() -> Void)?
    @State private var trigger = HiddenTriggerTracker()
    @State private var menuTrigger = HiddenTriggerTracker()
    @State private var menuExitTask: Task<Void, Never>?
    @State private var showHidden = false
    @State private var unlockPassword = ""
    @State private var unlockMessage = ""
    @State private var needsPassword = false
    @State private var cacheText = ""
    @State private var hasCrashLog = false
    @FocusState private var hiddenFocus: String?

    public init(state: BuluskyAppState, formFactor: BuluskyFormFactor = .phone,
                onTvMenuExit: (() -> Void)? = nil) {
        self.state = state
        self.formFactor = formFactor
        self.onTvMenuExit = onTvMenuExit
    }

    public var body: some View {
        Form {
            playbackSection
            subscriptionSection
            librarySection
            audioSubtitleSection
            themeSection
            networkCacheSection
            updateAboutSection
            supportSection
            if needsPassword && !state.privacyUnlocked {
                Section("请输入密码") {
                    SecureField("密码", text: $unlockPassword)
                        .focused($hiddenFocus, equals: "unlock")
                    Button("解锁") {
                        if state.unlockPrivacy(password: unlockPassword) {
                            needsPassword = false
                            showHidden = true
                            unlockPassword = ""
                            unlockMessage = ""
                            focusHidden("hidden-link")
                        } else {
                            unlockMessage = "密码不正确。"
                        }
                    }
                    if !unlockMessage.isEmpty {
                        Text(unlockMessage).font(.caption).foregroundStyle(.red)
                    }
                }
            }
            if showHidden && state.privacyUnlocked {
                Section {
                    NavigationLink("安全与隐私") { HiddenPrivacyView(state: state) }
                        .focused($hiddenFocus, equals: "hidden-link")
                }
            }
        }
        .navigationTitle("设置")
        .onAppear { refreshCacheText() }
        #if os(macOS)
        .onKeyPress { press in
            if press.key == KeyEquivalent("9") && press.modifiers.contains(.function) {
                registerHiddenTrigger()
                return .handled
            }
            return .ignored
        }
        #endif
    }

    private var playbackSection: some View {
        Section("播放与画质") {
            Picker("画质", selection: $state.qualityPreset) {
                ForEach(QualityPreset.allCases) { preset in
                    Text(preset.rawValue).tag(preset)
                }
            }
            Text("只限制可选线路/版本的上限，不把低清假装成高清。")
                .font(.caption).foregroundStyle(.secondary)
            Picker("解码方式", selection: $state.decodeMode) {
                ForEach(BuluskyDecodeMode.allCases) { mode in
                    Text(mode.displayName).tag(mode)
                }
            }
            Picker("播放缓冲", selection: $state.bufferMode) {
                ForEach(BuluskyBufferMode.allCases) { mode in
                    Text(mode.displayName).tag(mode)
                }
            }
            Toggle("自动播放下一集", isOn: $state.autoPlayNext)
            Picker("Dolby Vision", selection: $state.dolbyVisionMode) {
                ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                    Text(mode.rawValue.uppercased()).tag(mode)
                }
            }
        }
    }

    private var subscriptionSection: some View {
        Section("订阅与节目单") {
            NavigationLink("直播订阅") { SubscriptionManagerView(state: state) }
            #if os(tvOS)
            BuluskyValueAdjustRow(
                title: "自动更新间隔",
                valueText: "\(state.subscriptionRefreshHours) 小时",
                canDecrement: state.subscriptionRefreshHours > 1,
                canIncrement: state.subscriptionRefreshHours < 48,
                onDecrement: { state.subscriptionRefreshHours = max(1, state.subscriptionRefreshHours - 1) },
                onIncrement: { state.subscriptionRefreshHours = min(48, state.subscriptionRefreshHours + 1) }
            )
            #else
            Stepper(
                "自动更新间隔：\(state.subscriptionRefreshHours) 小时",
                value: $state.subscriptionRefreshHours, in: 1...48
            )
            #endif
            Text("更新失败保留旧列表，不清空频道。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var librarySection: some View {
        Section("影视库与网盘") {
            NavigationLink {
                BuluskyMountManagerView(state: state, formFactor: formFactor)
            } label: {
                HStack {
                    Text("挂载管理")
                    Spacer()
                    Text("\(state.mounts.count) 个挂载")
                        .foregroundStyle(.secondary)
                }
            }
            NavigationLink("扫码同步（局域网）") { LanSyncView(state: state) }
            Button("刷新扫描影视库") {
                state.libraryStore.manualRefresh(state: state)
            }
            .disabled(state.libraryStore.isScanning || state.mounts.isEmpty)
            if !state.libraryStore.statusText.isEmpty {
                Text(state.libraryStore.statusText)
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
    }

    private var audioSubtitleSection: some View {
        Section("声音与字幕") {
            #if os(tvOS)
            BuluskyValueAdjustRow(
                title: "默认音量",
                valueText: "\(Int((state.defaultVolume * 100).rounded()))%",
                canDecrement: state.defaultVolume > 0,
                canIncrement: state.defaultVolume < 1,
                onDecrement: { state.defaultVolume = max(0, ((state.defaultVolume - 0.1) * 10).rounded() / 10) },
                onIncrement: { state.defaultVolume = min(1, ((state.defaultVolume + 0.1) * 10).rounded() / 10) }
            )
            #else
            HStack {
                Text("默认音量")
                Slider(value: $state.defaultVolume, in: 0...1)
                Text("\(Int(state.defaultVolume * 100))%")
                    .font(.caption.monospacedDigit())
                    .foregroundStyle(.secondary)
            }
            #endif
            Toggle("显示字幕", isOn: $state.subtitleEnabled)
            Picker("音轨语言偏好", selection: $state.audioLanguage) {
                Text("跟随片源").tag("")
                Text("中文").tag("zh")
                Text("英语").tag("en")
                Text("日语").tag("ja")
                Text("韩语").tag("ko")
            }
            Text("音轨/字幕按片源实际轨道选择，片源没有对应轨道时保持默认。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var themeSection: some View {
        Section("主题") {
            Picker("玻璃效果", selection: $state.glassMode) {
                ForEach(BuluskyGlassMode.allCases) { mode in
                    Text(mode.displayName).tag(mode)
                }
            }
            Picker("外观模式", selection: $state.themeMode) {
                ForEach(BuluskyThemeMode.allCases) { mode in
                    Text(mode.displayName).tag(mode)
                }
            }
            #if os(tvOS)
            BuluskyValueAdjustRow(
                title: "玻璃强度",
                valueText: "\(Int((state.glassIntensity * 100).rounded()))%",
                canDecrement: state.glassIntensity > 0,
                canIncrement: state.glassIntensity < 1,
                onDecrement: { state.glassIntensity = max(0, ((state.glassIntensity - 0.1) * 10).rounded() / 10) },
                onIncrement: { state.glassIntensity = min(1, ((state.glassIntensity + 0.1) * 10).rounded() / 10) }
            )
            #else
            HStack {
                Text("玻璃强度")
                Slider(value: $state.glassIntensity, in: 0...1)
            }
            #endif
            Text("液态玻璃为真实背景采样模糊；开启系统“降低透明度”时自动降级为实心。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var networkCacheSection: some View {
        Section("网络与缓存") {
            HStack {
                Text("海报缓存")
                Spacer()
                Text(cacheText).foregroundStyle(.secondary)
            }
            Picker("缓存上限", selection: $state.posterCacheLimitMB) {
                Text("128 MB").tag(128)
                Text("256 MB").tag(256)
                Text("512 MB").tag(512)
                Text("1 GB").tag(1024)
                Text("2 GB").tag(2048)
            }
            Button("清理海报缓存") {
                PosterCache.clear()
                refreshCacheText()
            }
            Text("清理海报不影响挂载、订阅与影视库扫描结果。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var updateAboutSection: some View {
        Section("更新与关于") {
            // Focusable on tvOS (a plain HStack + onTapGesture can never
            // receive remote focus). OK x5 or Menu x5 within 3s triggers
            // the hidden section; a lone Menu press exits to Live.
            Button {
                registerHiddenTrigger()
            } label: {
                HStack {
                    Text("Bulusky")
                    Spacer()
                    Text(BuluskyVersionInfo.display)
                        .foregroundStyle(.secondary)
                }
                .padding(.horizontal, 8).padding(.vertical, 6)
                .buluskyTvFocus(cornerRadius: 12, enabled: formFactor == .tv)
                .contentShape(Rectangle())
            }
            .buttonStyle(.plain)
            #if os(tvOS)
            .onExitCommand { registerMenuPress() }
            #endif
            Toggle("自动检查更新", isOn: $state.autoCheckUpdate)
            VersionAndUpdateCard(
                device: AppleDeviceDetector.detect(for: BuluskyPlatform.currentApple),
                autoCheck: state.autoCheckUpdate
            )
            .environmentObject(state)
            if hasCrashLog {
                HStack {
                    Text("崩溃日志已落盘（不含账号与地址）")
                        .font(.caption).foregroundStyle(.secondary)
                    Spacer()
                    Button("清除") {
                        BuluskyCrashLog.clear()
                        hasCrashLog = false
                    }
                    .font(.caption)
                }
            }
            BuluskySafeModeBanner()
            BuluskyDiagnosticsExportView()
            Text("纯播放器：只播放你导入或挂载的内容，不内置节目源。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private var supportSection: some View {
        Section("支持与打赏") {
            Text("Bulusky 免费使用，打赏完全自愿且不解锁任何功能。打赏二维码尚未配置，配置后会在这里按语言显示。")
                .font(.caption).foregroundStyle(.secondary)
        }
    }

    private func refreshCacheText() {
        let bytes = PosterCache.totalBytes
        cacheText = ByteCountFormatter.string(fromByteCount: bytes, countStyle: .file)
        hasCrashLog = BuluskyCrashLog.hasLog
        PosterCache.trim(limitMB: state.posterCacheLimitMB)
    }

    #if os(tvOS)
    private func registerMenuPress() {
        if menuTrigger.register() {
            menuExitTask?.cancel()
            registerHiddenTriggerDirect()
            return
        }
        menuExitTask?.cancel()
        menuExitTask = Task {
            try? await Task.sleep(nanoseconds: 700_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { onTvMenuExit?() }
        }
    }

    private func registerHiddenTriggerDirect() {
        if state.hasPrivacyPassword && !state.privacyUnlocked {
            needsPassword = true
            focusHidden("unlock")
        } else {
            _ = state.unlockPrivacy(password: "")
            showHidden = true
            focusHidden("hidden-link")
        }
    }
    #endif

    private func registerHiddenTrigger() {
        guard trigger.register() else { return }
        if state.hasPrivacyPassword && !state.privacyUnlocked {
            needsPassword = true
            focusHidden("unlock")
        } else {
            _ = state.unlockPrivacy(password: "")
            showHidden = true
            focusHidden("hidden-link")
        }
    }

    /// The password/link sections appear below the fold; without this the
    /// user must hunt for them with focus still on the version row.
    private func focusHidden(_ target: String) {
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 200_000_000)
            hiddenFocus = target
        }
    }
}

// MARK: - QR image + LAN sync view

public struct QrCodeImageView: View {
    let string: String
    public init(string: String) { self.string = string }
    public var body: some View {
        Group {
            if let image = makeImage() {
                image.resizable().interpolation(.none).scaledToFit()
            } else {
                Image(systemName: "qrcode").font(.largeTitle)
            }
        }
    }

    private func makeImage() -> Image? {
        #if canImport(CoreImage)
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(string.utf8)
        filter.correctionLevel = "M"
        guard let output = filter.outputImage else { return nil }
        let scaled = output.transformed(by: CGAffineTransform(scaleX: 10, y: 10))
        let context = CIContext()
        guard let cg = context.createCGImage(scaled, from: scaled.extent) else { return nil }
        #if canImport(UIKit)
        return Image(uiImage: UIImage(cgImage: cg))
        #elseif canImport(AppKit)
        return Image(nsImage: NSImage(cgImage: cg, size: NSSize(width: 240, height: 240)))
        #else
        return nil
        #endif
        #else
        return nil
        #endif
    }
}

public struct LanSyncView: View {
    @ObservedObject var state: BuluskyAppState
    @StateObject private var receiver = LanSyncReceiver()
    @State private var pasteCode = ""
    @State private var sendStatus = ""
    @State private var showScanner = false

    public init(state: BuluskyAppState) { self.state = state }

    public var body: some View {
        Form {
            Section("接收同步（本机显示二维码）") {
                if receiver.isListening && !receiver.qrString.isEmpty {
                    QrCodeImageView(string: receiver.qrString)
                        .frame(width: 220, height: 220)
                        .frame(maxWidth: .infinity)
                }
                Text(receiver.statusText).font(.callout).foregroundStyle(.secondary)
                if receiver.isListening {
                    Button("停止接收") { receiver.stop() }
                } else {
                    Button("开始接收") {
                        let appState = state
                        receiver.onPayload = { payload in
                            appState.applyLanSync(subscriptions: payload.subscriptions,
                                                  favoriteKeys: payload.favoriteKeys)
                        }
                        receiver.start()
                    }
                }
            }
            Section("推送到另一台设备") {
                #if os(iOS)
                Button("扫码推送") { showScanner = true }
                #endif
                TextField("或粘贴对方二维码内容", text: $pasteCode)
                    .autocorrectionDisabled(true)
                Button("推送订阅与喜欢列表") {
                    Task {
                        sendStatus = await LanSyncSender.send(
                            qrString: pasteCode,
                            subscriptions: state.subscriptions,
                            favoriteKeys: Array(state.favoriteKeys)
                        )
                    }
                }
                .disabled(pasteCode.trimmingCharacters(in: .whitespaces).isEmpty)
                if !sendStatus.isEmpty {
                    Text(sendStatus).font(.callout).foregroundStyle(.secondary)
                }
            }
            Section {
                Text("仅通过同一局域网直连同步，不经过云端，不需要账号。")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("扫码同步")
        .onDisappear { receiver.stop() }
        #if os(iOS)
        .sheet(isPresented: $showScanner) {
            QrScannerSheet { scanned in
                pasteCode = scanned
                showScanner = false
                Task {
                    sendStatus = await LanSyncSender.send(
                        qrString: scanned,
                        subscriptions: state.subscriptions,
                        favoriteKeys: Array(state.favoriteKeys)
                    )
                }
            }
        }
        #endif
    }
}

#if os(iOS)

public struct QrScannerSheet: View {
    var onScanned: (String) -> Void
    @Environment(\.dismiss) private var dismiss
    public init(onScanned: @escaping (String) -> Void) { self.onScanned = onScanned }
    public var body: some View {
        NavigationStack {
            Group {
                if DataScannerViewController.isSupported && DataScannerViewController.isAvailable {
                    QrScannerRepresentable(onScanned: onScanned)
                } else {
                    Text("当前设备不支持相机扫码，请改用粘贴二维码内容。")
                        .foregroundStyle(.secondary)
                        .padding()
                }
            }
            .navigationTitle("扫码推送")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
        }
    }
}

private struct QrScannerRepresentable: UIViewControllerRepresentable {
    var onScanned: (String) -> Void

    func makeCoordinator() -> Coordinator { Coordinator(onScanned: onScanned) }

    func makeUIViewController(context: Context) -> DataScannerViewController {
        let controller = DataScannerViewController(
            recognizedDataTypes: [.barcode(symbologies: [.qr])],
            qualityLevel: .balanced,
            recognizesMultipleItems: false,
            isHighFrameRateTrackingEnabled: false,
            isHighlightingEnabled: true
        )
        controller.delegate = context.coordinator
        try? controller.startScanning()
        return controller
    }

    func updateUIViewController(_ uiViewController: DataScannerViewController, context: Context) {}

    final class Coordinator: NSObject, DataScannerViewControllerDelegate {
        let onScanned: (String) -> Void
        var delivered = false
        init(onScanned: @escaping (String) -> Void) { self.onScanned = onScanned }
        func dataScanner(_ dataScanner: DataScannerViewController,
                         didAdd addedItems: [RecognizedItem],
                         allItems: [RecognizedItem]) {
            guard !delivered else { return }
            for item in addedItems {
                if case .barcode(let barcode) = item, let payload = barcode.payloadStringValue {
                    delivered = true
                    onScanned(payload)
                    return
                }
            }
        }
    }
}
#endif
