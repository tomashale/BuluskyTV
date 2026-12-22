import Foundation

public enum M3uParser {
    private static let supportedSchemes: Set<String> = ["http", "https", "rtsp", "rtmp", "file"]

    public static func parse(content: String, subscriptionId: String) -> ([Channel], ImportReport) {
        let cleaned = content.replacingOccurrences(of: "\u{FEFF}", with: "")
        let head = String(cleaned.prefix(2048)).lowercased()
        if head.contains("#ext-x-stream-inf") || head.contains("#ext-x-targetduration") {
            let fmt = head.contains("#ext-x-stream-inf") ? "hls_master" : "hls_media"
            return ([], ImportReport(
                subscriptionId: subscriptionId,
                detectedFormat: fmt,
                totalEntries: 0,
                parsedChannels: 0,
                skippedInvalid: 0,
                duplicateCount: 0,
                epgUrl: nil,
                issues: [ImportIssue(lineNumber: 1, reason: "输入为 HLS 视频播放清单，不是 M3U 频道列表。", rawSnippet: "")]
            ))
        }

        var channels: [Channel] = []
        var issues: [ImportIssue] = []
        var seenKeys = Set<String>()
        var epgUrl: String?
        var pendingAttrs: [String: String] = [:]
        var pendingName = ""
        var pendingHeaders: [String: String] = [:]
        var pendingLine = 0
        var total = 0
        var skipped = 0
        var duplicates = 0

        for (zeroIdx, rawLine) in cleaned.components(separatedBy: .newlines).enumerated() {
            let lineNo = zeroIdx + 1
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !line.isEmpty else { continue }

            if line.uppercased().hasPrefix("#EXTM3U") {
                if let match = extractFirstMatch(in: line, pattern: "(?:x-tvg-url|url-tvg)\\s*=\\s*\"([^\"]+)\"") {
                    epgUrl = match
                }
                continue
            }
            if line.uppercased().hasPrefix("#EXTINF:") {
                total += 1
                let body = String(line.dropFirst("#EXTINF:".count))
                let parts = splitExtInf(body)
                pendingName = parts.name
                pendingAttrs = parseAttributes(parts.meta)
                pendingHeaders = [:]
                pendingLine = lineNo
                continue
            }
            if line.uppercased().hasPrefix("#EXTVLCOPT:") {
                let opt = String(line.dropFirst("#EXTVLCOPT:".count))
                let kv = opt.split(separator: "=", maxSplits: 1).map { String($0).trimmingCharacters(in: .whitespaces) }
                if kv.count == 2 {
                    switch kv[0].lowercased() {
                    case "http-user-agent": pendingHeaders["User-Agent"] = kv[1]
                    case "http-referrer": pendingHeaders["Referer"] = kv[1]
                    case "http-cookie": pendingHeaders["Cookie"] = kv[1]
                    default: break
                    }
                }
                continue
            }
            if line.hasPrefix("#") { continue }

            let urlParts = line.split(separator: "|", maxSplits: 1).map { String($0).trimmingCharacters(in: .whitespaces) }
            let rawUrl = urlParts[0]
            guard let url = URL(string: rawUrl.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed.union(.urlPathAllowed).union(.urlFragmentAllowed).union(.init(charactersIn: ":/?&=%+"))) ?? rawUrl),
                  let scheme = url.scheme?.lowercased(),
                  supportedSchemes.contains(scheme) else {
                skipped += 1
                issues.append(ImportIssue(lineNumber: pendingLine > 0 ? pendingLine : lineNo, reason: "无效或不支持的播放地址", rawSnippet: String(rawUrl.prefix(120))))
                pendingAttrs = [:]
                pendingHeaders = [:]
                continue
            }

            let name = !pendingName.isEmpty ? pendingName : (pendingAttrs["tvg-name"] ?? "Channel \(total)")
            let tvgId = pendingAttrs["tvg-id"]
            let rawGroup = pendingAttrs["group-title"]
            let category = ChannelClassifier.classify(name: name, rawGroup: rawGroup)
            let key = String(SecurityStore.sha256Hex((tvgId ?? name).lowercased()).prefix(16))
            if seenKeys.contains(key) { duplicates += 1 }
            seenKeys.insert(key)

            let chId = String(SecurityStore.sha256Hex("\(subscriptionId):\(lineNo):\(rawUrl)").prefix(16))
            channels.append(Channel(
                id: chId,
                channelKey: key,
                subscriptionId: subscriptionId,
                name: name,
                streamUrl: url.absoluteString,
                tvgId: tvgId,
                tvgName: pendingAttrs["tvg-name"],
                logoUrl: pendingAttrs["tvg-logo"],
                rawGroup: rawGroup,
                category: category,
                categoryManualOverride: false,
                status: .unchecked,
                statusMessage: nil,
                httpHeaders: pendingHeaders,
                detectedFormat: detectFormat(url.path)
            ))
            pendingAttrs = [:]
            pendingHeaders = [:]
            pendingName = ""
        }

        return (channels, ImportReport(
            subscriptionId: subscriptionId,
            detectedFormat: "m3u_playlist",
            totalEntries: total,
            parsedChannels: channels.count,
            skippedInvalid: skipped,
            duplicateCount: duplicates,
            epgUrl: epgUrl,
            issues: issues
        ))
    }

    private static func splitExtInf(_ body: String) -> (meta: String, name: String) {
        var inQuotes = false
        var splitIndex: String.Index?
        for idx in body.indices {
            if body[idx] == "\"" { inQuotes.toggle() }
            else if body[idx] == "," && !inQuotes { splitIndex = idx }
        }
        guard let idx = splitIndex else { return (body, "") }
        return (String(body[..<idx]), String(body[body.index(after: idx)...]).trimmingCharacters(in: .whitespaces))
    }

    private static func parseAttributes(_ meta: String) -> [String: String] {
        var attrs: [String: String] = [:]
        if let regex = try? NSRegularExpression(pattern: "([A-Za-z0-9_-]+)\\s*=\\s*\"([^\"]*)\"") {
            let range = NSRange(meta.startIndex..<meta.endIndex, in: meta)
            for m in regex.matches(in: meta, range: range) {
                if let kr = Range(m.range(at: 1), in: meta), let vr = Range(m.range(at: 2), in: meta) {
                    attrs[meta[kr].lowercased()] = meta[vr].trimmingCharacters(in: .whitespaces)
                }
            }
        }
        return attrs
    }

    private static func extractFirstMatch(in text: String, pattern: String) -> String? {
        guard let regex = try? NSRegularExpression(pattern: pattern, options: [.caseInsensitive]) else { return nil }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        guard let m = regex.firstMatch(in: text, range: range),
              let vr = Range(m.range(at: 1), in: text) else { return nil }
        return String(text[vr]).trimmingCharacters(in: .whitespaces)
    }

    private static func detectFormat(_ path: String) -> String? {
        let low = path.lowercased()
        if low.hasSuffix(".m3u8") { return "hls" }
        if low.hasSuffix(".mp4") { return "mp4" }
        if low.hasSuffix(".ts") { return "mpeg-ts" }
        if low.hasSuffix(".mkv") { return "mkv" }
        return nil
    }
}
