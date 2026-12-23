import Foundation

/// Bulusky TV Apple 三端（iOS / iPadOS / macOS）自动清理缓存工具
/// 仅操作 Caches 目录与 URLCache，不触碰 Documents、Application Support 或 Keychain。
public enum CacheCleaner {
    public static let maxBytesMobile: Int64 = 150 * 1024 * 1024   // 150 MB
    public static let maxBytesDesktop: Int64 = 300 * 1024 * 1024  // 300 MB
    public static let ttlSeconds: TimeInterval = 48 * 3600        // 48 小时

    public struct CleanResult: Sendable {
        public let removedFiles: Int
        public let freedBytes: Int64
        public let remainingBytes: Int64
    }

    public static var cacheDirectory: URL? {
        FileManager.default.urls(for: .cachesDirectory, in: .userDomainMask).first
    }

    public static func currentCacheSizeBytes() -> Int64 {
        guard let dir = cacheDirectory else { return 0 }
        return collectFiles(in: dir).reduce(0) { $0 + $1.size }
    }

    @discardableResult
    public static func autoClean(
        maxBytes: Int64 = {
            #if os(macOS)
            return maxBytesDesktop
            #else
            return maxBytesMobile
            #endif
        }(),
        ttl: TimeInterval = ttlSeconds
    ) -> CleanResult {
        guard let dir = cacheDirectory else {
            return CleanResult(removedFiles: 0, freedBytes: 0, remainingBytes: 0)
        }
        let fm = FileManager.default
        let now = Date()
        let items = collectFiles(in: dir)

        var removed = 0
        var freed: Int64 = 0
        var remaining: [(url: URL, size: Int64, modified: Date)] = []

        for item in items {
            if ttl > 0 && now.timeIntervalSince(item.modified) > ttl {
                if (try? fm.removeItem(at: item.url)) != nil {
                    removed += 1
                    freed += item.size
                    continue
                }
            }
            remaining.append(item)
        }

        var total = remaining.reduce(0) { $0 + $1.size }
        let target = Int64(Double(maxBytes) * 0.85)
        if total > maxBytes {
            remaining.sort { $0.modified < $1.modified }
            for item in remaining {
                if total <= target { break }
                if (try? fm.removeItem(at: item.url)) != nil {
                    total -= item.size
                    removed += 1
                    freed += item.size
                }
            }
            URLCache.shared.removeAllCachedResponses()
        }

        return CleanResult(
            removedFiles: removed,
            freedBytes: freed,
            remainingBytes: max(0, total)
        )
    }

    @discardableResult
    public static func clearAll() -> CleanResult {
        URLCache.shared.removeAllCachedResponses()
        return autoClean(maxBytes: 0, ttl: 0)
    }

    private static func collectFiles(in dir: URL) -> [(url: URL, size: Int64, modified: Date)] {
        let fm = FileManager.default
        guard let enumerator = fm.enumerator(
            at: dir,
            includingPropertiesForKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey],
            options: [.skipsHiddenFiles]
        ) else { return [] }

        var list: [(URL, Int64, Date)] = []
        for case let fileURL as URL in enumerator {
            guard let values = try? fileURL.resourceValues(
                forKeys: [.isRegularFileKey, .fileSizeKey, .contentModificationDateKey]
            ), values.isRegularFile == true else { continue }
            let size = Int64(values.fileSize ?? 0)
            let modified = values.contentModificationDate ?? .distantPast
            list.append((fileURL, size, modified))
        }
        return list
    }
}
