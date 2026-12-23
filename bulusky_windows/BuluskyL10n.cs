using System.Collections.Generic;

namespace BuluskyTV.Windows.I18n
{
    public static class BuluskyL10n
    {
        private static readonly Dictionary<string, Dictionary<string, string>> Table = new()
        {
            ["zh-Hans"] = new Dictionary<string, string>
            {
                ["home"] = "首页",
                ["live"] = "直播",
                ["movies"] = "电影",
                ["library"] = "媒体库",
                ["search"] = "搜索",
                ["settings"] = "设置",
                ["language"] = "语言",
                ["auto_ip"] = "自动（根据 IP）",
                ["follow_system"] = "跟随系统",
                ["favorites"] = "收藏",
                ["history"] = "历史",
                ["sources"] = "片源",
                ["play"] = "播放",
                ["switch_source"] = "切换线路",
                ["subtitles"] = "字幕",
                ["clear_cache"] = "清理缓存",
                ["ai_engine"] = "高级 AI 引擎",
                ["offline_models"] = "离线模型包"
            },
            ["zh-Hant"] = new Dictionary<string, string>
            {
                ["home"] = "首頁",
                ["live"] = "直播",
                ["movies"] = "電影",
                ["library"] = "媒體庫",
                ["search"] = "搜尋",
                ["settings"] = "設定",
                ["language"] = "語言",
                ["auto_ip"] = "自動（根據 IP）",
                ["follow_system"] = "跟隨系統",
                ["favorites"] = "收藏",
                ["history"] = "歷史",
                ["sources"] = "片源",
                ["play"] = "播放",
                ["switch_source"] = "切換線路",
                ["subtitles"] = "字幕",
                ["clear_cache"] = "清理快取",
                ["ai_engine"] = "進階 AI 引擎",
                ["offline_models"] = "離線模型包"
            },
            ["en"] = new Dictionary<string, string>
            {
                ["home"] = "Home",
                ["live"] = "Live",
                ["movies"] = "Movies",
                ["library"] = "Library",
                ["search"] = "Search",
                ["settings"] = "Settings",
                ["language"] = "Language",
                ["auto_ip"] = "Auto (by IP)",
                ["follow_system"] = "Follow System",
                ["favorites"] = "Favorites",
                ["history"] = "History",
                ["sources"] = "Sources",
                ["play"] = "Play",
                ["switch_source"] = "Switch Source",
                ["subtitles"] = "Subtitles",
                ["clear_cache"] = "Clear Cache",
                ["ai_engine"] = "Advanced AI Engine",
                ["offline_models"] = "Offline Models"
            },
            ["ja"] = new Dictionary<string, string>
            {
                ["home"] = "ホーム",
                ["live"] = "ライブ",
                ["movies"] = "映画",
                ["library"] = "ライブラリ",
                ["search"] = "検索",
                ["settings"] = "設定",
                ["language"] = "言語",
                ["auto_ip"] = "自動（IP 基準）",
                ["follow_system"] = "システムに従う",
                ["favorites"] = "お気に入り",
                ["history"] = "履歴",
                ["sources"] = "ソース",
                ["play"] = "再生",
                ["switch_source"] = "回線切替",
                ["subtitles"] = "字幕",
                ["clear_cache"] = "キャッシュ削除",
                ["ai_engine"] = "高度な AI エンジン",
                ["offline_models"] = "オフラインモデル"
            },
            ["ko"] = new Dictionary<string, string>
            {
                ["home"] = "홈",
                ["live"] = "라이브",
                ["movies"] = "영화",
                ["library"] = "라이브러리",
                ["search"] = "검색",
                ["settings"] = "설정",
                ["language"] = "언어",
                ["auto_ip"] = "자동 (IP 기준)",
                ["follow_system"] = "시스템 설정",
                ["favorites"] = "즐겨찾기",
                ["history"] = "기록",
                ["sources"] = "소스",
                ["play"] = "재생",
                ["switch_source"] = "소스 전환",
                ["subtitles"] = "자막",
                ["clear_cache"] = "캐시 삭제",
                ["ai_engine"] = "고급 AI 엔진",
                ["offline_models"] = "오프라인 모델"
            },
            ["de"] = new Dictionary<string, string>
            {
                ["home"] = "Startseite",
                ["live"] = "Live",
                ["movies"] = "Filme",
                ["library"] = "Mediathek",
                ["search"] = "Suche",
                ["settings"] = "Einstellungen",
                ["language"] = "Sprache",
                ["auto_ip"] = "Automatisch (IP)",
                ["follow_system"] = "Systemstandard",
                ["favorites"] = "Favoriten",
                ["history"] = "Verlauf",
                ["sources"] = "Quellen",
                ["play"] = "Abspielen",
                ["switch_source"] = "Quelle wechseln",
                ["subtitles"] = "Untertitel",
                ["clear_cache"] = "Cache leeren",
                ["ai_engine"] = "Erweiterte KI-Engine",
                ["offline_models"] = "Offline-Modelle"
            },
            ["es"] = new Dictionary<string, string>
            {
                ["home"] = "Inicio",
                ["live"] = "En vivo",
                ["movies"] = "Películas",
                ["library"] = "Biblioteca",
                ["search"] = "Buscar",
                ["settings"] = "Ajustes",
                ["language"] = "Idioma",
                ["auto_ip"] = "Automático (IP)",
                ["follow_system"] = "Predeterminado",
                ["favorites"] = "Favoritos",
                ["history"] = "Historial",
                ["sources"] = "Fuentes",
                ["play"] = "Reproducir",
                ["switch_source"] = "Cambiar fuente",
                ["subtitles"] = "Subtítulos",
                ["clear_cache"] = "Limpiar caché",
                ["ai_engine"] = "Motor IA avanzado",
                ["offline_models"] = "Modelos sin conexión"
            },
            ["fr"] = new Dictionary<string, string>
            {
                ["home"] = "Accueil",
                ["live"] = "Direct",
                ["movies"] = "Films",
                ["library"] = "Médiathèque",
                ["search"] = "Rechercher",
                ["settings"] = "Paramètres",
                ["language"] = "Langue",
                ["auto_ip"] = "Automatique (IP)",
                ["follow_system"] = "Système",
                ["favorites"] = "Favoris",
                ["history"] = "Historique",
                ["sources"] = "Sources",
                ["play"] = "Lire",
                ["switch_source"] = "Changer de source",
                ["subtitles"] = "Sous-titres",
                ["clear_cache"] = "Vider le cache",
                ["ai_engine"] = "Moteur IA avancé",
                ["offline_models"] = "Modèles hors ligne"
            },
            ["pt"] = new Dictionary<string, string>
            {
                ["home"] = "Início",
                ["live"] = "Ao vivo",
                ["movies"] = "Filmes",
                ["library"] = "Biblioteca",
                ["search"] = "Buscar",
                ["settings"] = "Configurações",
                ["language"] = "Idioma",
                ["auto_ip"] = "Automático (IP)",
                ["follow_system"] = "Sistema",
                ["favorites"] = "Favoritos",
                ["history"] = "Histórico",
                ["sources"] = "Fontes",
                ["play"] = "Reproduzir",
                ["switch_source"] = "Trocar fonte",
                ["subtitles"] = "Legendas",
                ["clear_cache"] = "Limpar cache",
                ["ai_engine"] = "Motor IA avançado",
                ["offline_models"] = "Modelos offline"
            },
            ["ru"] = new Dictionary<string, string>
            {
                ["home"] = "Главная",
                ["live"] = "Эфир",
                ["movies"] = "Фильмы",
                ["library"] = "Медиатека",
                ["search"] = "Поиск",
                ["settings"] = "Настройки",
                ["language"] = "Язык",
                ["auto_ip"] = "Авто (по IP)",
                ["follow_system"] = "Как в системе",
                ["favorites"] = "Избранное",
                ["history"] = "История",
                ["sources"] = "Источники",
                ["play"] = "Смотреть",
                ["switch_source"] = "Сменить поток",
                ["subtitles"] = "Субтитры",
                ["clear_cache"] = "Очистить кэш",
                ["ai_engine"] = "Расширенный ИИ",
                ["offline_models"] = "Офлайн-модели"
            },
            ["it"] = new Dictionary<string, string>
            {
                ["home"] = "Home",
                ["live"] = "Diretta",
                ["movies"] = "Film",
                ["library"] = "Libreria",
                ["search"] = "Cerca",
                ["settings"] = "Impostazioni",
                ["language"] = "Lingua",
                ["auto_ip"] = "Automatico (IP)",
                ["follow_system"] = "Sistema",
                ["favorites"] = "Preferiti",
                ["history"] = "Cronologia",
                ["sources"] = "Fonti",
                ["play"] = "Riproduci",
                ["switch_source"] = "Cambia fonte",
                ["subtitles"] = "Sottotitoli",
                ["clear_cache"] = "Svuota cache",
                ["ai_engine"] = "Motore IA avanzato",
                ["offline_models"] = "Modelli offline"
            }
        };

        public static string T(string key)
        {
            var raw = BuluskyLanguageManager.GetEffectiveLanguageTag();
            var normalized = raw.StartsWith("zh-Hans") || raw.StartsWith("zh-CN") ? "zh-Hans"
                : raw.StartsWith("zh-Hant") || raw.StartsWith("zh-TW") || raw.StartsWith("zh-HK") ? "zh-Hant"
                : raw.Length >= 2 ? raw[..2].ToLowerInvariant() : "en";

            if (Table.TryGetValue(normalized, out var map) && map.TryGetValue(key, out var val))
                return val;
            return Table["en"].TryGetValue(key, out var fallback) ? fallback : key;
        }
    }
}
