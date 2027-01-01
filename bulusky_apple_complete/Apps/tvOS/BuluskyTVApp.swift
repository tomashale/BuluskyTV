import SwiftUI
import BuluskyCore
import BuluskyAppleShared

@main
struct BuluskyTVApp: App {
    @StateObject private var appState = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup {
            BuluskyRootContainer(state: appState) {
                TvRootTabView()
            }
            .environmentObject(appState)
            .environmentObject(vodStore)
        }
    }
}

/// tvOS layout: far-distance large type, focus navigation with a clear focus
/// ring, bottom channel cards, layered back (fullscreen -> browse -> tabs),
/// play/pause and digit keys where the remote provides them.
struct TvRootTabView: View {
    @EnvironmentObject var appState: BuluskyAppState
    @EnvironmentObject var vodStore: VodSourceStore
    @State private var selectedTab = 0

    var body: some View {
        // Five confirmed tabs: 直播 / 影视库 / 收藏 / 搜索 / 设置.
        TabView(selection: $selectedTab) {
            TvLiveView(goSettings: { selectedTab = 4 })
                .tabItem { Label("直播", systemImage: "play.tv.fill") }
                .tag(0)
            NavigationStack {
                BuluskyLibraryView(state: appState, formFactor: .tv)
            }
            .tabItem { Label("影视库", systemImage: "film.stack.fill") }
            .tag(1)
            NavigationStack {
                BuluskyFavoritesView(state: appState, formFactor: .tv)
            }
            .tabItem { Label("收藏", systemImage: "star.fill") }
            .tag(2)
            NavigationStack {
                BuluskySearchView(state: appState, formFactor: .tv)
            }
            .tabItem { Label("搜索", systemImage: "magnifyingglass") }
            .tag(3)
            NavigationStack {
                BuluskySettingsView(
                    state: appState, formFactor: .tv,
                    onTvMenuExit: { selectedTab = 0 }
                )
            }
            .tabItem { Label("设置", systemImage: "gearshape.fill") }
            .tag(4)
        }
    }
}

private enum TvFocus: Hashable {
    case category(FixedLiveCategory)
    case channel(String)
    case fullscreenButton
    case emptySettings
    case fullscreenSurface
}

struct TvLiveView: View {
    @EnvironmentObject var appState: BuluskyAppState
    var goSettings: () -> Void = {}
    @FocusState private var focus: TvFocus?
    @State private var isFullscreen = false
    @State private var showChannelBar = true
    @State private var hideBarTask: Task<Void, Never>?
    @State private var playPauseNonce = 0
    @State private var revealHudNonce = 0
    @State private var commandNonce = 0
    @State private var playbackCommand: BuluskyPlaybackCommand = .info
    @State private var surfaceOverlayVisible = false
    @State private var digitBuffer = ""
    @State private var digitTask: Task<Void, Never>?

    var body: some View {
        Group {
            if isFullscreen {
                fullscreenView
            } else {
                browseView
            }
        }
        .background(BuluskyAmbientBackground())
        .onPlayPauseCommand {
            playPauseNonce += 1
        }
        .onKeyPress { press in
            handleKey(press)
        }
    }

    // MARK: Browse (player preview + categories + bottom channel cards)

    private var browseView: some View {
        VStack(alignment: .leading, spacing: 26) {
            HStack(spacing: 24) {
                BuluskyLogoView(height: 54)
                Text(appState.selectedChannel?.name ?? "直播")
                    .font(.title2.weight(.semibold))
                    .lineLimit(1)
                Spacer()
                if appState.selectedChannel != nil {
                    Button { enterFullscreen() } label: {
                        Text("全屏播放")
                            .font(.title3.weight(.semibold))
                            .modifier(BuluskyBareChip(horizontal: 24, vertical: 12))
                    }
                    .buttonStyle(.plain)
                    .focused($focus, equals: .fullscreenButton)
                }
            }
            .padding(.horizontal, 64)
            .padding(.top, 36)

            BuluskyPlayerSurface(state: appState, playPauseNonce: playPauseNonce,
                                 revealHudNonce: revealHudNonce)
                .frame(maxWidth: .infinity)
                .frame(height: 430)
                .clipShape(RoundedRectangle(cornerRadius: 20, style: .continuous))
                .padding(.horizontal, 64)

            categoryRow

            if appState.channels.isEmpty {
                VStack(alignment: .leading, spacing: 18) {
                    Text("暂无频道，请前往“设置”添加订阅，或扫码同步。")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                    Button { goSettings() } label: {
                        Text("前往设置添加订阅")
                            .font(.title3.weight(.semibold))
                            .modifier(BuluskyBareChip(horizontal: 24, vertical: 12))
                    }
                    .buttonStyle(.plain)
                    .focused($focus, equals: .emptySettings)
                }
                .padding(.horizontal, 64)
            } else if appState.filteredGroups.isEmpty {
                Text("该分类暂无频道")
                    .font(.title3)
                    .foregroundStyle(.secondary)
                    .padding(.horizontal, 64)
            } else {
                channelCardBar
            }
            Spacer(minLength: 0)
        }
        .defaultFocus($focus, .category(.all))
    }

    private var categoryRow: some View {
        ScrollViewReader { proxy in
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 20) {
                ForEach(FixedLiveCategory.allCases) { category in
                    let selected = appState.selectedFixedCategory == category
                    Button {
                        appState.selectFixedCategory(category)
                    } label: {
                        // Unfocused: text only, no dark tray; selected keeps
                        // a light hint, true focus is the strong highlight.
                        Label(category.displayName, systemImage: category.systemImage)
                            .font(.title3.weight(.semibold))
                            .modifier(BuluskyBareChip(
                                selected: selected, horizontal: 26, vertical: 14
                            ))
                    }
                    .buttonStyle(.plain)
                    .focused($focus, equals: .category(category))
                    .id(TvFocus.category(category))
                }
            }
            .padding(.horizontal, 64)
            .padding(.vertical, 12)
        }
        .focusSection()
        .onChange(of: focus) { _, newValue in
            if case .category = newValue {
                withAnimation { proxy.scrollTo(newValue, anchor: .center) }
            }
        }
        }
    }

    private var channelCardBar: some View {
        ScrollViewReader { proxy in
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 28) {
                ForEach(Array(appState.filteredGroups.enumerated()), id: \.element.id) { index, group in
                    Button {
                        play(group, fullscreen: true)
                    } label: {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack(spacing: 10) {
                                Text("\(index + 1)")
                                    .font(.callout.weight(.bold))
                                    .foregroundStyle(.secondary)
                                CachedPosterImage(urlString: group.logoUrl)
                                    .frame(width: 56, height: 56)
                                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                            }
                            Text(group.name)
                                .font(.title3.weight(.semibold))
                                .lineLimit(1)
                            Text(group.lines.count > 1 ? "\(group.lines.count) 条线路" : "直播")
                                .font(.callout)
                                .foregroundStyle(.secondary)
                        }
                        .frame(width: 300, alignment: .leading)
                        .padding(22)
                        .buluskyTvFocus(cornerRadius: 20)
                    }
                    .buttonStyle(.plain)
                    .buluskyGlassCard(cornerRadius: 20)
                    .focused($focus, equals: .channel(group.key))
                    .id(TvFocus.channel(group.key))
                    .contextMenu {
                        Button("喜欢 / 取消喜欢") {
                            if let first = group.lines.first {
                                appState.toggleFavorite(first)
                            }
                        }
                        if group.lines.count > 1 {
                            ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                                Button("切换线路 \(index + 1)") { appState.playChannel(line) }
                            }
                        }
                    }
                }
            }
            .padding(.horizontal, 64)
            .padding(.vertical, 16)
        }
        .focusSection()
        .onChange(of: focus) { _, newValue in
            if case .channel = newValue {
                withAnimation { proxy.scrollTo(newValue, anchor: .center) }
            }
            // Any focus movement in fullscreen keeps the bar alive.
            if isFullscreen && showChannelBar { scheduleBarHide() }
        }
        }
    }

    // MARK: Fullscreen immersive (exit returns to browse, HUD idle-hides)

    private var fullscreenView: some View {
        ZStack(alignment: .bottom) {
            BuluskyPlayerSurface(state: appState, playPauseNonce: playPauseNonce,
                                 revealHudNonce: revealHudNonce,
                                 commandNonce: commandNonce,
                                 command: playbackCommand,
                                 onOverlayChange: { surfaceOverlayVisible = $0 })
                .ignoresSafeArea()

            if showChannelBar {
                channelCardBar
                    .background(
                        LinearGradient(colors: [Color.clear, Color.black.opacity(0.72)],
                                       startPoint: .top, endPoint: .bottom)
                    )
                    .transition(.move(edge: .bottom).combined(with: .opacity))
            } else {
                // Invisible focus target while immersive: OK reveals the bar,
                // left/right switch channel, up/down reveal the bar. Attached
                // only while the bar is hidden so it never hijacks focus
                // movement inside the bar.
                Button { sendCommand(.menu) } label: {
                    Color.clear
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .focused($focus, equals: .fullscreenSurface)
                .onMoveCommand { direction in
                    let isVod = appState.libraryQueue.count > 1
                    switch direction {
                    case .left:
                        if isVod { sendCommand(.seekBack) } else { stepChannel(-1) }
                    case .right:
                        if isVod { sendCommand(.seekForward) } else { stepChannel(1) }
                    case .up:
                        sendCommand(.info)
                    case .down:
                        if isVod { sendCommand(.strip) } else { revealChannelBar() }
                    @unknown default: revealChannelBar()
                    }
                }
            }

            if !digitBuffer.isEmpty {
                Text(digitBuffer)
                    .font(.system(size: 64, weight: .bold, design: .rounded))
                    .foregroundStyle(.white)
                    .padding(.horizontal, 36)
                    .padding(.vertical, 18)
                    .background(.ultraThinMaterial, in: RoundedRectangle(cornerRadius: 20))
                    .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: .topTrailing)
                    .padding(64)
            }
        }
        .animation(.easeInOut(duration: 0.25), value: showChannelBar)
        .onExitCommand {
            // Layered back: bar visible -> hide bar; bar hidden -> browse
            // with focus restored to the playing channel card.
            if surfaceOverlayVisible {
                sendCommand(.close)
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 80_000_000)
                    focus = .fullscreenSurface
                }
            } else if showChannelBar {
                hideChannelBar()
            } else {
                exitFullscreen()
            }
        }
        .onAppear { scheduleBarHide() }
        .onDisappear { hideBarTask?.cancel() }
    }

    private func sendCommand(_ cmd: BuluskyPlaybackCommand) {
        playbackCommand = cmd
        commandNonce += 1
    }

    private func enterFullscreen() {
        isFullscreen = true
        showChannelBar = true
        restoreFocusToCurrentChannel()
        scheduleBarHide()
    }

    private func exitFullscreen() {
        hideBarTask?.cancel()
        isFullscreen = false
        showChannelBar = true
        restoreFocusToCurrentChannel()
    }

    private func restoreFocusToCurrentChannel() {
        guard let current = appState.selectedChannel else { return }
        let key = ChannelMerger.normalizedKey(current.name)
        // Set after the view switch settles, otherwise the focus engine
        // drops it and focus lands on the tab bar.
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            focus = .channel(key)
        }
    }

    private func revealChannelBar() {
        showChannelBar = true
        restoreFocusToCurrentChannel()
        scheduleBarHide()
    }

    private func hideChannelBar() {
        hideBarTask?.cancel()
        showChannelBar = false
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 80_000_000)
            focus = .fullscreenSurface
        }
    }

    private func scheduleBarHide() {
        hideBarTask?.cancel()
        hideBarTask = Task {
            try? await Task.sleep(nanoseconds: 6_000_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { hideChannelBar() }
        }
    }

    private func stepChannel(_ delta: Int) {
        let groups = appState.filteredGroups
        guard !groups.isEmpty else { return }
        let currentKey = appState.selectedChannel.map { ChannelMerger.normalizedKey($0.name) }
        let index = groups.firstIndex { $0.key == currentKey } ?? 0
        let next = (index + delta + groups.count) % groups.count
        play(groups[next], fullscreen: true)
        revealHudNonce += 1
    }

    private func play(_ group: ChannelGroup, fullscreen: Bool) {
        if let first = group.lines.first {
            appState.playChannel(first)
            if fullscreen {
                if isFullscreen {
                    scheduleBarHide()
                } else {
                    enterFullscreen()
                }
            }
        }
    }

    /// Digit keys jump to a channel number; arrows are left to the focus
    /// engine (no onMoveCommand hijack).
    private func handleKey(_ press: KeyPress) -> KeyPress.Result {
        let characters = press.characters
        guard characters.count == 1, let digit = characters.first, digit.isNumber else {
            return .ignored
        }
        digitBuffer.append(digit)
        revealHudNonce += 1
        if digitBuffer.count >= 3 {
            jumpToDigitChannel()
            return .handled
        }
        digitTask?.cancel()
        digitTask = Task {
            try? await Task.sleep(nanoseconds: 1_200_000_000)
            guard !Task.isCancelled else { return }
            await MainActor.run { jumpToDigitChannel() }
        }
        revealHudNonce += 1
        return .handled
    }

    private func jumpToDigitChannel() {
        defer { digitBuffer = "" }
        guard let number = Int(digitBuffer), number >= 1,
              number <= appState.filteredGroups.count else { return }
        play(appState.filteredGroups[number - 1], fullscreen: true)
    }
}
