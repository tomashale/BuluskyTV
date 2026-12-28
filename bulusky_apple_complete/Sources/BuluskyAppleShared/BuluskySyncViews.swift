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

/// ~2 second brand splash, then hands over to the main interface.
public struct BuluskySplashView: View {
    @State private var appeared = false
    public init() {}
    public var body: some View {
        ZStack {
            BuluskyAmbientBackground()
            BuluskyLogoView(height: 92)
                .scaleEffect(appeared ? 1.0 : 0.86)
                .opacity(appeared ? 1.0 : 0.0)
        }
        .onAppear {
            withAnimation(.spring(response: 0.7, dampingFraction: 0.82)) {
                appeared = true
            }
        }
    }
}

/// Floating glass top bar carrying the logo; apps hide it during playback.
public struct BuluskyFloatingTopBar: View {
    var title: String
    public init(title: String = "") { self.title = title }
    public var body: some View {
        HStack(spacing: 12) {
            BuluskyLogoView(height: 30)
            if !title.isEmpty {
                Text(title)
                    .font(.headline)
                    .lineLimit(1)
            }
            Spacer(minLength: 0)
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 10)
        .buluskyGlassCard(cornerRadius: 20)
        .padding(.horizontal, 14)
        .padding(.top, 8)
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
            if showSplash {
                BuluskySplashView()
                    .transition(.opacity)
            } else {
                content()
                    .transition(.opacity)
            }
        }
        .buluskyGlassMode(state.glassMode)
        .preferredColorScheme(state.themeMode.preferredColorScheme)
        .task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            withAnimation(.easeInOut(duration: 0.35)) { showSplash = false }
        }
    }
}

// MARK: - Cached poster image (disk cache, offline after first load)

public struct CachedPosterImage: View {
    let urlString: String?
    var headers: [String: String] = [:]
    @State private var data: Data?

    public init(urlString: String?, headers: [String: String] = [:]) {
        self.urlString = urlString
        self.headers = headers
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
            data = await PosterCache.fetchData(for: urlString, headers: headers)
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
                        Label(category.displayName, systemImage: category.systemImage)
                            .font(large ? .title3.weight(.semibold) : .caption.weight(.medium))
                            .padding(.horizontal, large ? 22 : 12)
                            .padding(.vertical, large ? 12 : 7)
                            .background(selected ? BuluskyTheme.accent : BuluskyTheme.card)
                            .foregroundStyle(selected ? Color.white : Color.primary)
                            .clipShape(Capsule())
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal, large ? 48 : 14)
            .padding(.vertical, 8)
        }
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
            Spacer(minLength: 8)
            if group.lines.count > 1 {
                Menu {
                    ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                        Button("线路 \(index + 1)") { state.playChannel(line) }
                    }
                } label: {
                    Label("换线", systemImage: "arrow.triangle.2.circlepath")
                        .font(.caption.weight(.medium))
                }
                .menuStyle(.borderlessButton)
            }
            Button {
                if let first = group.lines.first { state.toggleFavorite(first) }
            } label: {
                Image(systemName: isLiked ? "star.fill" : "star")
                    .foregroundStyle(BuluskyTheme.dolbyGold)
            }
            .buttonStyle(.plain)
            .accessibilityLabel(isLiked ? "取消喜欢" : "喜欢")
        }
        .contentShape(Rectangle())
        .onTapGesture {
            if let first = group.lines.first { state.playChannel(first) }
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
                section(title: "我喜欢的", groups: state.likedGroups,
                        empty: "暂无喜欢的频道，点频道旁的星标即可添加。")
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
    public init(state: BuluskyAppState) { self.state = state }

    public var body: some View {
        Form {
            Section("添加订阅（M3U / TXT / JSON / Xtream）") {
                TextField("订阅地址", text: $newUrl)
                    .autocorrectionDisabled(true)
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

// MARK: - Settings (appearance, sources, LAN sync, hidden trigger on version)

public struct BuluskySettingsView: View {
    @ObservedObject var state: BuluskyAppState
    @State private var trigger = HiddenTriggerTracker()
    @State private var showHidden = false
    @State private var unlockPassword = ""
    @State private var unlockMessage = ""
    @State private var needsPassword = false

    public init(state: BuluskyAppState) { self.state = state }

    public var body: some View {
        Form {
            Section("外观") {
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
                Text("开启系统“降低透明度”时自动降级为实心。")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("播放") {
                Picker("默认画质", selection: $state.qualityPreset) {
                    ForEach(QualityPreset.allCases) { preset in
                        Text(preset.rawValue).tag(preset)
                    }
                }
                Picker("Dolby Vision", selection: $state.dolbyVisionMode) {
                    ForEach(DolbyVisionMode.allCases, id: \.self) { mode in
                        Text(mode.rawValue.uppercased()).tag(mode)
                    }
                }
                Text("智能解码：硬解优先，失败自动软解重试，并按频道记忆。")
                    .font(.caption).foregroundStyle(.secondary)
            }
            Section("内容来源") {
                NavigationLink("直播订阅") { SubscriptionManagerView(state: state) }
                NavigationLink("WebDAV 挂载") { WebDavLibraryView(state: state) }
                NavigationLink("扫码同步（局域网）") { LanSyncView(state: state) }
            }
            if needsPassword && !state.privacyUnlocked {
                Section("请输入密码") {
                    SecureField("密码", text: $unlockPassword)
                    Button("解锁") {
                        if state.unlockPrivacy(password: unlockPassword) {
                            needsPassword = false
                            showHidden = true
                            unlockPassword = ""
                            unlockMessage = ""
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
                }
            }
            Section("关于") {
                HStack {
                    Text("Bulusky")
                    Spacer()
                    Text(Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.3.0")
                        .foregroundStyle(.secondary)
                }
                .contentShape(Rectangle())
                .onTapGesture { registerHiddenTrigger() }
                Text("纯播放器：只播放你导入或挂载的内容，不内置节目源。")
                    .font(.caption).foregroundStyle(.secondary)
            }
        }
        .navigationTitle("设置")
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

    private func registerHiddenTrigger() {
        guard trigger.register() else { return }
        if state.hasPrivacyPassword && !state.privacyUnlocked {
            needsPassword = true
        } else {
            _ = state.unlockPrivacy(password: "")
            showHidden = true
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
