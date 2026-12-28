import SwiftUI
import BuluskyCore
import BuluskyAppleShared

@main
struct BuluskyTVApp: App {
    @StateObject private var appState = BuluskyAppState()

    var body: some Scene {
        WindowGroup {
            TvRootTabView()
                .environmentObject(appState)
        }
    }
}

struct TvRootTabView: View {
    @EnvironmentObject var appState: BuluskyAppState

    var body: some View {
        TabView {
            TvLiveChannelsView()
                .tabItem { Label("直播", systemImage: "tv") }
            TvSearchView()
                .tabItem { Label("搜索", systemImage: "magnifyingglass") }
            TvImportAndSettingsView()
                .tabItem { Label("订阅与设置", systemImage: "gearshape") }
        }
    }
}

struct TvLiveChannelsView: View {
    @EnvironmentObject var appState: BuluskyAppState
    @State private var pinInput: String = ""
    @State private var unlockMessage: String = ""

    private let columns = [GridItem(.adaptive(minimum: 320, maximum: 420), spacing: 36)]

    var body: some View {
        NavigationStack {
            VStack(alignment: .leading, spacing: 24) {
                ScrollView(.horizontal, showsIndicators: false) {
                    HStack(spacing: 18) {
                        Button("全部频道") { appState.selectAllChannels() }
                            .buttonStyle(.borderedProminent)
                        ForEach(appState.visibleCategories, id: \.self) { category in
                            Button(String(describing: category)) {
                                appState.selectCategory(category)
                            }
                            .buttonStyle(.bordered)
                        }
                    }
                    .padding(.horizontal, 48)
                }

                if let current = appState.selectedChannel {
                    HStack(spacing: 20) {
                        Text("正在播放：\(current.name)")
                            .font(.headline)
                        Spacer()
                        Button("上一台") { appState.stepChannel(offset: -1) }
                        Button("下一台") { appState.stepChannel(offset: 1) }
                        Button("收藏/取消") { appState.toggleFavorite(current) }
                    }
                    .padding(.horizontal, 48)
                }

                if !appState.showAllChannels && appState.isCategoryLocked(appState.selectedCategory) {
                    VStack(alignment: .leading, spacing: 16) {
                        Text("当前分类已锁定，请输入 PIN 解锁")
                            .font(.title3)
                        SecureField("输入 PIN", text: $pinInput)
                        Button("验证解锁") {
                            let ok = appState.verifyUnlock(category: appState.selectedCategory, inputPassword: pinInput)
                            unlockMessage = ok ? "已解锁" : "密码错误"
                            pinInput = ""
                        }
                        if !unlockMessage.isEmpty { Text(unlockMessage).foregroundStyle(.secondary) }
                    }
                    .padding(48)
                } else if appState.filteredChannels.isEmpty {
                    Text("暂无频道，请前往“订阅与设置”导入 M3U 订阅源")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                        .padding(48)
                } else {
                    ScrollView {
                        LazyVGrid(columns: columns, spacing: 32) {
                            ForEach(appState.filteredChannels) { channel in
                                Button {
                                    appState.playChannel(channel)
                                } label: {
                                    VStack(alignment: .leading, spacing: 10) {
                                        Text(channel.name)
                                            .font(.headline)
                                            .lineLimit(1)
                                        Text("点击遥控器确认键播放")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                    .frame(maxWidth: .infinity, alignment: .leading)
                                    .padding(24)
                                }
                                .buttonStyle(.card)
                            }
                        }
                        .padding(.horizontal, 48)
                    }
                }
            }
            .onMoveCommand { dir in
                if dir == .up { appState.stepChannel(offset: -1) }
                else if dir == .down { appState.stepChannel(offset: 1) }
            }
        }
    }
}

struct TvSearchView: View {
    @EnvironmentObject var appState: BuluskyAppState

    var body: some View {
        NavigationStack {
            List(appState.filteredChannels) { channel in
                Button(channel.name) { appState.playChannel(channel) }
            }
            .searchable(text: $appState.searchText, prompt: "搜索频道名称")
            .navigationTitle("频道搜索")
        }
    }
}

struct TvImportAndSettingsView: View {
    @EnvironmentObject var appState: BuluskyAppState
    @State private var m3uUrl: String = ""
    @State private var isLoading: Bool = false
    @State private var statusText: String = ""

    var body: some View {
        Form {
            Section("导入 M3U 订阅链接") {
                TextField("https://example.com/playlist.m3u", text: $m3uUrl)
                Button(isLoading ? "正在拉取..." : "立即导入") {
                    Task { await fetchAndImport() }
                }
                .disabled(isLoading || m3uUrl.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                if !statusText.isEmpty { Text(statusText).foregroundStyle(.secondary) }
            }
            Section("播放状态") {
                Text("当前已加载频道数：\(appState.channels.count)")
                Text("当前画质预设：\(appState.qualityPreset.rawValue)")
            }
        }
    }

    private func fetchAndImport() async {
        let trimmed = m3uUrl.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let url = URL(string: trimmed) else {
            statusText = "无效的 URL"
            return
        }
        isLoading = true
        defer { isLoading = false }
        do {
            let (data, response) = try await URLSession.shared.data(from: url)
            guard let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode), let text = String(data: data, encoding: .utf8) else {
                statusText = "下载失败，请检查链接或网络"
                return
            }
            await MainActor.run {
                appState.importM3uText(text)
                statusText = "导入完成，当前共 \(appState.channels.count) 个频道"
            }
        } catch {
            statusText = "网络异常：\(error.localizedDescription)"
        }
    }
}