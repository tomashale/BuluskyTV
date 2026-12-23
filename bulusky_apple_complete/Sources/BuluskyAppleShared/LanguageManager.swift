import Foundation

public enum BuluskyAppLanguage: String, CaseIterable, Codable, Identifiable {
    case autoByIP = "auto_ip"
    case system = "system"
    case zhHans = "zh-Hans"
    case zhHant = "zh-Hant"
    case en = "en"
    case ja = "ja"
    case ko = "ko"
    case de = "de"
    case es = "es"
    case fr = "fr"
    case pt = "pt"
    case ru = "ru"
    case it = "it"

    public var id: String { rawValue }

    public var displayName: String {
        switch self {
        case .autoByIP: return "自动（根据 IP）"
        case .system: return "跟随系统"
        case .zhHans: return "简体中文"
        case .zhHant: return "繁體中文"
        case .en: return "English"
        case .ja: return "日本語"
        case .ko: return "한국어"
        case .de: return "Deutsch"
        case .es: return "Español"
        case .fr: return "Français"
        case .pt: return "Português"
        case .ru: return "Русский"
        case .it: return "Italiano"
        }
    }
}

public final class BuluskyLanguageManager: ObservableObject {
    public static let shared = BuluskyLanguageManager()

    private let prefKey = "bulusky.language.selection"
    private let resolvedKey = "bulusky.language.resolved_ip"

    @Published public var selectedLanguage: BuluskyAppLanguage {
        didSet {
            UserDefaults.standard.set(selectedLanguage.rawValue, forKey: prefKey)
            if selectedLanguage != .autoByIP {
                effectiveLocaleIdentifier = Self.resolveStatic(selectedLanguage)
            }
        }
    }

    @Published public private(set) var effectiveLocaleIdentifier: String

    private init() {
        let savedRaw = UserDefaults.standard.string(forKey: prefKey) ?? BuluskyAppLanguage.autoByIP.rawValue
        let saved = BuluskyAppLanguage(rawValue: savedRaw) ?? .autoByIP
        self.selectedLanguage = saved
        if saved == .autoByIP, let cached = UserDefaults.standard.string(forKey: resolvedKey) {
            self.effectiveLocaleIdentifier = cached
        } else {
            self.effectiveLocaleIdentifier = Self.resolveStatic(saved)
        }
    }

    public static func mapCountryCode(_ code: String) -> String {
        switch code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "CN": return "zh-Hans"
        case "TW", "HK", "MO": return "zh-Hant"
        case "JP": return "ja"
        case "KR": return "ko"
        case "DE", "AT", "CH", "LI", "LU": return "de"
        case "ES", "MX", "AR", "CO", "CL", "PE", "VE", "EC", "GT", "CU", "BO", "DO", "HN", "PY", "SV", "NI", "CR", "PA", "UY": return "es"
        case "FR", "BE", "MC": return "fr"
        case "PT", "BR", "AO", "MZ": return "pt"
        case "RU", "BY", "KZ": return "ru"
        case "IT", "SM": return "it"
        default: return "en"
        }
    }

    private static func resolveStatic(_ lang: BuluskyAppLanguage) -> String {
        switch lang {
        case .autoByIP, .system:
            return Locale.preferredLanguages.first ?? "en"
        default:
            return lang.rawValue
        }
    }

    /// 首次启动或用户选择“自动（根据 IP）”时调用
    @MainActor
    public func refreshByIPIfNeeded() async {
        guard selectedLanguage == .autoByIP else { return }
        guard let url = URL(string: "https://ipapi.co/country/") else { return }
        var req = URLRequest(url: url)
        req.timeoutInterval = 5
        do {
            let (data, resp) = try await URLSession.shared.data(for: req)
            guard let http = resp as? HTTPURLResponse, (200...299).contains(http.statusCode),
                  let code = String(data: data, encoding: .utf8), !code.isEmpty else {
                return
            }
            let mapped = Self.mapCountryCode(code)
            UserDefaults.standard.set(mapped, forKey: resolvedKey)
            self.effectiveLocaleIdentifier = mapped
        } catch {
            // 网络超时或离线时保持当前/系统语言，不阻塞启动
        }
    }
}
