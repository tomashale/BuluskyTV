import AVKit
import SwiftUI

public struct VodHubView: View {
    @ObservedObject var store: VodSourceStore

    @State private var selectedSourceId: String?
    @State private var selectedCategoryId: String?
    @State private var searchInput: String = ""
    @State private var submittedQuery: String = ""
    @State private var categories: [VodCategory] = []
    @State private var items: [VodSummary] = []
    @State private var currentPage: Int = 1
    @State private var pageCount: Int = 1
    @State private var isLoading: Bool = false
    @State private var errorMessage: String?
    @State private var reloadNonce: Int = 0
    @State private var showManager: Bool = false
    @State private var activeDetailItem: VodSummary?
    @FocusState private var focusedItemId: String?

    private let columns = [
        GridItem(.adaptive(minimum: 112), spacing: 12)
    ]

    private var activeSource: VodSourceConfig? {
        let enabled = store.enabledSourcesSorted
        if let selectedSourceId, let hit = enabled.first(where: { $0.id == selectedSourceId }) {
            return hit
        }
        return enabled.first
    }

    private var loadTaskKey: String {
        "\(activeSource?.id ?? "none")|\(selectedCategoryId ?? "all")|\(submittedQuery)|\(reloadNonce)"
    }

    public init(store: VodSourceStore) {
        self.store = store
    }

    public var body: some View {
        Group {
            if let source = activeSource {
                ScrollViewReader { proxy in
                ScrollView {
                    VStack(alignment: .leading, spacing: 14) {
                        if store.enabledSourcesSorted.count > 1 {
                            sourceSelectorRow(active: source)
                        }

                        if !categories.isEmpty && submittedQuery.isEmpty {
                            categoryRow
                        }

                        if isLoading && items.isEmpty {
                            ProgressView("正在加载片库…")
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 48)
                        } else if let errorMessage, items.isEmpty {
                            VStack(spacing: 10) {
                                Image(systemName: "wifi.exclamationmark")
                                    .font(.largeTitle)
                                    .foregroundStyle(.secondary)
                                Text(errorMessage)
                                    .font(.callout)
                                    .foregroundStyle(.secondary)
                                    .multilineTextAlignment(.center)
                                Button("重试") { reloadNonce += 1 }
                                    .buttonStyle(.borderedProminent)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(36)
                        } else if items.isEmpty {
                            VStack(spacing: 10) {
                                Image(systemName: "film")
                                    .font(.largeTitle)
                                    .foregroundStyle(.secondary)
                                Text(submittedQuery.isEmpty ? "当前分类暂无内容" : "未搜索到相关影片")
                                    .font(.callout)
                                    .foregroundStyle(.secondary)
                            }
                            .frame(maxWidth: .infinity)
                            .padding(36)
                        } else {
                            LazyVGrid(columns: columns, spacing: 14) {
                                ForEach(items) { item in
                                    Button {
                                        activeDetailItem = item
                                    } label: {
                                        VodPosterTile(item: item)
                                    }
                                    .buttonStyle(.plain)
                                    .focused($focusedItemId, equals: item.id)
                                    .id(item.id)
                                }
                            }
                            .padding(.horizontal)
                            .buluskyFocusSection()
                            .defaultFocus($focusedItemId, items.first?.id)

                            if currentPage < pageCount {
                                Button {
                                    Task { await loadMore(source: source) }
                                } label: {
                                    if isLoading {
                                        ProgressView()
                                    } else {
                                        Text("加载更多（\(currentPage)/\(pageCount)）")
                                            .font(.callout.weight(.medium))
                                    }
                                }
                                .buttonStyle(.bordered)
                                .frame(maxWidth: .infinity)
                                .padding(.vertical, 12)
                                .disabled(isLoading)
                            }
                        }
                    }
                    .padding(.vertical, 12)
                }
                .onChange(of: focusedItemId) { _, newValue in
                    if let newValue {
                        withAnimation { proxy.scrollTo(newValue, anchor: .center) }
                    }
                }
                .onChange(of: items.map(\.id)) { _, ids in
                    if let focusedItemId, !ids.contains(focusedItemId),
                       let first = ids.first {
                        self.focusedItemId = first
                    }
                }
                }
                .background(BuluskyAmbientBackground())
                .searchable(text: $searchInput, prompt: "搜索影片")
                .onSubmit(of: .search) {
                    submittedQuery = searchInput.trimmingCharacters(in: .whitespacesAndNewlines)
                }
                .onChange(of: searchInput) { newVal in
                    if newVal.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty && !submittedQuery.isEmpty {
                        submittedQuery = ""
                    }
                }
                .task(id: loadTaskKey) {
                    await loadFirstPage(source: source)
                }
            } else {
                emptySourceState
            }
        }
        .navigationTitle("点播源库")
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button {
                    showManager = true
                } label: {
                    Label("点播源", systemImage: "slider.horizontal.3")
                }
            }
        }
        .sheet(isPresented: $showManager) {
            NavigationStack {
                VodSourceManagerView(store: store)
                    .toolbar {
                        ToolbarItem(placement: .cancellationAction) {
                            Button("完成") { showManager = false }
                        }
                    }
            }
            #if os(macOS)
            .frame(minWidth: 520, minHeight: 460)
            #endif
        }
        .sheet(item: $activeDetailItem) { item in
            if let source = store.sources.first(where: { $0.id == item.sourceId }) ?? activeSource {
                NavigationStack {
                    VodDetailSheet(source: source, summary: item)
                }
                #if os(macOS)
                .frame(minWidth: 640, minHeight: 520)
                #endif
            }
        }
    }

    private var emptySourceState: some View {
        VStack(spacing: 14) {
            Image(systemName: "film.stack")
                .font(.system(size: 44, weight: .light))
                .foregroundStyle(.secondary)
            Text("尚未添加点播源")
                .font(.headline)
            Text("支持标准 MacCMS V10 JSON 接口或同构 JSON 清单链接，添加后即可搜索、选集和播放。")
                .font(.caption)
                .foregroundStyle(.secondary)
                .multilineTextAlignment(.center)
                .padding(.horizontal, 28)
            Button {
                showManager = true
            } label: {
                Label("添加点播源", systemImage: "plus.circle.fill")
                    .padding(.horizontal, 12)
            }
            .buttonStyle(.borderedProminent)
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .background(BuluskyAmbientBackground())
    }

    private func sourceSelectorRow(active: VodSourceConfig) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                ForEach(store.enabledSourcesSorted) { src in
                    Button {
                        selectedSourceId = src.id
                        selectedCategoryId = nil
                        categories = []
                    } label: {
                        Text(src.name)
                            .font(.caption.weight(.medium))
                            .modifier(BuluskyBareChip(
                                selected: src.id == active.id, horizontal: 12, vertical: 6
                            ))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
        }
        .buluskyFocusSection()
    }

    private var categoryRow: some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Button {
                    selectedCategoryId = nil
                } label: {
                    Text("全部")
                        .font(.caption.weight(.medium))
                        .modifier(BuluskyBareChip(
                            selected: selectedCategoryId == nil, horizontal: 12, vertical: 6
                        ))
                }
                .buttonStyle(.plain)

                ForEach(categories) { cat in
                    Button {
                        selectedCategoryId = cat.id
                    } label: {
                        Text(cat.name)
                            .font(.caption.weight(.medium))
                            .modifier(BuluskyBareChip(
                                selected: selectedCategoryId == cat.id, horizontal: 12, vertical: 6
                            ))
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding(.horizontal)
            .padding(.vertical, 8)
        }
        .buluskyFocusSection()
    }

    private func loadFirstPage(source: VodSourceConfig) async {
        isLoading = true
        errorMessage = nil
        do {
            let res = try await MacCmsVodClient.fetchPage(
                source: source,
                categoryId: selectedCategoryId,
                keyword: submittedQuery.isEmpty ? nil : submittedQuery,
                page: 1
            )
            if !res.categories.isEmpty && categories.isEmpty {
                categories = res.categories
            }
            items = Self.dedupeItems(res.items)
            currentPage = res.page
            pageCount = res.pageCount
        } catch {
            if !(error is CancellationError) {
                errorMessage = BuluskyChineseError.message(for: error)
            }
        }
        isLoading = false
    }

    /// True duplicates only: same source + same remote id / poster address.
    private static func dedupeItems(_ input: [VodSummary]) -> [VodSummary] {
        var seen = Set<String>()
        return input.filter { item in
            seen.insert("\(item.sourceId):\(item.remoteId)").inserted
        }
    }

    private func loadMore(source: VodSourceConfig) async {
        guard !isLoading, currentPage < pageCount else { return }
        isLoading = true
        do {
            let next = try await MacCmsVodClient.fetchPage(
                source: source,
                categoryId: selectedCategoryId,
                keyword: submittedQuery.isEmpty ? nil : submittedQuery,
                page: currentPage + 1
            )
            let existing = Set(items.map(\.id))
            items.append(contentsOf: Self.dedupeItems(next.items).filter { !existing.contains($0.id) })
            currentPage = next.page
            pageCount = next.pageCount
        } catch {
            errorMessage = BuluskyChineseError.message(for: error)
        }
        isLoading = false
    }
}

private struct VodPosterTile: View {
    let item: VodSummary
    @Environment(\.isFocused) private var isFocused

    var body: some View {
        VStack(alignment: .leading, spacing: 6) {
            ZStack(alignment: .topTrailing) {
                RoundedRectangle(cornerRadius: 10, style: .continuous)
                    .fill(BuluskyTheme.card)
                    .aspectRatio(2.0 / 3.0, contentMode: .fit)

                if let urlStr = item.posterUrl, let url = URL(string: urlStr) {
                    AsyncImage(url: url) { phase in
                        switch phase {
                        case .success(let image):
                            image.resizable().scaledToFill()
                        default:
                            Image(systemName: "film")
                                .font(.title3)
                                .foregroundStyle(.secondary)
                                .frame(maxWidth: .infinity, maxHeight: .infinity)
                        }
                    }
                    .frame(maxWidth: .infinity, maxHeight: .infinity)
                    .aspectRatio(2.0 / 3.0, contentMode: .fit)
                    .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                } else {
                    Image(systemName: "film")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }

                if let rating = item.rating, rating > 0 {
                    Text(String(format: "%.1f", rating))
                        .font(.caption2.bold().monospacedDigit())
                        .foregroundStyle(.white)
                        .padding(.horizontal, 6)
                        .padding(.vertical, 2)
                        .background(Color.black.opacity(0.72))
                        .clipShape(RoundedRectangle(cornerRadius: 5, style: .continuous))
                        .padding(6)
                }
            }
            .clipped()

            Text(BuluskyTitleFilter.displayTitle(item.title, category: item.category))
                .font(.caption.weight(.medium))
                .foregroundStyle(.primary)
                .lineLimit(1)

            if let sub = item.remarks ?? (item.year.map { "\($0)" }) {
                Text(sub)
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                    .lineLimit(1)
            }
        }
        // Focus: scale + brighten + tint, no shadow, no border.
        .buluskyTvFocus(cornerRadius: 12)
        .animation(.easeInOut(duration: 0.18), value: isFocused)
    }
}

private struct VodPlayTarget: Identifiable {
    let id = UUID()
    let lineIndex: Int
    let episodeIndex: Int
}

public struct VodDetailSheet: View {
    public let source: VodSourceConfig
    public let summary: VodSummary
    @Environment(\.dismiss) private var dismiss

    @State private var detail: VodDetail?
    @State private var isLoading = true
    @State private var errorMessage: String?
    @State private var selectedLineIndex = 0
    @State private var playTarget: VodPlayTarget?
    @FocusState private var episodeFocus: Int?

    private let epColumns = [
        GridItem(.adaptive(minimum: 82), spacing: 8)
    ]

    public init(source: VodSourceConfig, summary: VodSummary) {
        self.source = source
        self.summary = summary
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                HStack(alignment: .top, spacing: 14) {
                    if let urlStr = summary.posterUrl, let url = URL(string: urlStr) {
                        AsyncImage(url: url) { img in
                            img.resizable().scaledToFill()
                        } placeholder: {
                            BuluskyTheme.card
                        }
                        .frame(width: 96, height: 144)
                        .clipShape(RoundedRectangle(cornerRadius: 10, style: .continuous))
                    }
                    VStack(alignment: .leading, spacing: 6) {
                        Text(summary.title)
                            .font(.title3.bold())
                        HStack(spacing: 6) {
                            if let year = summary.year { Text("\(year)") }
                            if let area = summary.area { Text(area) }
                            if let cat = summary.category.isEmpty ? nil : summary.category { Text(cat) }
                        }
                        .font(.caption)
                        .foregroundStyle(.secondary)

                        if let remarks = summary.remarks {
                            Text(remarks)
                                .font(.caption2.weight(.medium))
                                .padding(.horizontal, 8)
                                .padding(.vertical, 3)
                                .background(BuluskyTheme.accent.opacity(0.22))
                                .foregroundStyle(BuluskyTheme.accent)
                                .clipShape(Capsule())
                        }
                        if let rating = summary.rating, rating > 0 {
                            Text(String(format: "评分 %.1f", rating))
                                .font(.caption.weight(.semibold))
                                .foregroundStyle(BuluskyTheme.dolbyGold)
                        }
                    }
                }

                if isLoading {
                    ProgressView("正在加载选集…")
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 24)
                } else if let errorMessage {
                    Text(errorMessage)
                        .font(.callout)
                        .foregroundStyle(BuluskyTheme.warningOrange)
                } else if let detail {
                    if !detail.description.isEmpty {
                        Text(detail.description)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .lineLimit(5)
                    }

                    if !detail.lines.isEmpty {
                        if detail.lines.count > 1 {
                            ScrollView(.horizontal, showsIndicators: false) {
                                HStack(spacing: 8) {
                                    ForEach(Array(detail.lines.enumerated()), id: \.offset) { idx, line in
                                        Button {
                                            selectedLineIndex = idx
                                        } label: {
                                            Text(line.name)
                                                .font(.caption.weight(.medium))
                                                .padding(.horizontal, 12)
                                                .padding(.vertical, 6)
                                                .buluskyTvFocus(cornerRadius: 14)
                                                .background(selectedLineIndex == idx ? BuluskyTheme.accent : BuluskyTheme.card)
                                                .foregroundStyle(.white)
                                                .clipShape(Capsule())
                                        }
                                        .buttonStyle(.plain)
                                    }
                                }
                            }
                            .buluskyFocusSection()
                        }

                        let safeIdx = min(selectedLineIndex, detail.lines.count - 1)
                        let line = detail.lines[safeIdx]
                        Text("选集（\(line.episodes.count)）")
                            .font(.headline)

                        LazyVGrid(columns: epColumns, spacing: 8) {
                            ForEach(Array(line.episodes.enumerated()), id: \.offset) { epIdx, ep in
                                Button {
                                    playTarget = VodPlayTarget(lineIndex: safeIdx, episodeIndex: epIdx)
                                } label: {
                                    Text(ep.name)
                                        .font(.caption.weight(.medium))
                                        .lineLimit(1)
                                        .frame(maxWidth: .infinity)
                                        .padding(.vertical, 9)
                                        .padding(.horizontal, 6)
                                        .buluskyTvFocus(cornerRadius: 8)
                                        .background(BuluskyTheme.card)
                                        .foregroundStyle(.primary)
                                        .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
                                }
                                .buttonStyle(.plain)
                                .focused($episodeFocus, equals: epIdx)
                            }
                        }
                        .buluskyFocusSection()
                    } else {
                        Text("暂无可用播放线路")
                            .font(.callout)
                            .foregroundStyle(.secondary)
                    }
                }
            }
            .padding()
        }
        .background(BuluskyTheme.surface)
        .navigationTitle("影片详情")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("关闭") { dismiss() }
            }
        }
        .task(id: summary.id) {
            isLoading = true
            errorMessage = nil
            do {
                detail = try await MacCmsVodClient.fetchDetail(source: source, remoteId: summary.remoteId)
                selectedLineIndex = 0
                #if os(tvOS)
                Task { @MainActor in
                    try? await Task.sleep(nanoseconds: 200_000_000)
                    if episodeFocus == nil { episodeFocus = 0 }
                }
                #endif
            } catch {
                errorMessage = BuluskyChineseError.message(for: error)
            }
            isLoading = false
        }
        .sheet(item: $playTarget) { target in
            if let detail {
                NavigationStack {
                    VodPlayerSheet(detail: detail, lineIndex: target.lineIndex, episodeIndex: target.episodeIndex, source: source)
                }
                #if os(macOS)
                .frame(minWidth: 760, minHeight: 500)
                #endif
            }
        }
    }
}

public struct VodPlayerSheet: View {
    public let detail: VodDetail
    public let lineIndex: Int
    public let source: VodSourceConfig

    @Environment(\.dismiss) private var dismiss
    @State private var currentIndex: Int
    @State private var player: AVPlayer?
    @State private var autoPlayNext = true
    @State private var errorMessage: String?

    private var episodes: [VodEpisode] {
        guard lineIndex < detail.lines.count else { return [] }
        return detail.lines[lineIndex].episodes
    }

    private var currentEpisode: VodEpisode? {
        guard currentIndex >= 0 && currentIndex < episodes.count else { return nil }
        return episodes[currentIndex]
    }

    public init(detail: VodDetail, lineIndex: Int, episodeIndex: Int, source: VodSourceConfig) {
        self.detail = detail
        self.lineIndex = lineIndex
        self.source = source
        _currentIndex = State(initialValue: episodeIndex)
    }

    public var body: some View {
        VStack(spacing: 0) {
            ZStack {
                Color.black
                if let player {
                    VideoPlayer(player: player)
                        .buluskyTvFocusable(false)
                }
                if let errorMessage {
                    Text(errorMessage)
                        .font(.callout)
                        .foregroundStyle(.white)
                        .padding(14)
                        .background(Color.black.opacity(0.8))
                        .clipShape(RoundedRectangle(cornerRadius: 10))
                }
            }
            .frame(maxWidth: .infinity, maxHeight: .infinity)

            HStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(detail.summary.title)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                    if let ep = currentEpisode {
                        Text(ep.name)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                }
                Spacer()
                Toggle("自动下一集", isOn: $autoPlayNext)
                    .font(.caption)
                    .fixedSize()
                Button {
                    if currentIndex > 0 { currentIndex -= 1 }
                } label: {
                    Image(systemName: "backward.end.fill")
                }
                .disabled(currentIndex <= 0)
                Button {
                    if currentIndex + 1 < episodes.count { currentIndex += 1 }
                } label: {
                    Image(systemName: "forward.end.fill")
                }
                .disabled(currentIndex + 1 >= episodes.count)
            }
            .padding()
            .background(BuluskyTheme.card)
        }
        .background(Color.black)
        .navigationTitle(currentEpisode?.name ?? detail.summary.title)
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("退出播放") { dismiss() }
            }
        }
        .task(id: currentIndex) {
            startCurrentEpisode()
        }
        .onReceive(NotificationCenter.default.publisher(for: .AVPlayerItemDidPlayToEndTime)) { note in
            guard autoPlayNext,
                  let endedItem = note.object as? AVPlayerItem,
                  endedItem === player?.currentItem,
                  currentIndex + 1 < episodes.count else { return }
            currentIndex += 1
        }
        .onDisappear {
            player?.pause()
            player = nil
        }
        .onPlayPauseCommand {
            guard let player else { return }
            if player.rate == 0 { player.play() } else { player.pause() }
        }
    }

    private func startCurrentEpisode() {
        errorMessage = nil
        player?.pause()
        guard let ep = currentEpisode else {
            errorMessage = "未找到剧集地址"
            return
        }
        let stream = MacCmsVodClient.resolveStream(for: ep, source: source)
        guard !stream.needsWebSniff, let url = URL(string: stream.url) else {
            errorMessage = "该选集不是直连媒体流，当前版本暂不支持网页嗅探。"
            player = nil
            return
        }
        let item: AVPlayerItem
        if stream.headers.isEmpty {
            item = AVPlayerItem(url: url)
        } else {
            let asset = AVURLAsset(url: url, options: ["AVURLAssetHTTPHeaderFieldsKey": stream.headers])
            item = AVPlayerItem(asset: asset)
        }
        let newPlayer = AVPlayer(playerItem: item)
        player = newPlayer
        newPlayer.play()
    }
}

public struct VodSourceManagerView: View {
    @ObservedObject var store: VodSourceStore

    @State private var newName: String = ""
    @State private var newEndpoint: String = ""
    @State private var manifestInput: String = ""
    @State private var feedback: String?
    @State private var isImporting = false

    public init(store: VodSourceStore) {
        self.store = store
    }

    public var body: some View {
        List {
            Section("已添加点播源（\(store.enabledSourcesSorted.count)/\(store.sources.count) 启用）") {
                if store.sources.isEmpty {
                    Text("暂无点播源，请在下方手动添加或导入 JSON 清单。")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                } else {
                    ForEach(store.sources.sorted { $0.priority > $1.priority }) { src in
                        HStack(spacing: 10) {
                            VStack(alignment: .leading, spacing: 3) {
                                Text(src.name)
                                    .font(.body.weight(.medium))
                                Text(src.endpoint)
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                    .lineLimit(1)
                            }
                            Spacer()
                            Button {
                                store.toggleSource(id: src.id)
                            } label: {
                                Text(src.enabled ? "使用中" : "停用")
                                    .font(.caption.weight(.semibold))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .buluskyTvFocus(cornerRadius: 12)
                                    .background(src.enabled ? BuluskyTheme.accent : Color.secondary.opacity(0.25))
                                    .foregroundStyle(.white)
                                    .clipShape(Capsule())
                            }
                            .buttonStyle(.plain)

                            Button(role: .destructive) {
                                store.removeSource(id: src.id)
                            } label: {
                                Image(systemName: "trash")
                                    .foregroundStyle(.secondary)
                                    .padding(8)
                                    .buluskyTvFocus(cornerRadius: 10)
                            }
                            .buttonStyle(.plain)
                        }
                        .padding(.vertical, 2)
                    }
                }
            }

            Section("新增 MacCMS JSON 点播源") {
                TextField("源名称（例如：我的影视库）", text: $newName)
                TextField("API 地址（.../api.php/provide/vod/）", text: $newEndpoint)
                    #if os(iOS)
                    .keyboardType(.URL)
                    .textInputAutocapitalization(.never)
                    #endif
                    .autocorrectionDisabled(true)
                Button("添加并启用") {
                    let (_, msg) = store.addSource(name: newName, endpoint: newEndpoint)
                    feedback = msg
                    if msg.hasPrefix("已添加") {
                        newName = ""
                        newEndpoint = ""
                    }
                }
                .disabled(newName.trimmingCharacters(in: .whitespaces).isEmpty || newEndpoint.trimmingCharacters(in: .whitespaces).isEmpty)
            }

            Section("导入 JSON 清单（兼容 play-sources.json）") {
                #if os(tvOS)
                TextField("粘贴 JSON 清单", text: $manifestInput, axis: .vertical)
                    .font(.caption.monospaced())
                    .lineLimit(4...8)
                    .frame(minHeight: 84)
                #else
                TextEditor(text: $manifestInput)
                    .font(.caption.monospaced())
                    .frame(minHeight: 84)
                #endif
                Button {
                    isImporting = true
                    Task {
                        let (_, msg) = await store.importManifestInput(manifestInput)
                        feedback = msg
                        isImporting = false
                    }
                } label: {
                    if isImporting {
                        ProgressView()
                    } else {
                        Text("解析并导入清单")
                    }
                }
                .disabled(isImporting || manifestInput.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)

                if let feedback {
                    Text(feedback)
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
        }
        .navigationTitle("点播源管理")
        #if os(iOS)
        .navigationBarTitleDisplayMode(.inline)
        #endif
    }
}