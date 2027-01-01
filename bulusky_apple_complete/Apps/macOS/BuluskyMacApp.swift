import AVKit
import BuluskyAppleShared
import BuluskyCore
import SwiftUI
import UniformTypeIdentifiers

@main
struct BuluskyMacApp: App {
    @StateObject private var state = BuluskyAppState()
    @StateObject private var vodStore = VodSourceStore()
    @State private var playPauseNonce = 0

    var body: some Scene {
        WindowGroup("Bulusky") {
            BuluskyRootContainer(state: state) {
                MacWorkspaceView(playPauseNonce: playPauseNonce)
            }
            .environmentObject(state)
            .environmentObject(vodStore)
            .frame(minWidth: 1040, minHeight: 640)
        }
        .commands {
            CommandMenu("播放") {
                Button("播放 / 暂停") { playPauseNonce += 1 }
                    .keyboardShortcut(.space, modifiers: [])
                Button("上一频道") { state.stepChannel(offset: -1) }
                    .keyboardShortcut(.upArrow, modifiers: [])
                Button("下一频道") { state.stepChannel(offset: 1) }
                    .keyboardShortcut(.downArrow, modifiers: [])
            }
        }

        Settings {
            NavigationStack {
                BuluskySettingsView(state: state, formFactor: .desktop)
            }
            .environmentObject(state)
            .environmentObject(vodStore)
            .frame(width: 560, height: 520)
        }
    }
}

private enum MacSection: String, CaseIterable, Identifiable {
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

/// macOS layout: left info column, wide multi-column poster/channel wall,
/// mouse-hover preview card, continuous background with floating glass.
struct MacWorkspaceView: View {
    @EnvironmentObject private var state: BuluskyAppState
    @EnvironmentObject private var vodStore: VodSourceStore
    var playPauseNonce: Int = 0
    @State private var section: MacSection = .live
    @State private var hoveredGroupKey: String?
    @State private var isDropTargeted = false

    // SwiftUI List single selection must be optional; keep the workspace
    // section non-optional so the detail pane never loses its page.
    private var listSelection: Binding<MacSection?> {
        Binding(
            get: { section },
            set: { if let value = $0 { section = value } }
        )
    }

    var body: some View {
        NavigationSplitView {
            List(selection: listSelection) {
                Section {
                    // Letters kept on desktop, inline in the sidebar row:
                    // no tray and no independent top-bar height.
                    BuluskyLogoView(height: 26)
                        .listRowBackground(Color.clear)
                    if let current = state.selectedChannel {
                        VStack(alignment: .leading, spacing: 2) {
                            Text("正在播放").font(.caption).foregroundStyle(.secondary)
                            Text(current.name).font(.callout.weight(.medium)).lineLimit(2)
                        }
                        .listRowBackground(Color.clear)
                    }
                }
                ForEach(MacSection.allCases) { item in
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
                Section("统计") {
                    LabeledContent("频道", value: "\(state.channels.count)")
                    LabeledContent("喜欢", value: "\(state.favoriteKeys.count)")
                }
            }
            .navigationTitle("Bulusky")
            .frame(minWidth: 210)
        } detail: {
            detailContent
                .background(BuluskyAmbientBackground())
        }
        .onDrop(of: [UTType.fileURL], isTargeted: $isDropTargeted) { providers in
            handleFileDrop(providers)
        }
    }

    @ViewBuilder
    private var detailContent: some View {
        switch section {
        case .live:
            liveWall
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

    private var liveWall: some View {
        VStack(spacing: 0) {
            BuluskyPlayerSurface(state: state, playPauseNonce: playPauseNonce)
                .frame(maxWidth: .infinity, minHeight: 300, maxHeight: 420)
                .clipShape(RoundedRectangle(cornerRadius: 16, style: .continuous))
                .padding([.horizontal, .top], 16)
            if state.channels.isEmpty {
                VStack(spacing: 10) {
                    Text("尚未导入直播源").font(.headline)
                    Text("在“设置”中添加订阅，或把 M3U / TXT / JSON 文件拖到窗口中。")
                        .font(.callout)
                        .foregroundStyle(.secondary)
                }
                .frame(maxWidth: .infinity, maxHeight: .infinity)
            } else {
                ScrollView {
                    LazyVGrid(
                        columns: [GridItem(.adaptive(minimum: 168), spacing: 16)],
                        spacing: 16
                    ) {
                        ForEach(state.filteredGroups) { group in
                            channelCard(group)
                        }
                    }
                    .padding(16)
                }
            }
        }
        .searchable(text: $state.searchText, prompt: "搜索频道")
        .navigationTitle(state.selectedFixedCategory.displayName)
    }

    private func channelCard(_ group: ChannelGroup) -> some View {
        let hovered = hoveredGroupKey == group.key
        return Button {
            if let first = group.lines.first { state.playChannel(first) }
        } label: {
            VStack(alignment: .leading, spacing: 8) {
                CachedPosterImage(urlString: group.logoUrl)
                    .frame(height: 84)
                    .frame(maxWidth: .infinity)
                    .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                Text(group.name)
                    .font(.callout.weight(.medium))
                    .lineLimit(1)
                Text(hovered
                     ? (group.lines.count > 1 ? "\(group.lines.count) 条线路 · 点击播放" : "点击播放")
                     : (group.lines.first?.rawGroup ?? "直播"))
                    .font(.caption)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
            .padding(12)
            .buluskyGlassCard(cornerRadius: 16)
            .scaleEffect(hovered ? 1.03 : 1.0)
            .animation(.easeInOut(duration: 0.15), value: hovered)
        }
        .buttonStyle(.plain)
        .onHover { inside in
            hoveredGroupKey = inside ? group.key : nil
        }
        .contextMenu {
            Button("播放") {
                if let first = group.lines.first { state.playChannel(first) }
            }
            if group.lines.count > 1 {
                Menu("切换线路") {
                    ForEach(Array(group.lines.enumerated()), id: \.element.id) { index, line in
                        Button("线路 \(index + 1)") { state.playChannel(line) }
                    }
                }
            }
            Button(state.favoriteKeys.contains(group.lines.first?.channelKey ?? "") ? "取消喜欢" : "喜欢") {
                if let first = group.lines.first { state.toggleFavorite(first) }
            }
        }
    }

    private func handleFileDrop(_ providers: [NSItemProvider]) -> Bool {
        for provider in providers {
            provider.loadItem(forTypeIdentifier: UTType.fileURL.identifier, options: nil) { item, _ in
                guard let data = item as? Data,
                      let url = URL(dataRepresentation: data, relativeTo: nil),
                      let content = try? String(contentsOf: url, encoding: .utf8) else { return }
                Task { @MainActor in
                    state.importAnyText(content)
                }
            }
        }
        return true
    }
}
