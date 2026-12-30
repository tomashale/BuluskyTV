import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI

#if os(iOS)
struct AirPlayButton: UIViewRepresentable {
    func makeUIView(context: Context) -> AVRoutePickerView {
        let picker = AVRoutePickerView()
        picker.activeTintColor = .systemBlue
        picker.tintColor = .white
        return picker
    }
    func updateUIView(_ uiView: AVRoutePickerView, context: Context) {}
}
#endif

@main
struct BuluskyIOSApp: App {
    @StateObject private var state = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup {
            BuluskyRootContainer(state: state) {
                IOSRootView()
            }
            .environmentObject(state)
            .environmentObject(vodStore)
        }
    }
}

/// iPhone layout: portrait single column + bottom navigation; landscape
/// immersive fullscreen player; Duo / wide-fold expanded two columns.
/// All state lives in BuluskyAppState, so rotation/fold switches lose nothing.
struct IOSRootView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    @State private var selectedTab = 0

    var body: some View {
        GeometryReader { geo in
            let isLandscape = geo.size.width > geo.size.height
            let isWideFold = BuluskyAdaptiveSpec.isDuoOrWideFold(size: geo.size) && !isLandscape

            if isLandscape && state.selectedChannel != nil && selectedTab == 0 {
                IOSImmersiveLiveView()
            } else {
                // Five confirmed tabs: 直播 / 影视库 / 收藏 / 搜索 / 设置.
                // Search appears exactly once (its own tab, no top search box).
                TabView(selection: $selectedTab) {
                    IOSLiveTab(isWideFold: isWideFold)
                        .tabItem { Label("直播", systemImage: "play.tv.fill") }
                        .tag(0)

                    NavigationStack {
                        BuluskyLibraryView(state: state, formFactor: .phone)
                    }
                    .tabItem { Label("影视库", systemImage: "film.stack.fill") }
                    .tag(1)

                    NavigationStack {
                        BuluskyFavoritesView(state: state, formFactor: .phone)
                    }
                    .tabItem { Label("收藏", systemImage: "star.fill") }
                    .tag(2)

                    NavigationStack {
                        BuluskySearchView(state: state, formFactor: .phone)
                    }
                    .tabItem { Label("搜索", systemImage: "magnifyingglass") }
                    .tag(3)

                    NavigationStack {
                        BuluskySettingsView(state: state, formFactor: .phone)
                    }
                    .tabItem { Label("设置", systemImage: "gearshape.fill") }
                    .tag(4)
                }
                .tint(BuluskyTheme.accent)
            }
        }
    }
}

/// Landscape immersive: fullscreen player, tap reveals HUD (auto-hides),
/// bottom channel cards for quick switching.
private struct IOSImmersiveLiveView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @State private var showCards = true

    var body: some View {
        ZStack(alignment: .bottom) {
            BuluskyPlayerSurface(state: state)
                .ignoresSafeArea()
            if showCards {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 10) {
                        ForEach(state.filteredGroups) { group in
                            Button {
                                if let first = group.lines.first { state.playChannel(first) }
                            } label: {
                                Text(group.name)
                                    .font(.caption.weight(.medium))
                                    .lineLimit(1)
                                    .padding(.horizontal, 12)
                                    .padding(.vertical, 8)
                                    .buluskyGlassCard(cornerRadius: 14)
                            }
                            .buttonStyle(.plain)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 10)
                }
                .transition(.opacity)
            }
        }
        .onTapGesture {
            withAnimation(.easeInOut(duration: 0.2)) { showCards.toggle() }
        }
    }
}

private struct IOSLiveTab: View {
    @EnvironmentObject private var state: BuluskyAppState
    var isWideFold: Bool
    @State private var showImport = false

    var body: some View {
        NavigationStack {
            ZStack(alignment: .topLeading) {
            VStack(spacing: 0) {
                if isWideFold {
                    HStack(spacing: 0) {
                        channelList
                            .frame(maxWidth: .infinity)
                        playerPane
                            .frame(maxWidth: .infinity)
                    }
                } else {
                    playerPane
                        .frame(height: 220)
                    channelList
                }
            }
            // Phone top bar removed entirely: icon only, floating top-left,
            // no letters, no tray. Hidden while a channel is playing.
            if state.selectedChannel == nil {
                BuluskyFloatingIcon()
            }
            }
            .background(BuluskyAmbientBackground())
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { showImport = true } label: {
                        Image(systemName: "plus.circle")
                    }
                    .accessibilityLabel("导入订阅")
                }
            }
            .sheet(isPresented: $showImport) {
                NavigationStack {
                    SubscriptionManagerView(state: state)
                        .toolbar {
                            ToolbarItem(placement: .cancellationAction) {
                                Button("关闭") { showImport = false }
                            }
                        }
                }
            }
        }
    }

    private var playerPane: some View {
        ZStack(alignment: .topTrailing) {
            BuluskyPlayerSurface(state: state)
                .background(Color.black)
            #if os(iOS)
            AirPlayButton()
                .frame(width: 34, height: 34)
                .padding(10)
            #endif
        }
    }

    private var channelList: some View {
        VStack(spacing: 0) {
            FixedCategoryRow(state: state)
            if state.channels.isEmpty {
                VStack(spacing: 14) {
                    Image(systemName: "tv.and.mediabox")
                        .font(.system(size: 42, weight: .light))
                        .foregroundStyle(.secondary)
                    Text("尚未导入直播源").font(.headline)
                    Text("支持 M3U / TXT / JSON / Xtream 订阅，或在设置中扫码同步。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                    Button { showImport = true } label: {
                        Label("导入订阅", systemImage: "plus.circle.fill")
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding(28)
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else if state.filteredGroups.isEmpty {
                Text(state.searchText.isEmpty ? "该分类暂无频道" : "未搜索到相关频道")
                    .foregroundStyle(.secondary)
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVStack(spacing: 8) {
                        ForEach(state.filteredGroups) { group in
                            ChannelGroupRow(state: state, group: group)
                                .padding(10)
                                .buluskyGlassCard(cornerRadius: 16)
                        }
                    }
                    .padding(.horizontal, 14)
                    .padding(.vertical, 8)
                }
            }
        }
        .searchable(text: $state.searchText, prompt: "搜索频道")
    }
}
