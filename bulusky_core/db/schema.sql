-- bulusky TV - Cross-platform SQLite 3 Schema (v1)
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS schema_migrations (
    version INTEGER PRIMARY KEY,
    name TEXT NOT NULL,
    applied_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS subscriptions (
    id TEXT PRIMARY KEY,
    name TEXT NOT NULL,
    source_type TEXT NOT NULL CHECK (source_type IN ('m3u_url', 'm3u_local', 'xtream_codes', 'custom')),
    source_url_masked TEXT NOT NULL DEFAULT '',
    epg_url TEXT,
    enabled INTEGER NOT NULL DEFAULT 1,
    auto_refresh_minutes INTEGER NOT NULL DEFAULT 360,
    last_refresh_at TEXT,
    last_status TEXT NOT NULL DEFAULT 'unchecked',
    channel_count INTEGER NOT NULL DEFAULT 0,
    credential_ref TEXT,
    created_at TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS channel_groups (
    id TEXT PRIMARY KEY,
    category TEXT NOT NULL UNIQUE,
    display_name TEXT NOT NULL,
    sort_order INTEGER NOT NULL DEFAULT 0,
    is_protected INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS channels (
    id TEXT PRIMARY KEY,
    channel_key TEXT NOT NULL,
    subscription_id TEXT NOT NULL,
    name TEXT NOT NULL,
    stream_url TEXT NOT NULL,
    tvg_id TEXT,
    tvg_name TEXT,
    logo_url TEXT,
    raw_group TEXT,
    category TEXT NOT NULL DEFAULT 'other',
    category_manual_override INTEGER NOT NULL DEFAULT 0,
    status TEXT NOT NULL DEFAULT 'unchecked',
    status_message TEXT,
    http_headers_json TEXT NOT NULL DEFAULT '{}',
    detected_format TEXT,
    UNIQUE (subscription_id, channel_key),
    FOREIGN KEY (subscription_id) REFERENCES subscriptions(id) ON DELETE CASCADE
);

CREATE INDEX IF NOT EXISTS idx_channels_subscription ON channels(subscription_id);
CREATE INDEX IF NOT EXISTS idx_channels_category ON channels(category);
CREATE INDEX IF NOT EXISTS idx_channels_tvg_id ON channels(tvg_id);

CREATE TABLE IF NOT EXISTS epg_programs (
    id TEXT PRIMARY KEY,
    channel_tvg_id TEXT NOT NULL,
    title TEXT NOT NULL,
    description TEXT,
    category TEXT,
    start_utc TEXT NOT NULL,
    end_utc TEXT NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_epg_lookup ON epg_programs(channel_tvg_id, start_utc, end_utc);

-- Favorites reference stable channel_key so subscription refreshes do not lose favorites.
CREATE TABLE IF NOT EXISTS favorites (
    id TEXT PRIMARY KEY,
    channel_key TEXT NOT NULL UNIQUE,
    subscription_id TEXT,
    channel_name TEXT NOT NULL,
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS playback_history (
    id TEXT PRIMARY KEY,
    channel_key TEXT NOT NULL,
    channel_name TEXT NOT NULL,
    played_at TEXT NOT NULL,
    duration_seconds INTEGER NOT NULL DEFAULT 0,
    last_position_seconds INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_history_played_at ON playback_history(played_at DESC);

CREATE TABLE IF NOT EXISTS user_settings (
    key TEXT PRIMARY KEY,
    value_json TEXT NOT NULL,
    updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS device_pairings (
    session_id TEXT PRIMARY KEY,
    device_id TEXT NOT NULL,
    device_name TEXT NOT NULL,
    platform TEXT NOT NULL,
    pairing_code TEXT NOT NULL,
    token_hash TEXT NOT NULL,
    expires_at TEXT NOT NULL,
    status TEXT NOT NULL CHECK (status IN ('pending', 'authorized', 'expired', 'revoked')),
    created_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS playback_diagnostics (
    id TEXT PRIMARY KEY,
    timestamp TEXT NOT NULL,
    platform TEXT NOT NULL,
    subscription_id TEXT,
    channel_key TEXT,
    error_category TEXT NOT NULL,
    error_code TEXT,
    http_status INTEGER,
    decoder_mode TEXT,
    resolution TEXT,
    video_codec TEXT,
    audio_codec TEXT,
    bitrate_bps INTEGER,
    fps REAL,
    hdr_status TEXT NOT NULL DEFAULT 'sdr',
    dolby_vision_active INTEGER NOT NULL DEFAULT 0,
    summary TEXT NOT NULL,
    recommendations_json TEXT NOT NULL DEFAULT '[]',
    sanitized INTEGER NOT NULL DEFAULT 1
);

CREATE INDEX IF NOT EXISTS idx_diag_platform_time ON playback_diagnostics(platform, timestamp DESC);

CREATE TABLE IF NOT EXISTS video_capabilities (
    platform TEXT NOT NULL,
    device_model TEXT NOT NULL,
    os_version TEXT NOT NULL,
    max_width INTEGER NOT NULL,
    max_height INTEGER NOT NULL,
    hardware_decode_supported INTEGER NOT NULL DEFAULT 1,
    supported_video_codecs_json TEXT NOT NULL,
    supported_audio_codecs_json TEXT NOT NULL,
    supported_hdr_types_json TEXT NOT NULL,
    display_supports_hdr INTEGER NOT NULL DEFAULT 0,
    hdmi_output_capable INTEGER NOT NULL DEFAULT 0,
    PRIMARY KEY (platform, device_model, os_version)
);

CREATE TABLE IF NOT EXISTS playback_quality_settings (
    profile_id TEXT PRIMARY KEY,
    quality_preset TEXT NOT NULL DEFAULT 'auto',
    dolby_vision_mode TEXT NOT NULL DEFAULT 'auto',
    prefer_hardware_decode INTEGER NOT NULL DEFAULT 1,
    auto_bitrate_fallback INTEGER NOT NULL DEFAULT 1,
    aspect_ratio TEXT NOT NULL DEFAULT 'fit',
    updated_at TEXT NOT NULL
);

INSERT OR IGNORE INTO schema_migrations (version, name, applied_at)
VALUES (1, 'initial_bulusky_core_schema', '2026-12-22T00:00:00Z');
