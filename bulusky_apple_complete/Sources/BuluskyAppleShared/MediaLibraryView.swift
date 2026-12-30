import Foundation
import SwiftUI

public enum LibrarySortMode: String, CaseIterable, Identifiable {
    case nameAsc = "名称 A-Z"
    case nameDesc = "名称 Z-A"
    case yearDesc = "年份 新→旧"
    case ratingDesc = "评分 高→低"
    case recentDesc = "最近观看"
    case episodeAsc = "季/集 升序"
    public var id: String { rawValue }
}

public struct LibraryItem: Identifiable, Equatable {
    public let id: String
    public var title: String
    public var streamUrl: String
    public var posterUrl: String?
    public var year: Int?
    public var rating: Double
    public var season: Int
    public var episode: Int
    public var lastWatchedTs: TimeInterval

    public init(
        id: String = UUID().uuidString,
        title: String,
        streamUrl: String,
        posterUrl: String? = nil,
        year: Int? = nil,
        rating: Double = 0,
        season: Int = 1,
        episode: Int = 1,
        lastWatchedTs: TimeInterval = 0
    ) {
        self.id = id
        self.title = title
        self.streamUrl = streamUrl
        self.posterUrl = posterUrl
        self.year = year
        self.rating = rating
        self.season = season
        self.episode = episode
        self.lastWatchedTs = lastWatchedTs
    }
}

public enum TmdbMetadataClient {
    public static func searchPoster(title: String, apiKey: String, language: String = "zh-CN") async -> (posterUrl: String?, year: Int?, rating: Double)? {
        let key = apiKey.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !key.isEmpty,
              let q = title.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed),
              let url = URL(string: "https://api.themoviedb.org/3/search/multi?api_key=\(key)&language=\(language)&query=\(q)") else {
            return nil
        }
        guard let (data, _) = try? await URLSession.shared.data(from: url),
              let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let results = json["results"] as? [[String: Any]],
              let first = results.first else {
            return nil
        }
        let posterPath = first["poster_path"] as? String
        let posterUrl = posterPath.map { "https://image.tmdb.org/t/p/w500\($0)" }
        let dateStr = (first["release_date"] as? String) ?? (first["first_air_date"] as? String) ?? ""
        let year = Int(dateStr.prefix(4))
        let rating = first["vote_average"] as? Double ?? 0
        return (posterUrl, year, rating)
    }
}

public struct MediaPosterWallView: View {
    @State private var items: [LibraryItem]
    @State private var searchText: String = ""
    @State private var sortMode: LibrarySortMode = .nameAsc
    @State private var tmdbApiKey: String = ""
    @State private var isScraping: Bool = false
    public var onPlay: ((LibraryItem) -> Void)?

    private let columns = [GridItem(.adaptive(minimum: 112), spacing: 12)]

    public init(items: [LibraryItem] = [], onPlay: ((LibraryItem) -> Void)? = nil) {
        _items = State(initialValue: items)
        self.onPlay = onPlay
    }

    private var filteredAndSorted: [LibraryItem] {
        let q = searchText.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        // True duplicates (same stream address) collapse; meaningless
        // titles are filtered at display time below.
        var seen = Set<String>()
        let deduped = items.filter { seen.insert($0.streamUrl).inserted }
        let filtered = deduped.filter {
            q.isEmpty || BuluskyTitleFilter.displayTitle($0.title).lowercased().contains(q)
        }
        switch sortMode {
        case .nameAsc: return filtered.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedAscending }
        case .nameDesc: return filtered.sorted { $0.title.localizedCaseInsensitiveCompare($1.title) == .orderedDescending }
        case .yearDesc: return filtered.sorted { ($0.year ?? 0) > ($1.year ?? 0) }
        case .ratingDesc: return filtered.sorted { $0.rating > $1.rating }
        case .recentDesc: return filtered.sorted { $0.lastWatchedTs > $1.lastWatchedTs }
        case .episodeAsc: return filtered.sorted { ($0.season, $0.episode) < ($1.season, $1.episode) }
        }
    }

    public var body: some View {
        ScrollView {
            HStack(spacing: 8) {
                Picker("排序", selection: $sortMode) {
                    ForEach(LibrarySortMode.allCases) { mode in
                        Text(mode.rawValue).tag(mode)
                    }
                }
                .pickerStyle(.menu)

                Spacer()

                if !tmdbApiKey.isEmpty {
                    Button(isScraping ? "刮削中..." : "匹配海报") {
                        Task { await scrapePosters() }
                    }
                    .disabled(isScraping)
                    .font(.caption)
                }
            }
            .padding(.horizontal)

            LazyVGrid(columns: columns, spacing: 14) {
                ForEach(filteredAndSorted) { item in
                    Button {
                        onPlay?(item)
                    } label: {
                        VStack(alignment: .leading, spacing: 6) {
                            ZStack {
                                RoundedRectangle(cornerRadius: 10)
                                    .fill(Color.secondary.opacity(0.2))
                                    .aspectRatio(2/3, contentMode: .fit)
                                if let urlStr = item.posterUrl, let url = URL(string: urlStr) {
                                    AsyncImage(url: url) { img in
                                        img.resizable().scaledToFill()
                                    } placeholder: {
                                        Image(systemName: "film").font(.title2).foregroundStyle(.secondary)
                                    }
                                    .clipShape(RoundedRectangle(cornerRadius: 10))
                                } else {
                                    Image(systemName: "film").font(.title2).foregroundStyle(.secondary)
                                }
                            }
                            Text(BuluskyTitleFilter.displayTitle(item.title))
                                .font(.caption.weight(.medium))
                                .lineLimit(2)
                                .multilineTextAlignment(.leading)
                            if item.year != nil || item.rating > 0 {
                                Text([
                                    item.year.map { "\($0)" },
                                    item.rating > 0 ? String(format: "★ %.1f", item.rating) : nil
                                ].compactMap { $0 }.joined(separator: "  "))
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                        }
                    }
                    .buttonStyle(.plain)
                }
            }
            .padding()
        }
        .navigationTitle("影视海报墙")
        .searchable(text: $searchText, prompt: "搜索电影 / 剧集")
    }

    private func scrapePosters() async {
        isScraping = true
        for idx in items.indices where items[idx].posterUrl == nil {
            if let meta = await TmdbMetadataClient.searchPoster(title: items[idx].title, apiKey: tmdbApiKey) {
                items[idx].posterUrl = meta.posterUrl
                items[idx].year = meta.year
                items[idx].rating = meta.rating
            }
        }
        isScraping = false
    }
}
