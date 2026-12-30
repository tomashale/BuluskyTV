import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI

@main
struct BuluskyIPadApp: App {
    @StateObject private var state = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()

    var body: some Scene {
        WindowGroup {
            BuluskyRootContainer(state: state) {
                IPadWorkspaceView()
            }
            .environmentObject(state)
            .environmentObject(vodStore)
        }
    }
}

private enum IPadSection: String, CaseIterable, Identifiable {
    case live = "直播"
    case library = "影视库"
    case favorites = "收藏"
    case search = "搜索"
    case settings = "设置"
    var id: String { rawValue }
    var systemImage: String {
        switch self {
        case .live: return "play.tv.fill"
        case .library: return "film.stack.fill"
        case .favorites: return "star.fill"
        case .search: return "magnifyingglass"
        case .settings: return "gearshape.fill"
        }
    }
}

/// iPad / fold-expanded: left list, right detail. Compact width (folded /
/// Split View narrow): single column. Selection and playback state live in
/// BuluskyAppState, so switching layouts loses nothing.
struct IPadWorkspaceView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    @Environment(\.horizontalSizeClass) private var sizeClass
    @State private var section: IPadSection = .live
    @State private var columnVisibility: NavigationSplitViewVisibility = .all

    // iOS List selection must be optional; keep the workspace section
    // non-optional so layout switching never loses the current page.
    private var listSelection: Binding<IPadSection?> {
        Binding(
            get: { section },
            set: { if let value = $0 { section = value } }
        )
    }

    var body: some View {
        if sizeClass == .compact {
            compactLayout
        } else {
            splitLayout
        }
    }

    private var splitLayout: some View {
        NavigationSplitView(columnVisibility: $columnVisibility) {
            List(selection: listSelection) {
                Section {
                    // Letters kept on desktop/tablet, inline in the sidebar
                    // row: no tray and no independent top-bar height.
                    BuluskyLogoView(height: 26)
                        .listRowBackground(Color.clear)
                }
                ForEach(IPadSection.allCases) { item in
                    Label(item.rawValue, systemImage: item.systemImage)
                        .tag(item)
                }
                if section == .live {
                    Section("直播分类") {
                        ForEach(FixedLiveCategory.allCases) { category in
                            Button {
                                state.selectFixedCategory(category)
                            } label: {
                                HStack {
                                    Label(category.displayName, systemImage: category.systemImage)
                                    Spacer()
                                    if state.selectedFixedCategory == category {
                                        Image(systemName: "checkmark")
                                            .foregroundStyle(BuluskyTheme.accent)
                                    }
                                }
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .navigationTitle("Bulusky")
        } content: {
            contentColumn
        } detail: {
            detailColumn
        }
    }

    @ViewBuilder
    private var contentColumn: some View {
        switch section {
        case .live:
            channelList
                .navigationTitle(state.selectedFixedCategory.displayName)
                .searchable(text: $state.searchText, prompt: "搜索频道")
        case .library:
            NavigationStack {
                BuluskyLibraryView(state: state, formFactor: .desktop)
            }
        case .favorites:
            NavigationStack {
                BuluskyFavoritesView(state: state, formFactor: .desktop)
            }
        case .search:
            NavigationStack {
                BuluskySearchView(state: state, formFactor: .desktop)
            }
        case .settings:
            NavigationStack {
                BuluskySettingsView(state: state, formFactor: .desktop)
            }
        }
    }

    private var detailColumn: some View {
        VStack(alignment: .leading, spacing: 14) {
            BuluskyPlayerSurface(state: state)
                .frame(maxWidth: .infinity, minHeight: 340)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
            HStack(spacing: 12) {
                Text(state.selectedChannel?.name ?? "请选择频道播放")
                    .font(.title3.bold())
                    .lineLimit(1)
                Spacer()
                Button { state.stepChannel(offset: -1) } label: {
                    Label("上一台", systemImage: "chevron.up")
                }
                .buttonStyle(.bordered)
                Button { state.stepChannel(offset: 1) } label: {
                    Label("下一台", systemImage: "chevron.down")
                }
                .buttonStyle(.bordered)
            }
            Spacer()
        }
        .padding()
        .background(BuluskyAmbientBackground())
        .navigationTitle("播放")
        .navigationBarTitleDisplayMode(.inline)
    }

    private var channelList: some View {
        Group {
            if state.channels.isEmpty {
                VStack(spacing: 12) {
                    Text("尚未导入直播源").font(.headline)
                    Text("在“设置”中添加 M3U / TXT / JSON / Xtream 订阅，或扫码同步。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .multilineTextAlignment(.center)
                }
                .padding(28)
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
                    .padding(12)
                }
            }
        }
        .background(BuluskyAmbientBackground())
    }

    private var compactLayout: some View {
        TabView(selection: $section) {
            NavigationStack {
                VStack(spacing: 0) {
                    BuluskyPlayerSurface(state: state)
                        .frame(height: 220)
                        .background(Color.black)
                    FixedCategoryRow(state: state)
                    channelList
                }
                .background(BuluskyAmbientBackground())
                .searchable(text: $state.searchText, prompt: "搜索频道")
            }
            .tabItem { Label("直播", systemImage: "play.tv.fill") }
            .tag(IPadSection.live)

            NavigationStack {
                BuluskyLibraryView(state: state, formFactor: .desktop)
            }
            .tabItem { Label("影视库", systemImage: "film.stack.fill") }
            .tag(IPadSection.library)

            NavigationStack {
                BuluskyFavoritesView(state: state, formFactor: .desktop)
            }
            .tabItem { Label("收藏", systemImage: "star.fill") }
            .tag(IPadSection.favorites)

            NavigationStack {
                BuluskySearchView(state: state, formFactor: .desktop)
            }
            .tabItem { Label("搜索", systemImage: "magnifyingglass") }
            .tag(IPadSection.search)

            NavigationStack {
                BuluskySettingsView(state: state, formFactor: .desktop)
            }
            .tabItem { Label("设置", systemImage: "gearshape.fill") }
            .tag(IPadSection.settings)
        }
    }
}
