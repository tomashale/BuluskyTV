import Foundation
import SwiftUI

public struct WebDavConfig: Codable, Equatable, Identifiable {
    public var id = UUID()
    public var name: String = "我的 WebDAV"
    public var scheme: String = "http"
    public var host: String = ""
    public var port: String = "50005"
    public var username: String = ""
    public var password: String = ""
    public var path: String = "/dav"

    public init() {}

    public func buildUrl(subPath: String? = nil) -> URL? {
        let h = host.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !h.isEmpty else { return nil }
        let p = subPath ?? path
        let cleanPath = p.hasPrefix("/") ? p : "/" + p
        let portPart = port.trimmingCharacters(in: .whitespaces).isEmpty ? "" : ":\(port.trimmingCharacters(in: .whitespaces))"
        return URL(string: "\(scheme.lowercased())://\(h)\(portPart)\(cleanPath)")
    }

    public mutating func applySmartPaste(_ raw: String) {
        var text = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if !text.contains("://") { text = "http://" + text }
        guard let comps = URLComponents(string: text) else { return }
        scheme = (comps.scheme ?? "http").lowercased()
        host = comps.host ?? host
        if let p = comps.port { port = String(p) }
        else { port = (scheme == "https") ? "443" : "80" }
        if let u = comps.user { username = u }
        if let pw = comps.password { password = pw }
        if !comps.path.isEmpty { path = comps.path }
    }
}

public struct WebDavEntry: Identifiable, Equatable {
    public let id = UUID()
    public let name: String
    public let url: String
    public let isDirectory: Bool
    public let isVideo: Bool
    public let sizeBytes: Int64
    /// Server-reported modification time (epoch seconds), 0 when absent.
    public let modifiedAt: Double

    public init(name: String, url: String, isDirectory: Bool, isVideo: Bool,
                sizeBytes: Int64, modifiedAt: Double = 0) {
        self.name = name
        self.url = url
        self.isDirectory = isDirectory
        self.isVideo = isVideo
        self.sizeBytes = sizeBytes
        self.modifiedAt = modifiedAt
    }
}

public enum WebDavClient {
    public static let videoExts = [".mp4", ".mkv", ".ts", ".m3u8", ".mov", ".avi", ".flv", ".wmv", ".webm", ".m4v", ".rmvb", ".mpg", ".mpeg", ".3gp"]

    public static func listDirectory(config: WebDavConfig, targetUrl: URL? = nil) async throws -> [WebDavEntry] {
        guard let url = targetUrl ?? config.buildUrl() else {
            throw URLError(.badURL)
        }
        return try await listDirectory(
            url: url, username: config.username, password: config.password
        )
    }

    /// PROPFIND Depth:1 through the per-mount session, so Digest auth and
    /// an opted-out TLS check (self-signed NAS) both work. HTTP failures
    /// surface their status instead of being swallowed as an empty folder.
    public static func listDirectory(
        url: URL, username: String, password: String, verifyCert: Bool = true
    ) async throws -> [WebDavEntry] {
        var req = URLRequest(url: url, timeoutInterval: 25)
        req.httpMethod = "PROPFIND"
        req.setValue("1", forHTTPHeaderField: "Depth")
        req.setValue("application/xml; charset=utf-8", forHTTPHeaderField: "Content-Type")
        let (data, resp) = try await BuluskyMountHTTP.data(
            for: req, verifyCert: verifyCert, username: username, password: password
        )
        if let http = resp as? HTTPURLResponse, !(200...299).contains(http.statusCode) {
            throw BuluskyMountError.http(http.statusCode)
        }
        return parsePropfind(data: data, originUrl: url)
    }

    private static func parsePropfind(data: Data, originUrl: URL) -> [WebDavEntry] {
        let parser = DavXmlParser(originUrl: originUrl, videoExts: videoExts)
        let xml = XMLParser(data: data)
        xml.delegate = parser
        xml.parse()
        return parser.entries
    }
}

private final class DavXmlParser: NSObject, XMLParserDelegate {
    private let originUrl: URL
    private let videoExts: [String]
    var entries: [WebDavEntry] = []
    private var currentTag = ""
    private var href = ""
    private var isDir = false
    private var size: Int64 = 0
    private var modifiedAt: Double = 0
    private var textBuf = ""

    init(originUrl: URL, videoExts: [String]) {
        self.originUrl = originUrl
        self.videoExts = videoExts
    }

    func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String : String] = [:]) {
        let tag = elementName.components(separatedBy: ":").last?.lowercased() ?? elementName.lowercased()
        currentTag = tag
        textBuf = ""
        if tag == "response" { href = ""; isDir = false; size = 0; modifiedAt = 0 }
        if tag == "collection" { isDir = true }
    }

    func parser(_ parser: XMLParser, foundCharacters string: String) {
        textBuf += string
    }

    func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        let tag = elementName.components(separatedBy: ":").last?.lowercased() ?? elementName.lowercased()
        let val = textBuf.trimmingCharacters(in: .whitespacesAndNewlines)
        if tag == "href" { href = val }
        if tag == "getcontentlength", let n = Int64(val) { size = n }
        if tag == "getlastmodified" { modifiedAt = Self.parseDate(val) }
        if tag == "response", !href.isEmpty {
            let base = "\(originUrl.scheme ?? "http")://\(originUrl.host ?? "")\(originUrl.port.map { ":\($0)" } ?? "")"
            let rawFull = href.hasPrefix("http") ? href : base + href
            let full = rawFull.contains(" ")
                ? (rawFull.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? rawFull)
                : rawFull
            let clean = href.removingPercentEncoding ?? href
            let name = clean.trimmingCharacters(in: CharacterSet(charactersIn: "/")).components(separatedBy: "/").last ?? "/"
            let isVideo = !isDir && videoExts.contains { name.lowercased().hasSuffix($0) }
            if full.trimmingCharacters(in: CharacterSet(charactersIn: "/")) != originUrl.absoluteString.trimmingCharacters(in: CharacterSet(charactersIn: "/")) {
                entries.append(WebDavEntry(name: name, url: full, isDirectory: isDir, isVideo: isVideo, sizeBytes: size, modifiedAt: modifiedAt))
            }
        }
    }
}

public struct WebDavImportView: View {
    @State private var config = WebDavConfig()
    @State private var smartPasteText = ""
    @State private var showSmartPaste = false
    @State private var entries: [WebDavEntry] = []
    @State private var statusMessage = ""
    @State private var isLoading = false
    public var onSelectVideo: ((WebDavEntry, WebDavConfig) -> Void)?

    public init(onSelectVideo: ((WebDavEntry, WebDavConfig) -> Void)? = nil) {
        self.onSelectVideo = onSelectVideo
    }

    public var body: some View {
        Form {
            Section("连接信息") {
                TextField("名称（如：我的 WebDAV）", text: $config.name)
                Picker("协议", selection: $config.scheme) {
                    Text("HTTP").tag("http")
                    Text("HTTPS").tag("https")
                }
                TextField("地址（如：192.168.1.10 或域名）", text: $config.host)
                    .autocorrectionDisabled()
                TextField("端口（如：50005）", text: $config.port)
                TextField("用户名（选填）", text: $config.username)
                    .autocorrectionDisabled()
                SecureField("密码", text: $config.password)
                TextField("路径（如：/dav）", text: $config.path)
                    .autocorrectionDisabled()
            }

            Section {
                Button {
                    withAnimation { showSmartPaste.toggle() }
                } label: {
                    HStack {
                        Text("智能粘贴")
                        Spacer()
                        Image(systemName: showSmartPaste ? "chevron.up" : "chevron.down")
                            .foregroundStyle(.secondary)
                    }
                }
                if showSmartPaste {
                    TextField("粘贴 http://user:pass@host:port/dav", text: $smartPasteText)
                    Button("解析并自动填充") {
                        config.applySmartPaste(smartPasteText)
                        showSmartPaste = false
                    }
                }
            }

            Section {
                Button {
                    Task { await connectAndList() }
                } label: {
                    HStack {
                        Spacer()
                        if isLoading { ProgressView() }
                        Text(isLoading ? "连接中..." : "保存并浏览")
                            .fontWeight(.semibold)
                        Spacer()
                    }
                }
                .disabled(config.host.trimmingCharacters(in: .whitespaces).isEmpty || isLoading)
            }

            if !statusMessage.isEmpty {
                Section {
                    Text(statusMessage).font(.caption).foregroundStyle(.secondary)
                }
            }

            if !entries.isEmpty {
                Section("目录内容") {
                    ForEach(entries) { entry in
                        Button {
                            if entry.isDirectory, let next = URL(string: entry.url) {
                                Task { await connectAndList(target: next) }
                            } else if entry.isVideo {
                                onSelectVideo?(entry, config)
                            }
                        } label: {
                            HStack {
                                Image(systemName: entry.isDirectory ? "folder.fill" : (entry.isVideo ? "film" : "doc"))
                                    .foregroundStyle(entry.isDirectory ? .blue : (entry.isVideo ? .green : .secondary))
                                Text(entry.name)
                                Spacer()
                            }
                        }
                    }
                }
            }
        }
        .navigationTitle("我的 WebDAV")
    }

    private func connectAndList(target: URL? = nil) async {
        isLoading = true
        statusMessage = ""
        do {
            entries = try await WebDavClient.listDirectory(config: config, targetUrl: target)
            statusMessage = "已加载 \(entries.count) 个项目（视频可直接点击播放）。"
        } catch {
            statusMessage = "连接失败：请检查地址、端口、路径（/dav）或账号密码。"
        }
        isLoading = false
    }
}

private extension DavXmlParser {
    static func parseDate(_ raw: String) -> Double {
        let iso = ISO8601DateFormatter()
        if let date = iso.date(from: raw) { return date.timeIntervalSince1970 }
        let rfc = DateFormatter()
        rfc.locale = Locale(identifier: "en_US_POSIX")
        rfc.timeZone = TimeZone(secondsFromGMT: 0)
        for format in ["EEE, dd MMM yyyy HH:mm:ss zzz", "EEE, dd MMM yyyy HH:mm:ss 'GMT'"] {
            rfc.dateFormat = format
            if let date = rfc.date(from: raw) { return date.timeIntervalSince1970 }
        }
        return 0
    }
}
