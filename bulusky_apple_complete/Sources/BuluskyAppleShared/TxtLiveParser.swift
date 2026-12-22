import Foundation

public struct TxtLiveChannel: Equatable, Hashable, Sendable {
    public let name: String
    public let url: String
    public let group: String

    public init(name: String, url: String, group: String = "默认分组") {
        self.name = name
        self.url = url
        self.group = group
    }
}

public enum TxtLiveParser {
    private static func isPlayableURL(_ s: String) -> Bool {
        let lower = s.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        return ["http://", "https://", "rtsp://", "rtmp://", "udp://", "rtp://"].contains { lower.hasPrefix($0) }
    }

    public static func parse(_ rawText: String) -> [TxtLiveChannel] {
        let cleaned = rawText.hasPrefix("\u{FEFF}") ? String(rawText.dropFirst()) : rawText
        var currentGroup = "默认分组"
        var channels: [TxtLiveChannel] = []
        var seen = Set<String>()

        for rawLine in cleaned.components(separatedBy: .newlines) {
            let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
            if line.isEmpty || line.hasPrefix("//") || (line.hasPrefix("#") && !line.lowercased().contains("#genre#")) {
                continue
            }
            let norm = line.replacingOccurrences(of: "，", with: ",")
            guard let commaIdx = norm.firstIndex(of: ",") else { continue }
            let name = norm[..<commaIdx].trimmingCharacters(in: .whitespacesAndNewlines)
            let value = norm[norm.index(after: commaIdx)...].trimmingCharacters(in: .whitespacesAndNewlines)

            if value.lowercased() == "#genre#" {
                currentGroup = name.isEmpty ? "默认分组" : name
                continue
            }

            for part in value.components(separatedBy: "#") {
                let url = part.trimmingCharacters(in: .whitespacesAndNewlines)
                guard isPlayableURL(url) else { continue }
                let key = "\(name)|\(url)"
                guard !seen.contains(key) else { continue }
                seen.insert(key)
                channels.append(TxtLiveChannel(name: name.isEmpty ? url : name, url: url, group: currentGroup))
            }
        }
        return channels
    }
}
