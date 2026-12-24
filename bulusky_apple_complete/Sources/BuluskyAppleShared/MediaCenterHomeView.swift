import Foundation
import SwiftUI

public enum MediaContentCategory: String, CaseIterable, Identifiable {
    case all = "全部"
    case series = "电视剧"
    case movie = "电影"
    case anime = "动漫"
    case variety = "综艺"
    case doc = "纪录片"
    public var id: String { rawValue }
}

public enum MediaSortOption: String, CaseIterable, Identifiable {
    case latestUpdated = "最新更新"
    case latestRelease = "最新上映"
    case ratingHigh = "影片评分"
    case nameAsc = "名称 A-Z"
    public var id: String { rawValue }
}

public struct MediaEntry: Identifiable, Equatable {
    public let id: String
    public var title: String
    public var streamUrl: String
    public var posterUrl: String?
    public var category: MediaContentCategory
    public var genre: String
    public var region: String
    public var year: Int
    public var releaseDate: String
    public var rating: Double
    public var totalSeasons: Int
    public var isSeries: Bool

    public init(
        id: String = UUID().uuidString,
        title: String,
        streamUrl: String,
        posterUrl: String? = nil,
        category: MediaContentCategory = .movie,
        genre: String = "剧情",
        region: String = "中国大陆",
        year: Int = 2026,
        releaseDate: String = "",
        rating: Double = 0.0,
        totalSeasons: Int = 1,
        isSeries: Bool = false
    ) {
        self.id = id
        self.title = title
        self.streamUrl = streamUrl
        self.posterUrl = posterUrl
        self.category = category
        self.genre = genre
        self.region = region
        self.year = year
        self.releaseDate = releaseDate
        self.rating = rating
        self.totalSeasons = totalSeasons
        self.isSeries = isSeries
    }
}

public struct ContinueWatchingEntry: Identifiable, Equatable {
    public let id: String
    public var title: String
    public var subtitle: String
    public var streamUrl: String
    public var backdropUrl: String?
    public var progressText: String
    public var progressRatio: Double

    public init(
        id: String = UUID().uuidString,
        title: String,
        subtitle: String = "",
        streamUrl: String,
        backdropUrl: String? = nil,
        progressText: String = "00:00/00:00",
        progressRatio: Double = 0.0
    ) {
        self.id = id
        self.title = title
        self.subtitle = subtitle
        self.streamUrl = streamUrl
        self.backdropUrl = backdropUrl
        self.progressText = progressText
        self.progressRatio = min(max(progressRatio, 0), 1)
    }
}

public enum MediaFilterOptions {
    public static let genres = ["全部", "剧情", "喜剧", "动作", "爱情", "惊悚", "犯罪", "悬疑"]
    public static let regions = ["全部", "中国大陆", "中国香港", "中国台湾", "新加坡", "欧美"]
    public static let years = ["全部", "2020年代", "2026", "2025", "2024", "2023"]
}

public struct BuluskyMediaShellView: View {
    @State private var entries: [MediaEntry]
    @State private var continueWatching: [ContinueWatchingEntry]
    @State private var selectedTab: Int = 0
    @State private var showFilterSearch: Bool = false
    public var onPlayUrl: ((String, String) -> Void)?

    public init(
        entries: [MediaEntry] = [],
        continueWatching: [ContinueWatchingEntry] = [],
        onPlayUrl: ((String, String) -> Void)? = nil
    ) {
        _entries = State(initialValue: entries)
        _continueWatching = State(initialValue: continueWatching)
        self.onPlayUrl = onPlayUrl
    }

    public var body: some View {
        ZStack {
            BuluskyAmbientBackground()

        TabView(selection: $selectedTab) {
            NavigationStack {
                MediaCenterHomeView(
                    entries: entries,
                    continueWatching: continueWatching,
                    onOpenFilter: { showFilterSearch = true },
                    onOpenSources: { selectedTab = 1 },
                    onPlayUrl: onPlayUrl
                )
            }
            .tabItem { Label(BuluskyL10n.t("library"), systemImage: "play.rectangle.fill") }
            .tag(0)

            NavigationStack {
                MediaResourcesHubView(onSelectVideo: { entry, _ in
                    onPlayUrl?(entry.name, entry.url)
                })
            }
            .tabItem { Label("资源库", systemImage: "folder.fill") }
            .tag(1)

            NavigationStack {
                MediaProfileSettingsView()
            }
            .tabItem { Label("我的", systemImage: "person.fill") }
            .tag(2)
        }
        .sheet(isPresented: $showFilterSearch) {
            NavigationStack {
                MediaFilterSearchView(entries: entries, onPlayUrl: onPlayUrl)
            }
        }
    
        }
        .buttonStyle(BuluskyGlassButtonStyle())
    }
}

public struct MediaCenterHomeView: View {
    public let entries: [MediaEntry]
    public let continueWatching: [ContinueWatchingEntry]
    public var onOpenFilter: () -> Void
    public var onOpenSources: () -> Void
    public var onPlayUrl: ((String, String) -> Void)?

    private var movies: [MediaEntry] { entries.filter { !$0.isSeries } }
    private var series: [MediaEntry] { entries.filter { $0.isSeries } }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 22) {
                if !continueWatching.isEmpty {
                    VStack(alignment: .leading, spacing: 10) {
                        Text("最近观看 \(continueWatching.count)")
                            .font(.headline)
                            .padding(.horizontal)
                        ScrollView(.horizontal, showsIndicators: false) {
                            HStack(spacing: 12) {
                                ForEach(continueWatching) { item in
                                    Button {
                                        onPlayUrl?(item.title, item.streamUrl)
                                    } label: {
                                        VStack(alignment: .leading, spacing: 6) {
                                            ZStack(alignment: .bottomTrailing) {
                                                RoundedRectangle(cornerRadius: 12)
                                                    .fill(Color.secondary.opacity(0.2))
                                                    .frame(width: 240, height: 135)
                                                Image(systemName: "play.circle.fill")
                                                    .font(.largeTitle)
                                                    .foregroundStyle(.white.opacity(0.9))
                                                    .frame(width: 240, height: 135)
                                                Text(item.progressText)
                                                    .font(.caption2.monospacedDigit())
                                                    .foregroundStyle(.white)
                                                    .padding(.horizontal, 6)
                                                    .padding(.vertical, 2)
                                                    .background(.black.opacity(0.65))
                                                    .clipShape(RoundedRectangle(cornerRadius: 4))
                                                    .padding(8)
                                            }
                                            ProgressView(value: item.progressRatio)
                                                .frame(width: 240)
                                            Text(item.subtitle.isEmpty ? item.title : "\(item.title) \(item.subtitle)")
                                                .font(.caption.weight(.medium))
                                                .lineLimit(1)
                                                .frame(width: 240, alignment: .leading)
                                        }
                                    }
                                    .buttonStyle(.plain)
                                }
                            }
                            .padding(.horizontal)
                        }
                    }
                }

                if entries.isEmpty {
                    VStack(spacing: 12) {
                        Image(systemName: "film.stack")
                            .font(.system(size: 40))
                            .foregroundStyle(.secondary)
                        Text("媒体库暂无影视资源")
                            .font(.headline)
                        Text("前往「资源库」挂载 WebDAV、Xtream 点播、Jellyfin/Emby 或导入 M3U 即可自动分类整理。")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                            .multilineTextAlignment(.center)
                        Button("前往添加资源") { onOpenSources() }
                            .buttonStyle(.borderedProminent)
                    }
                    .frame(maxWidth: .infinity)
                    .padding(32)
                } else {
                    posterSection(title: "电影 \(movies.count)", items: movies)
                    posterSection(title: "电视剧 \(series.count)", items: series)
                }
            }
            .padding(.vertical)
        }
        .navigationTitle("bulusky TV")
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button { onOpenFilter() } label: {
                    Image(systemName: "line.3.horizontal.decrease.circle")
                }
                Button { onOpenFilter() } label: {
                    Image(systemName: "magnifyingglass")
                }
            }
        }
    }

    private func posterSection(title: String, items: [MediaEntry]) -> some View {
        VStack(alignment: .leading, spacing: 10) {
            HStack {
                Text(title).font(.headline)
                Spacer()
                Button("筛选") { onOpenFilter() }.font(.caption)
            }
            .padding(.horizontal)

            ScrollView(.horizontal, showsIndicators: false) {
                HStack(spacing: 12) {
                    ForEach(items) { item in
                        Button {
                            onPlayUrl?(item.title, item.streamUrl)
                        } label: {
                            MediaPosterCard(item: item)
                                .frame(width: 112)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal)
            }
        }
    }
}

public struct MediaPosterCard: View {
    public let item: MediaEntry
    public init(item: MediaEntry) { self.item = item }

    public var body: some View {
        VStack(alignment: .leading, spacing: 5) {
            ZStack(alignment: .bottomTrailing) {
                RoundedRectangle(cornerRadius: 10)
                    .fill(Color.secondary.opacity(0.18))
                    .aspectRatio(2/3, contentMode: .fit)
                if let urlStr = item.posterUrl, let url = URL(string: urlStr) {
                    AsyncImage(url: url) { img in
                        img.resizable().scaledToFill()
                    } placeholder: {
                        Image(systemName: "film").foregroundStyle(.secondary)
                    }
                    .clipShape(RoundedRectangle(cornerRadius: 10))
                } else {
                    Image(systemName: "film")
                        .font(.title3)
                        .foregroundStyle(.secondary)
                        .frame(maxWidth: .infinity, maxHeight: .infinity)
                }
                if item.rating > 0 {
                    Text(String(format: "%.1f分", item.rating))
                        .font(.caption2.weight(.semibold))
                        .foregroundStyle(.white)
                        .padding(.horizontal, 5)
                        .padding(.vertical, 2)
                        .background(.black.opacity(0.68))
                        .clipShape(RoundedRectangle(cornerRadius: 5))
                        .padding(5)
                }
            }
            Text(item.title)
                .font(.caption.weight(.medium))
                .lineLimit(1)
            Text(item.isSeries ? "共\(item.totalSeasons)季" : (item.releaseDate.isEmpty ? "\(item.year)" : item.releaseDate))
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(1)
        }
    }
}

public struct MediaFilterSearchView: View {
    public let entries: [MediaEntry]
    public var onPlayUrl: ((String, String) -> Void)?
    @Environment(\.dismiss) private var dismiss

    @State private var category: MediaContentCategory = .all
    @State private var sortOption: MediaSortOption = .latestUpdated
    @State private var genre: String = "全部"
    @State private var region: String = "全部"
    @State private var yearFilter: String = "全部"
    @State private var searchText: String = ""

    private let columns = [
        GridItem(.adaptive(minimum: 140), spacing: 12)
    ]

    private var filteredItems: [MediaEntry] {
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let base = entries.filter { item in
            (category == .all || item.category == category) &&
            (genre == "全部" || item.genre == genre) &&
            (region == "全部" || item.region == region) &&
            (yearFilter == "全部" || (yearFilter == "2020年代" ? (2020...2029).contains(item.year) : "\(item.year)" == yearFilter)) &&
            (q.isEmpty || item.title.lowercased().contains(q))
        }
        switch sortOption {
        case .latestUpdated, .latestRelease:
            return base.sorted { $0.year > $1.year }
        case .ratingHigh:
            return base.sorted { $0.rating > $1.rating }
        case .nameAsc:
            return base.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        }
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 10) {
                chipRow(label: "分类", options: MediaContentCategory.allCases.map(\.rawValue), selected: category.rawValue) { val in
                    category = MediaContentCategory.allCases.first { $0.rawValue == val } ?? .all
                }
                chipRow(label: "排序", options: MediaSortOption.allCases.map(\.rawValue), selected: sortOption.rawValue) { val in
                    sortOption = MediaSortOption.allCases.first { $0.rawValue == val } ?? .latestUpdated
                }
                chipRow(label: "类型", options: MediaFilterOptions.genres, selected: genre) { genre = $0 }
                chipRow(label: "地区", options: MediaFilterOptions.regions, selected: region) { region = $0 }
                chipRow(label: "年份", options: MediaFilterOptions.years, selected: yearFilter) { yearFilter = $0 }

                LazyVGrid(columns: columns, spacing: 12) {
                    ForEach(filteredItems) { item in
                        Button {
                            onPlayUrl?(item.title, item.streamUrl)
                        } label: {
                            MediaPosterCard(item: item)
                        }
                        .buttonStyle(.plain)
                    }
                }
                .padding(.horizontal)
                .padding(.top, 8)
            }
            .padding(.vertical)
        }
        .navigationTitle("筛选与搜索")
        .searchable(text: $searchText, prompt: "输入影片名称搜索")
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button("完成") { dismiss() }
            }
        }
    }

    private func chipRow(label: String, options: [String], selected: String, onSelect: @escaping (String) -> Void) -> some View {
        ScrollView(.horizontal, showsIndicators: false) {
            HStack(spacing: 8) {
                Text(label).font(.caption.weight(.semibold)).foregroundStyle(.secondary)
                ForEach(options, id: \.self) { opt in
                    Button(opt) { onSelect(opt) }
                        .font(.caption)
                        .padding(.horizontal, 10)
                        .padding(.vertical, 5)
                        .background(selected == opt ? Color.accentColor.opacity(0.22) : Color.secondary.opacity(0.12))
                        .foregroundStyle(selected == opt ? Color.accentColor : Color.primary)
                        .clipShape(Capsule())
                }
            }
            .padding(.horizontal)
        }
    }
}

public struct MediaResourcesHubView: View {
    public var onSelectVideo: ((WebDavEntry, WebDavConfig) -> Void)?
    public init(onSelectVideo: ((WebDavEntry, WebDavConfig) -> Void)? = nil) {
        self.onSelectVideo = onSelectVideo
    }

    public var body: some View {
        List {
            Section("挂载网络影视库") {
                NavigationLink {
                    WebDavImportView(onSelectVideo: onSelectVideo)
                } label: {
                    Label("WebDAV（支持智能粘贴）", systemImage: "externaldrive.connected.to.line.below")
                }
                Label("Xtream Codes 点播（VOD / 剧集）", systemImage: "play.tv")
                Label("Jellyfin / Emby 媒体服务器", systemImage: "server.rack")
                Label("SMB 局域网共享（smb://）", systemImage: "network")
            }
            Section("直播与聚合") {
                Label("M3U / M3U8 列表与分集聚合", systemImage: "list.bullet.rectangle")
            }
        }
        .navigationTitle("资源库")
    }
}

public struct MediaProfileSettingsView: View {
    public init() {}
    public var body: some View {
        List {
            Section("播放与高级") {
                NavigationLink {
                    MediaAdvancedDiagnosticsView()
                } label: {
                    Label("高级与诊断", systemImage: "wrench.and.screwdriver")
                }
            }
            Section("关于") {
                LabeledContent("应用名称", value: "Bulusky TV")
                LabeledContent("版本号", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.2.0")
            }
        }
        .navigationTitle("我的")
    }
}

public struct MediaAdvancedDiagnosticsView: View {
    public init() {}
    public var body: some View {
        List {
            Section("播放引擎与策略") {
                LabeledContent("解码引擎", value: "AVPlayer / VLCKit(FFmpeg)")
                LabeledContent("自动切核/切源", value: "已启用策略模块")
                LabeledContent("AI 实时字幕", value: "需配置本地 Whisper 地址")
            }
            Section("版本信息") {
                LabeledContent("应用名称", value: "Bulusky TV")
                LabeledContent("版本号", value: Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "1.2.0")
            }
        }
        .navigationTitle("高级与诊断")
    }
}
