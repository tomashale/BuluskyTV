import Foundation
import BuluskyCore

/// 2. 高级 AI 引擎配置（自带 Key / 自定义 Base URL，兼容 OpenAI / Gemini / DeepSeek / Ollama）
public struct BuluskyAIConfig: Codable, Equatable {
    public var enabled: Bool
    public var baseURL: String
    public var apiKey: String
    public var model: String

    public init(
        enabled: Bool = false,
        baseURL: String = "https://api.openai.com/v1",
        apiKey: String = "",
        model: String = "gpt-4o-mini"
    ) {
        self.enabled = enabled
        self.baseURL = baseURL
        self.apiKey = apiKey
        self.model = model
    }

    private static let storageKey = "bulusky.ai.byok.config"

    private static let keychainAccount = "ai_byok_api_key"

    public static func load() -> BuluskyAIConfig {
        guard let data = UserDefaults.standard.data(forKey: storageKey),
              var cfg = try? JSONDecoder().decode(BuluskyAIConfig.self, from: data) else {
            return BuluskyAIConfig()
        }
        if let stored = SecurityStore.readSecret(account: keychainAccount), !stored.isEmpty {
            cfg.apiKey = stored
        } else if !cfg.apiKey.isEmpty {
            // Migrate legacy plaintext key out of UserDefaults, then scrub it.
            _ = SecurityStore.saveSecret(account: keychainAccount, secret: cfg.apiKey)
            cfg.save()
        }
        return cfg
    }

    public func save() {
        if apiKey.isEmpty {
            SecurityStore.deleteSecret(account: Self.keychainAccount)
        } else {
            _ = SecurityStore.saveSecret(account: Self.keychainAccount, secret: apiKey)
        }
        var scrubbed = self
        scrubbed.apiKey = ""
        if let data = try? JSONEncoder().encode(scrubbed) {
            UserDefaults.standard.set(data, forKey: Self.storageKey)
        }
    }
}

public enum BuluskyAdvancedAIClient {
    /// 调用自定义 OpenAI 兼容接口；未启用或无 Key 时返回 nil（调用方无缝降级到本地规则）
    public static func chat(prompt: String, system: String = "你是 Bulusky TV 影音助手，请简短精准回答。") async -> String? {
        let cfg = BuluskyAIConfig.load()
        guard cfg.enabled,
              !cfg.apiKey.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty,
              let url = URL(string: cfg.baseURL.trimmingCharacters(in: CharacterSet(charactersIn: "/")) + "/chat/completions") else {
            return nil
        }

        var req = URLRequest(url: url)
        req.httpMethod = "POST"
        req.timeoutInterval = 20
        req.setValue("application/json", forHTTPHeaderField: "Content-Type")
        req.setValue("Bearer \(cfg.apiKey)", forHTTPHeaderField: "Authorization")

        let body: [String: Any] = [
            "model": cfg.model,
            "messages": [
                ["role": "system", "content": system],
                ["role": "user", "content": prompt]
            ],
            "temperature": 0.2
        ]
        req.httpBody = try? JSONSerialization.data(withJSONObject: body)

        do {
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                  let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
                  let choices = json["choices"] as? [[String: Any]],
                  let msg = choices.first?["message"] as? [String: Any],
                  let content = msg["content"] as? String else {
                return nil
            }
            return content
        } catch {
            return nil
        }
    }
}

/// 3. 按需下载离线模型包管理器（不影响基础安装包体积）
public struct BuluskyOfflineModelItem: Identifiable, Hashable {
    public let id: String
    public let name: String
    public let description: String
    public let sizeLabel: String
    public let downloadURL: String
    public let fileName: String
}

public enum BuluskyOfflineModelManager {
    public static let catalog: [BuluskyOfflineModelItem] = [
        BuluskyOfflineModelItem(
            id: "whisper-tiny-q5",
            name: "离线字幕包（轻量版）",
            description: "Whisper Tiny 量化模型，适合老设备/快速实时字幕",
            sizeLabel: "~31 MB",
            downloadURL: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
            fileName: "ggml-tiny-q5_1.bin"
        ),
        BuluskyOfflineModelItem(
            id: "whisper-base-q5",
            name: "离线字幕包（均衡版）",
            description: "Whisper Base 量化模型，识别准确率更高",
            sizeLabel: "~57 MB",
            downloadURL: "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
            fileName: "ggml-base-q5_1.bin"
        )
    ]

    public static var modelsDirectory: URL {
        let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first!
        let dir = base.appendingPathComponent("BuluskyAIModels", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir
    }

    public static func localURL(for item: BuluskyOfflineModelItem) -> URL {
        modelsDirectory.appendingPathComponent(item.fileName)
    }

    public static func isDownloaded(_ item: BuluskyOfflineModelItem) -> Bool {
        FileManager.default.fileExists(atPath: localURL(for: item).path)
    }

    public static func delete(_ item: BuluskyOfflineModelItem) {
        try? FileManager.default.removeItem(at: localURL(for: item))
    }

    public static func download(_ item: BuluskyOfflineModelItem) async throws -> URL {
        guard let url = URL(string: item.downloadURL) else { throw URLError(.badURL) }
        let (tmpURL, resp) = try await URLSession.shared.download(from: url)
        guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode) else {
            throw URLError(.badServerResponse)
        }
        let dest = localURL(for: item)
        try? FileManager.default.removeItem(at: dest)
        try FileManager.default.moveItem(at: tmpURL, to: dest)
        return dest
    }
}
