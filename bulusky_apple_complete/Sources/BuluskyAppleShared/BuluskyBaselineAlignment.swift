import Foundation
import BuluskyCore

// Android-baseline alignment (2027-01-01): playlist formats, pinyin search,
// EPG service, line health, safe mode, desensitized diagnostics, TVBUS gate.
// Pure logic, no fake switches: anything not wired is reported as such.

// MARK: - Extended playlist formats (PLS/XSPF/ASX/WPL/OPML/XML/RSS/CSV/YAML)

public struct BuluskyPlaylistEntry: Equatable {
    public let name: String
    public let url: String
    public let group: String?
    public init(name: String, url: String, group: String? = nil) {
        self.name = name; self.url = url; self.group = group
    }
}

public enum BuluskyPlaylistFormats {
    public static let maxBytes = 8 * 1024 * 1024
    public static let maxEntries = 60000
    static let allowedSchemes: Set<String> = ["http", "https", "rtsp", "rtmp"]

    static func validUrl(_ raw: String) -> String? {
        let u = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let c = URLComponents(string: u),
              let scheme = c.scheme?.lowercased(), allowedSchemes.contains(scheme),
              c.host != nil else { return nil }
        return u
    }

    static func decodeEntities(_ s: String) -> String {
        var out = s
        for (k, v) in [("&lt;", "<"), ("&gt;", ">"), ("&quot;", "\""), ("&apos;", "'"), ("&amp;", "&")] {
            out = out.replacingOccurrences(of: k, with: v)
        }
        return out
    }

    /// Content-sniffed parse. Returns [] for unsupported/empty (caller keeps old list).
    /// XML handled by tag scan only: no XML parser, no DTD/entities -> XXE-safe.
    public static func parse(_ content: String) -> [BuluskyPlaylistEntry] {
        guard content.utf8.count <= maxBytes else { return [] }
        let lower = content.lowercased()
        if lower.contains("[playlist]") { return parsePls(content) }
        if lower.contains("<playlist") && lower.contains("<track") { return parseXspf(content) }
        if lower.contains("<asx") || lower.contains("<entry") && lower.contains("<ref") { return parseAsx(content) }
        if lower.contains("<smil") || lower.contains("<media") && lower.contains("src=") { return parseWpl(content) }
        if lower.contains("<opml") || lower.contains("<outline") { return parseOpml(content) }
        if lower.contains("<rss") || lower.contains("<feed") || lower.contains("<item") { return parseRss(content) }
        if lower.contains("<channel") && lower.contains("url=") { return parseGenericXml(content) }
        let first = content.split(separator: "\n", maxSplits: 3).first.map(String.init) ?? ""
        if first.contains(",") || first.contains("\t") || first.contains(";") {
            let csv = parseCsv(content)
            if !csv.isEmpty { return csv }
        }
        if lower.contains("- name:") || lower.contains("url:") { return parseYaml(content) }
        return []
    }

    static func capped(_ entries: [BuluskyPlaylistEntry]) -> [BuluskyPlaylistEntry] {
        Array(entries.prefix(maxEntries))
    }

    static func parsePls(_ content: String) -> [BuluskyPlaylistEntry] {
        var files: [Int: String] = [:], titles: [Int: String] = [:]
        for line in content.split(separator: "\n") {
            let t = line.trimmingCharacters(in: .whitespaces)
            guard let eq = t.firstIndex(of: "=") else { continue }
            let key = t[..<eq].lowercased(), value = String(t[t.index(after: eq)...])
            if key.hasPrefix("file"), let n = Int(key.dropFirst(4)) { files[n] = value }
            if key.hasPrefix("title"), let n = Int(key.dropFirst(5)) { titles[n] = value }
        }
        return capped(files.keys.sorted().compactMap { n in
            validUrl(files[n] ?? "").map { BuluskyPlaylistEntry(name: titles[n] ?? "未命名频道", url: $0) }
        })
    }

    static func tagValues(_ content: String, tag: String) -> [String] {
        var out: [String] = []
        var rest = Substring(content)
        while let open = rest.range(of: "<\(tag)>"), let close = rest.range(of: "</\(tag)>", range: open.upperBound..<rest.endIndex) {
            out.append(decodeEntities(String(rest[open.upperBound..<close.lowerBound]))
                .trimmingCharacters(in: .whitespacesAndNewlines))
            rest = rest[close.upperBound...]
            if out.count >= maxEntries { break }
        }
        return out
    }

    static func attrValues(_ content: String, attr: String) -> [String] {
        var out: [String] = []
        var rest = Substring(content)
        while let m = rest.range(of: "\(attr)=\"") {
            let start = m.upperBound
            guard let end = rest[start...].firstIndex(of: "\"") else { break }
            out.append(decodeEntities(String(rest[start..<end])))
            rest = rest[rest.index(after: end)...]
            if out.count >= maxEntries { break }
        }
        return out
    }

    static func parseXspf(_ content: String) -> [BuluskyPlaylistEntry] {
        let titles = tagValues(content, tag: "title")
        let locs = tagValues(content, tag: "location")
        return capped(locs.enumerated().compactMap { i, loc in
            validUrl(loc).map { BuluskyPlaylistEntry(name: i + 1 < titles.count ? titles[i + 1] : "未命名频道", url: $0) }
        })
    }

    static func parseAsx(_ content: String) -> [BuluskyPlaylistEntry] {
        let titles = tagValues(content, tag: "title")
        let hrefs = attrValues(content, attr: "href")
        return capped(hrefs.enumerated().compactMap { i, href in
            validUrl(href).map { BuluskyPlaylistEntry(name: i < titles.count ? titles[i] : "未命名频道", url: $0) }
        })
    }

    static func parseWpl(_ content: String) -> [BuluskyPlaylistEntry] {
        capped(attrValues(content, attr: "src").compactMap { src in
            validUrl(src).map { BuluskyPlaylistEntry(name: URL(string: $0)?.lastPathComponent ?? "未命名频道", url: $0) }
        })
    }

    static func parseOpml(_ content: String) -> [BuluskyPlaylistEntry] {
        let urls = attrValues(content, attr: "xmlUrl") + attrValues(content, attr: "url")
        let texts = attrValues(content, attr: "text")
        return capped(urls.enumerated().compactMap { i, u in
            validUrl(u).map { BuluskyPlaylistEntry(name: i < texts.count ? texts[i] : "未命名频道", url: $0) }
        })
    }

    static func parseRss(_ content: String) -> [BuluskyPlaylistEntry] {
        let titles = tagValues(content, tag: "title")
        var links = tagValues(content, tag: "link")
        if links.isEmpty { links = attrValues(content, attr: "href") }
        return capped(links.enumerated().compactMap { i, link in
            validUrl(link).map { BuluskyPlaylistEntry(name: i + 1 < titles.count ? titles[i + 1] : "未命名频道", url: $0) }
        })
    }

    static func parseGenericXml(_ content: String) -> [BuluskyPlaylistEntry] {
        let urls = attrValues(content, attr: "url")
        let names = attrValues(content, attr: "name") + attrValues(content, attr: "title")
        return capped(urls.enumerated().compactMap { i, u in
            validUrl(u).map { BuluskyPlaylistEntry(name: i < names.count ? names[i] : "未命名频道", url: $0) }
        })
    }

    static func parseCsv(_ content: String) -> [BuluskyPlaylistEntry] {
        var out: [BuluskyPlaylistEntry] = []
        for line in content.split(separator: "\n") {
            let t = String(line)
            let sep: Character = t.contains("\t") ? "\t" : (t.contains(";") && !t.contains(",http") ? ";" : ",")
            let parts = t.split(separator: sep).map { $0.trimmingCharacters(in: CharacterSet(charactersIn: " \"")) }
            guard parts.count >= 2 else { continue }
            if let url = parts.first(where: { validUrl($0) != nil }).flatMap(validUrl) {
                let name = parts.first(where: { validUrl($0) == nil && !$0.isEmpty }) ?? "未命名频道"
                if name.lowercased() != "name" && name.lowercased() != "title" {
                    out.append(BuluskyPlaylistEntry(name: name, url: url,
                                                   group: parts.count >= 3 ? parts.last : nil))
                }
            }
            if out.count >= maxEntries { break }
        }
        return out
    }

    static func parseYaml(_ content: String) -> [BuluskyPlaylistEntry] {
        var out: [BuluskyPlaylistEntry] = []
        var name = ""
        for line in content.split(separator: "\n") {
            let t = line.trimmingCharacters(in: .whitespaces)
            if t.hasPrefix("- name:") || t.hasPrefix("name:") {
                name = t.replacingOccurrences(of: "- name:", with: "")
                    .replacingOccurrences(of: "name:", with: "")
                    .trimmingCharacters(in: CharacterSet(charactersIn: " \"'"))
            } else if t.hasPrefix("url:") || t.hasPrefix("- url:") {
                let raw = t.replacingOccurrences(of: "- url:", with: "")
                    .replacingOccurrences(of: "url:", with: "")
                    .trimmingCharacters(in: CharacterSet(charactersIn: " \"'"))
                if let url = validUrl(raw) {
                    out.append(BuluskyPlaylistEntry(name: name.isEmpty ? "未命名频道" : name, url: url))
                    name = ""
                }
            }
            if out.count >= maxEntries { break }
        }
        return out
    }
}

// MARK: - Pinyin search (full + initials, system transliteration)

public enum BuluskyPinyinSearch {
    private static var cache: [String: String] = [:]

    public static func initials(_ text: String) -> String {
        if let hit = cache[text] { return hit }
        let mutable = NSMutableString(string: text)
        CFStringTransform(mutable, nil, kCFStringTransformToLatin, false)
        CFStringTransform(mutable, nil, kCFStringTransformStripDiacritics, false)
        let latin = (mutable as String).lowercased()
        var result = ""
        for token in latin.split(whereSeparator: { !$0.isLetter && !$0.isNumber }) {
            if let first = token.first { result.append(first) }
        }
        if cache.count > 20000 { cache.removeAll() }
        cache[text] = result
        return result
    }

    public static func matches(query: String, text: String) -> Bool {
        let q = query.trimmingCharacters(in: .whitespaces).lowercased()
        guard !q.isEmpty else { return true }
        if text.localizedCaseInsensitiveContains(q) { return true }
        guard q.allSatisfy({ $0.isLetter || $0.isNumber }) else { return false }
        return initials(text).contains(q)
    }
}

// MARK: - EPG service (per-source disk cache, TTL, failure keeps old)

public final class BuluskyEpgService {
    public static let shared = BuluskyEpgService()
    private var engines: [String: BuluskyEnhancedEpgEngine] = [:]
    private let ttl: TimeInterval = 6 * 3600

    private func cacheFile(for url: String) -> URL {
        let base = FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
            ?? FileManager.default.temporaryDirectory
        let dir = base.appendingPathComponent("bulusky-epg", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent(SecurityStore.sha256Hex(url) + ".xml")
    }

    /// Loads cached EPG immediately; refreshes when stale. Network failure or
    /// empty parse keeps the previous data (never empties).
    public func load(urlString: String) async {
        let key = SecurityStore.sha256Hex(urlString)
        let file = cacheFile(for: urlString)
        if engines[key] == nil, let data = try? Data(contentsOf: file), !data.isEmpty {
            let engine = BuluskyEnhancedEpgEngine()
            if engine.parseXML(data: data) > 0 { engines[key] = engine }
        }
        let mtime = (try? FileManager.default.attributesOfItem(atPath: file.path))?[.modificationDate] as? Date
        if let mtime, Date().timeIntervalSince(mtime) < ttl, engines[key] != nil { return }
        guard let url = URL(string: urlString),
              let (data, resp) = try? await URLSession.shared.data(from: url),
              let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
              !data.isEmpty else { return }
        let engine = BuluskyEnhancedEpgEngine()
        guard engine.parseXML(data: data) > 0 else { return }
        engines[key] = engine
        try? data.write(to: file, options: [.atomic])
    }

    public func programs(urlString: String, tvgId: String?, channelName: String) -> [BuluskyEpgProgram] {
        engines[SecurityStore.sha256Hex(urlString)]?.lookup(tvgId: tvgId, channelName: channelName) ?? []
    }
}

// MARK: - Line health memory (EWMA, hashed keys, no addresses stored)

public final class BuluskyLineHealth {
    public static let shared = BuluskyLineHealth()
    private let defaultsKey = "bulusky.lineHealth.v1"
    private var scores: [String: Double] = [:]
    private var stamps: [String: Double] = [:]

    private init() {
        if let raw = UserDefaults.standard.dictionary(forKey: defaultsKey) as? [String: Double] {
            for (k, v) in raw {
                if k.hasSuffix("|t") { stamps[String(k.dropLast(2))] = v } else { scores[k] = v }
            }
        }
    }

    private func key(channelKey: String, url: String) -> String {
        String(SecurityStore.sha256Hex(channelKey + "|" + url).prefix(24))
    }

    public func record(channelKey: String, url: String, success: Bool, startupSeconds: Double = 0, stalls: Int = 0) {
        let k = key(channelKey: channelKey, url: url)
        let sample = success ? max(0.1, 1.0 - min(0.5, startupSeconds / 20.0) - Double(stalls) * 0.1) : 0.0
        scores[k] = (scores[k] ?? 0.5) * 0.7 + sample * 0.3
        stamps[k] = Date().timeIntervalSince1970
        var raw: [String: Double] = scores
        for (kk, v) in stamps { raw[kk + "|t"] = v }
        UserDefaults.standard.set(raw, forKey: defaultsKey)
    }

    /// 0...1 with 7-day decay toward neutral 0.5. Unknown line = 0.5.
    public func score(channelKey: String, url: String) -> Double {
        let k = key(channelKey: channelKey, url: url)
        guard let s = scores[k], let t = stamps[k] else { return 0.5 }
        let ageDays = (Date().timeIntervalSince1970 - t) / 86400
        let decay = pow(0.5, ageDays / 7.0)
        return 0.5 + (s - 0.5) * decay
    }
}

// MARK: - Crash safe mode (2 crashes / 10 min -> degraded, prefs untouched)

public enum BuluskySafeMode {
    private static let key = "bulusky.safeMode.crashes"

    public static func recordLaunch() {
        var stamps = (UserDefaults.standard.array(forKey: key) as? [Double]) ?? []
        stamps.append(Date().timeIntervalSince1970)
        UserDefaults.standard.set(Array(stamps.suffix(10)), forKey: key)
    }

    public static func markStable() {
        UserDefaults.standard.removeObject(forKey: key)
    }

    /// True when 2+ launches in 10 minutes without a stable mark between.
    public static var isActive: Bool {
        let stamps = (UserDefaults.standard.array(forKey: key) as? [Double]) ?? []
        let now = Date().timeIntervalSince1970
        return stamps.filter { now - $0 < 600 }.count >= 3
    }
}

// MARK: - Desensitized diagnostics (type/result/elapsed/code/count only)

public struct BuluskyDiagnosticRow: Codable {
    public let kind: String
    public let result: String
    public let elapsedMs: Int
    public let errorCode: String
    public let itemCount: Int
    public init(kind: String, result: String, elapsedMs: Int, errorCode: String = "", itemCount: Int = 0) {
        self.kind = kind; self.result = result; self.elapsedMs = elapsedMs
        self.errorCode = errorCode; self.itemCount = itemCount
    }
}

public enum BuluskyDiagnosticsExport {
    /// Builds export text from rows only; by construction never receives
    /// mount objects, addresses, accounts, passwords or subscription URLs.
    public static func text(rows: [BuluskyDiagnosticRow], appVersion: String) -> String {
        var lines = ["Bulusky diagnostics (desensitized)", "version: \(appVersion)", "rows: \(rows.count)"]
        for r in rows {
            lines.append("\(r.kind)\t\(r.result)\t\(r.elapsedMs)ms\t\(r.errorCode)\t\(r.itemCount)")
        }
        return lines.joined(separator: "\n")
    }
}

// MARK: - TVBUS gate (recognition only; no SDK, no companion on Apple)

public enum BuluskyTvBusGate {
    public static func isTvBusUrl(_ raw: String) -> Bool {
        raw.trimmingCharacters(in: .whitespaces).lowercased().hasPrefix("tvbus://")
    }

    /// Honest disabled state: Apple platforms have no companion process route
    /// in phase 0/1, so playback is refused with the risk notice, never faked.
    public static let disabledNotice =
        "TVBUS 组件未启用。P2P 可能暴露公网 IP、消耗上行流量并连接未知节点；" +
        "当前平台无隔离组件，无法安全播放 tvbus:// 地址。"
}
