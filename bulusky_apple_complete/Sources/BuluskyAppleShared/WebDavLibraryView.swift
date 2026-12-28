import SwiftUI
import BuluskyCore

/// WebDAV mount: poster wall + detail (NFO first, poster disk cache for
/// offline), playback through the shared player surface. Only the user's own
/// mounted files are shown; no built-in sources, no fabricated posters/ratings.
public struct WebDavLibraryView: View {
    @ObservedObject var state: BuluskyAppState
    @State private var config = WebDavConfig()
    @State private var smartPaste = ""
    @State private var entries: [WebDavEntry] = []
    @State private var currentUrl: URL?
    @State private var statusText = ""
    @State private var isLoading = false
    @State private var selectedEntry: WebDavEntry?

    public init(state: BuluskyAppState) { self.state = state }

    private var authHeaders: [String: String] {
        let password = state.webDavPassword(for: config)
        guard !config.username.isEmpty else { return [:] }
        let token = Data("\(config.username):\(password)".utf8).base64EncodedString()
        return ["Authorization": "Basic \(token)"]
    }

    public var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 16) {
                connectionForm
                if !statusText.isEmpty {
                    Text(statusText).font(.callout).foregroundStyle(.secondary)
                }
                if isLoading {
                    ProgressView("正在读取挂载目录…")
                        .frame(maxWidth: .infinity)
                        .padding(.vertical, 24)
                } else if entries.isEmpty {
                    Text("连接 WebDAV 后，这里会以海报墙显示你挂载的影视文件。")
                        .foregroundStyle(.secondary)
                } else {
                    posterWall
                }
            }
            .padding(16)
        }
        .navigationTitle("WebDAV 挂载")
        .onAppear {
            if let saved = state.webDavConfigs.first {
                config = saved
                config.password = state.webDavPassword(for: saved)
            }
        }
        .sheet(item: $selectedEntry) { entry in
            WebDavDetailView(state: state, entry: entry, headers: authHeaders)
        }
    }

    private var connectionForm: some View {
        VStack(alignment: .leading, spacing: 10) {
            TextField("粘贴 WebDAV 地址（可含账号）", text: $smartPaste)
                .autocorrectionDisabled(true)
                .onSubmit { config.applySmartPaste(smartPaste) }
            HStack(spacing: 10) {
                TextField("主机", text: $config.host).autocorrectionDisabled(true)
                TextField("端口", text: $config.port).frame(width: 80)
                TextField("路径", text: $config.path).autocorrectionDisabled(true)
            }
            HStack(spacing: 10) {
                TextField("账号", text: $config.username).autocorrectionDisabled(true)
                SecureField("密码（仅存本机钥匙串）", text: $config.password)
            }
            HStack(spacing: 12) {
                Button(isLoading ? "连接中…" : "连接并保存") {
                    if !smartPaste.isEmpty { config.applySmartPaste(smartPaste) }
                    state.saveWebDavConfig(config)
                    Task { await load(target: nil) }
                }
                .buttonStyle(.borderedProminent)
                .disabled(isLoading || config.host.isEmpty)
                if currentUrl != nil {
                    Button("返回上级") {
                        Task { await load(target: parentUrl) }
                    }
                    .buttonStyle(.bordered)
                }
            }
        }
        .padding(14)
        .buluskyGlassCard(cornerRadius: 18)
    }

    private var parentUrl: URL? {
        guard let currentUrl else { return nil }
        let parent = currentUrl.deletingLastPathComponent()
        return parent.absoluteString == currentUrl.absoluteString ? nil : parent
    }

    private var posterWall: some View {
        LazyVGrid(columns: [GridItem(.adaptive(minimum: 128), spacing: 14)], spacing: 16) {
            ForEach(entries) { entry in
                Button {
                    if entry.isDirectory {
                        Task { await load(target: URL(string: entry.url)) }
                    } else if entry.isVideo {
                        selectedEntry = entry
                    }
                } label: {
                    VStack(alignment: .leading, spacing: 6) {
                        ZStack {
                            if entry.isDirectory {
                                BuluskyTheme.card
                                Image(systemName: "folder.fill")
                                    .font(.largeTitle)
                                    .foregroundStyle(BuluskyTheme.accent)
                            } else {
                                CachedPosterImage(
                                    urlString: WebDavSibling.posterUrl(for: entry.url),
                                    headers: authHeaders
                                )
                            }
                        }
                        .aspectRatio(2.0 / 3.0, contentMode: .fit)
                        .clipShape(RoundedRectangle(cornerRadius: 12, style: .continuous))
                        Text(entry.name)
                            .font(.caption.weight(.medium))
                            .lineLimit(2)
                            .multilineTextAlignment(.leading)
                    }
                }
                .buttonStyle(.plain)
            }
        }
    }

    private func load(target: URL?) async {
        isLoading = true
        defer { isLoading = false }
        var effective = config
        effective.password = state.webDavPassword(for: config)
        do {
            let list = try await WebDavClient.listDirectory(config: effective, targetUrl: target)
            entries = list.sorted {
                if $0.isDirectory != $1.isDirectory { return $0.isDirectory }
                return $0.name.localizedStandardCompare($1.name) == .orderedAscending
            }
            currentUrl = target ?? effective.buildUrl()
            statusText = entries.isEmpty ? "该目录暂无可显示的文件。" : ""
        } catch {
            statusText = "连接失败，请检查地址、账号和网络后重试。"
        }
    }
}

public enum WebDavSibling {
    public static func posterUrl(for videoUrl: String) -> String {
        replacingExtension(videoUrl, with: "jpg")
    }

    public static func nfoUrl(for videoUrl: String) -> String {
        replacingExtension(videoUrl, with: "nfo")
    }

    private static func replacingExtension(_ url: String, with ext: String) -> String {
        guard let dot = url.lastIndex(of: "."),
              let slash = url.lastIndex(of: "/"), dot > slash else {
            return url + "." + ext
        }
        return String(url[..<dot]) + "." + ext
    }
}

private struct WebDavDetailView: View {
    @ObservedObject var state: BuluskyAppState
    let entry: WebDavEntry
    let headers: [String: String]
    @Environment(\.dismiss) private var dismiss
    @State private var metadata: NfoMetadata?

    var body: some View {
        NavigationStack {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    CachedPosterImage(urlString: WebDavSibling.posterUrl(for: entry.url), headers: headers)
                        .aspectRatio(2.0 / 3.0, contentMode: .fit)
                        .frame(maxWidth: 240)
                        .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
                    Text(metadata?.title ?? entry.name)
                        .font(.title3.bold())
                    if let year = metadata?.year {
                        Text(year).foregroundStyle(.secondary)
                    }
                    if let plot = metadata?.plot {
                        Text(plot).font(.callout).foregroundStyle(.secondary)
                    }
                    Button {
                        state.playExternal(name: metadata?.title ?? entry.name,
                                           url: entry.url,
                                           headers: headers)
                        dismiss()
                    } label: {
                        Label("播放", systemImage: "play.fill")
                            .frame(maxWidth: .infinity)
                    }
                    .buttonStyle(.borderedProminent)
                }
                .padding(18)
            }
            .navigationTitle("详情")
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button("关闭") { dismiss() }
                }
            }
            .task {
                // NFO next to the video wins; no scraping fallback fabricates data.
                guard let url = URL(string: WebDavSibling.nfoUrl(for: entry.url)) else { return }
                var req = URLRequest(url: url, timeoutInterval: 12)
                for (key, value) in headers { req.setValue(value, forHTTPHeaderField: key) }
                if let (data, resp) = try? await URLSession.shared.data(for: req),
                   let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                   let text = String(data: data, encoding: .utf8) {
                    metadata = NfoParser.parse(text)
                }
            }
        }
    }
}
