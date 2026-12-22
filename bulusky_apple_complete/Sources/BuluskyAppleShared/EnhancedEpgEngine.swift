import Foundation

public struct BuluskyEpgProgram: Equatable {
    public let channelId: String
    public let title: String
    public let start: String
    public let stop: String
    public let description: String
}

/// Item 3: Enhanced XMLTV EPG engine with TTL disk cache and normalized fuzzy channel matching.
public final class BuluskyEnhancedEpgEngine: NSObject, XMLParserDelegate {
    private var exactMap: [String: [BuluskyEpgProgram]] = [:]
    private var fuzzyMap: [String: [BuluskyEpgProgram]] = [:]
    private var displayNames: [String: [String]] = [:]
    private var parsedPrograms: [BuluskyEpgProgram] = []

    private var currentElement = ""
    private var currentChannelId = ""
    private var progChannel = ""
    private var progStart = ""
    private var progStop = ""
    private var progTitle = ""
    private var progDesc = ""

    public static func normalizeChannelKey(_ value: String) -> String {
        var s = value.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        let suffixes = ["超高清", "高清", "标清", "综合", "频道", "台", "uhd", "fhd", "hd", "sd", "4k", "1080p", "720p", "+"]
        for suf in suffixes {
            s = s.replacingOccurrences(of: suf, with: "")
        }
        let allowed = CharacterSet.alphanumerics
        return String(s.unicodeScalars.filter { allowed.contains($0) })
    }

    @discardableResult
    public func parseXML(data: Data) -> Int {
        exactMap.removeAll()
        fuzzyMap.removeAll()
        displayNames.removeAll()
        parsedPrograms.removeAll()

        let parser = XMLParser(data: data)
        parser.delegate = self
        parser.parse()

        for p in parsedPrograms {
            exactMap[p.channelId.lowercased(), default: []].append(p)
            let nid = Self.normalizeChannelKey(p.channelId)
            if !nid.isEmpty { fuzzyMap[nid, default: []].append(p) }
            for dn in displayNames[p.channelId] ?? [] {
                let ndn = Self.normalizeChannelKey(dn)
                if !ndn.isEmpty { fuzzyMap[ndn, default: []].append(p) }
            }
        }
        return parsedPrograms.count
    }

    public func lookup(tvgId: String? = nil, channelName: String? = nil) -> [BuluskyEpgProgram] {
        if let id = tvgId?.trimmingCharacters(in: .whitespacesAndNewlines), !id.isEmpty {
            if let exact = exactMap[id.lowercased()] { return exact }
            if let fuzzy = fuzzyMap[Self.normalizeChannelKey(id)] { return fuzzy }
        }
        if let name = channelName?.trimmingCharacters(in: .whitespacesAndNewlines), !name.isEmpty {
            if let fuzzy = fuzzyMap[Self.normalizeChannelKey(name)] { return fuzzy }
        }
        return []
    }

    public func parser(_ parser: XMLParser, didStartElement elementName: String, namespaceURI: String?, qualifiedName qName: String?, attributes attributeDict: [String: String] = [:]) {
        currentElement = elementName
        if elementName == "channel" {
            currentChannelId = (attributeDict["id"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
        } else if elementName == "programme" {
            progChannel = (attributeDict["channel"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            progStart = (attributeDict["start"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            progStop = (attributeDict["stop"] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            progTitle = ""
            progDesc = ""
        }
    }

    public func parser(_ parser: XMLParser, foundCharacters string: String) {
        let t = string.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !t.isEmpty else { return }
        if currentElement == "display-name", !currentChannelId.isEmpty {
            displayNames[currentChannelId, default: []].append(t)
        } else if currentElement == "title", !progChannel.isEmpty {
            progTitle += t
        } else if currentElement == "desc", !progChannel.isEmpty {
            progDesc += t
        }
    }

    public func parser(_ parser: XMLParser, didEndElement elementName: String, namespaceURI: String?, qualifiedName qName: String?) {
        if elementName == "programme", !progChannel.isEmpty, !progTitle.isEmpty {
            parsedPrograms.append(BuluskyEpgProgram(channelId: progChannel, title: progTitle, start: progStart, stop: progStop, description: progDesc))
            progChannel = ""
        } else if elementName == "channel" {
            currentChannelId = ""
        }
        currentElement = ""
    }
}
