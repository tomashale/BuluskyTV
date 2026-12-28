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

    var body: some View {
        TabView {
            TvLiveView()
                .tabItem { Label("直播", systemImage: "play.tv.fill") }
            NavigationStack { VodHubView(store: vodStore) }
                .tabItem { Label("点播", systemImage: "film.stack.fill") }
            NavigationStack {
                BuluskyMyView(state: appState, large: true)
                    .navigationTitle("我的")
            }
            .tabItem { Label("我的", systemImage: "person.crop.circle.fill") }
            NavigationStack { BuluskySettingsView(state: appState) }
                .tabItem { Label("设置", systemImage: "gearshape.fill") }
        }
    }
}

private enum TvFocus: Hashable {
    case category(FixedLiveCategory)
    case channel(String)
}

struct TvLiveView: View {
    @EnvironmentObject var appState: BuluskyAppState
    @FocusState private var focus: TvFocus?
    @State private var isFullscreen = false
    @State private var playPauseNonce = 0
    @State private var revealHudNonce = 0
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
                    Button("全屏播放") { isFullscreen = true }
                        .font(.title3)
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
                Text("暂无频道，请前往“设置”添加订阅，或扫码同步。")
                    .font(.title3)
                    .foregroundStyle(.secondary)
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
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 20) {
                ForEach(FixedLiveCategory.allCases) { category in
                    let selected = appState.selectedFixedCategory == category
                    Button {
                        appState.selectFixedCategory(category)
                    } label: {
                        Label(category.displayName, systemImage: category.systemImage)
                            .font(.title3.weight(.semibold))
                            .padding(.horizontal, 26)
                            .padding(.vertical, 14)
                    }
                    .buttonStyle(.bordered)
                    .tint(selected ? BuluskyTheme.accent : nil)
                    .focused($focus, equals: .category(category))
                }
            }
            .padding(.horizontal, 64)
            .padding(.vertical, 12)
        }
        .focusSection()
    }

    private var channelCardBar: some View {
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
                    }
                    .buttonStyle(.card)
                    .focused($focus, equals: .channel(group.key))
                }
            }
            .padding(.horizontal, 64)
            .padding(.vertical, 16)
        }
        .focusSection()
    }

    // MARK: Fullscreen immersive (exit returns to browse, HUD idle-hides)

    private var fullscreenView: some View {
        ZStack(alignment: .bottom) {
            BuluskyPlayerSurface(state: appState, playPauseNonce: playPauseNonce,
                                 revealHudNonce: revealHudNonce)
                .ignoresSafeArea()
            channelCardBar
                .background(
                    LinearGradient(colors: [Color.clear, Color.black.opacity(0.72)],
                                   startPoint: .top, endPoint: .bottom)
                )
        }
        .onExitCommand {
            // Layered back: fullscreen -> browse (tabs handled by the system).
            isFullscreen = false
            if let current = appState.selectedChannel {
                focus = .channel(ChannelMerger.normalizedKey(current.name))
            }
        }
    }

    private func play(_ group: ChannelGroup, fullscreen: Bool) {
        if let first = group.lines.first {
            appState.playChannel(first)
            if fullscreen { isFullscreen = true }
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
