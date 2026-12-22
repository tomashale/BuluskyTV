from __future__ import annotations

import hashlib
import json
import sqlite3
import unittest
from datetime import datetime, timedelta, timezone
from pathlib import Path
from urllib.parse import parse_qs, urlsplit

from bulusky_core import (
    ChannelCategory,
    DetectedFormat,
    DolbyVisionMode,
    HdrType,
    OtaManifest,
    PairingManager,
    Platform,
    VideoCapability,
    classify_channel,
    classify_http_error,
    detect_content_format,
    diagnose_playback_failure,
    get_now_and_next,
    hash_password,
    parse_m3u_playlist,
    parse_xmltv_safe,
    parse_xtream_streams,
    redact_sensitive_text,
    redact_url,
    resolve_dolby_vision_policy,
    validate_ota_manifest,
    verify_password,
    verify_sha256_digest,
)

ROOT = Path(__file__).resolve().parent.parent


class TestBuluskyCore(unittest.TestCase):
    def test_detect_content_format_ignores_extension(self) -> None:
        m3u_text = (ROOT / "samples" / "sample_channels.m3u").read_text(encoding="utf-8")
        hls_text = (ROOT / "samples" / "sample_hls_media.m3u8").read_text(encoding="utf-8")
        epg_text = (ROOT / "samples" / "sample_epg.xml").read_text(encoding="utf-8")
        xtream_text = (ROOT / "samples" / "sample_xtream.json").read_text(encoding="utf-8")

        self.assertEqual(detect_content_format(m3u_text, "https://x.test/playlist.txt"), DetectedFormat.M3U_PLAYLIST)
        self.assertEqual(detect_content_format(hls_text, "https://x.test/channels.m3u"), DetectedFormat.HLS_MEDIA)
        self.assertEqual(detect_content_format(epg_text, "https://x.test/data.bin"), DetectedFormat.XMLTV_EPG)
        self.assertEqual(detect_content_format(xtream_text), DetectedFormat.XTREAM_JSON)

    def test_m3u_parser_fault_isolation_and_headers(self) -> None:
        m3u_text = (ROOT / "samples" / "sample_channels.m3u").read_text(encoding="utf-8")
        channels, report = parse_m3u_playlist(m3u_text, subscription_id="sub_01")

        self.assertEqual(report.detected_format, DetectedFormat.M3U_PLAYLIST.value)
        self.assertEqual(report.epg_url, "https://example.invalid/epg/guide.xml")
        self.assertEqual(report.parsed_channels, 6)
        self.assertEqual(report.skipped_invalid, 1)
        self.assertEqual(len(report.issues), 1)

        cctv = next(c for c in channels if c.tvg_id == "cctv1")
        self.assertEqual(cctv.category, ChannelCategory.DOMESTIC)
        self.assertEqual(cctv.http_headers.get("User-Agent"), "BuluskyTV/1.0")
        self.assertEqual(cctv.detected_format, "hls")

        tvb = next(c for c in channels if c.tvg_id == "tvb_jade")
        self.assertEqual(tvb.category, ChannelCategory.HK_MO_TW)
        self.assertEqual(tvb.http_headers.get("User-Agent"), "CustomUA/2.0")
        self.assertEqual(tvb.detected_format, "mpeg-ts")
        self.assertIn("%E7%BF%A1%E7%BF%A0%E5%8F%B0", tvb.stream_url)

        adult = next(c for c in channels if c.tvg_id == "adult_01")
        self.assertEqual(adult.category, ChannelCategory.ADULT)

    def test_m3u_parser_rejects_hls_media_playlist(self) -> None:
        hls_text = (ROOT / "samples" / "sample_hls_media.m3u8").read_text(encoding="utf-8")
        channels, report = parse_m3u_playlist(hls_text, subscription_id="sub_hls")
        self.assertEqual(channels, [])
        self.assertEqual(report.detected_format, DetectedFormat.HLS_MEDIA.value)

    def test_xtream_streams_parser(self) -> None:
        raw_streams = json.loads((ROOT / "samples" / "sample_xtream.json").read_text(encoding="utf-8"))
        channels, report = parse_xtream_streams(
            streams=raw_streams,
            subscription_id="sub_xt",
            server_url="https://xt.example.invalid",
            username="demo",
            password="secret",
            categories=[{"category_id": "10", "category_name": "News"}],
        )
        self.assertEqual(report.parsed_channels, 1)
        self.assertEqual(report.skipped_invalid, 1)
        self.assertEqual(channels[0].category, ChannelCategory.NEWS)

    def test_classifier_manual_override(self) -> None:
        self.assertEqual(classify_channel("My Custom Feed", "Misc"), ChannelCategory.OTHER)
        self.assertEqual(
            classify_channel("My Custom Feed", "Misc", manual_category=ChannelCategory.SPORTS),
            ChannelCategory.SPORTS,
        )

    def test_password_hashing_and_redaction(self) -> None:
        hashed = hash_password("MyStrong#Pass123")
        self.assertTrue(hashed.startswith("pbkdf2_sha256$"))
        self.assertNotIn("MyStrong#Pass123", hashed)
        self.assertTrue(verify_password("MyStrong#Pass123", hashed))
        self.assertFalse(verify_password("WrongPass", hashed))

        masked = redact_url("https://user:pass@iptv.example.invalid/live/alice/secret123/45.m3u8?token=abc")
        self.assertNotIn("alice", masked)
        self.assertNotIn("secret123", masked)
        self.assertNotIn("abc", masked)

        safe_log = redact_sensitive_text("Failed loading https://a.test/live/u/p/1.m3u8 password=topsecret")
        self.assertNotIn("topsecret", safe_log)

    def test_xmltv_epg_timezone_and_safe_failure(self) -> None:
        xml_text = (ROOT / "samples" / "sample_epg.xml").read_text(encoding="utf-8")
        programs, warnings = parse_xmltv_safe(xml_text)
        self.assertEqual(len(programs), 2)
        self.assertEqual(warnings, [])

        # 2026-12-22 18:30:00 +0800 == 10:30:00 UTC
        now_utc = datetime(2026, 12, 22, 10, 30, tzinfo=timezone.utc)
        res = get_now_and_next(programs, "cctv1", now_utc=now_utc)
        self.assertIsNotNone(res.current)
        self.assertEqual(res.current.title, "傍晚资讯")
        self.assertIsNotNone(res.next_program)
        self.assertEqual(res.next_program.title, "晚间新闻联播")

        bad_programs, bad_warnings = parse_xmltv_safe("<tv><broken>")
        self.assertEqual(bad_programs, [])
        self.assertTrue(bad_warnings)

    def test_dolby_vision_policy_honest_fallback(self) -> None:
        dv_cap = VideoCapability(
            platform=Platform.ANDROID_TV,
            device_model="TV-Pro",
            os_version="14",
            max_width=3840,
            max_height=2160,
            supported_video_codecs=["h264", "hevc"],
            supported_audio_codecs=["aac", "eac3"],
            supported_hdr_types=[HdrType.SDR, HdrType.HDR10, HdrType.DOLBY_VISION_P8],
            display_supports_hdr=True,
        )
        enabled = resolve_dolby_vision_policy(DolbyVisionMode.AUTO, HdrType.DOLBY_VISION_P8, dv_cap)
        self.assertTrue(enabled.dolby_vision_active)
        self.assertFalse(enabled.fallback_applied)

        turned_off = resolve_dolby_vision_policy(DolbyVisionMode.OFF, HdrType.DOLBY_VISION_P8, dv_cap)
        self.assertFalse(turned_off.dolby_vision_active)
        self.assertEqual(turned_off.output_hdr_type, HdrType.HDR10)

        p7_fallback = resolve_dolby_vision_policy(DolbyVisionMode.ON, HdrType.DOLBY_VISION_P7, dv_cap)
        self.assertFalse(p7_fallback.dolby_vision_active)
        self.assertEqual(p7_fallback.output_hdr_type, HdrType.HDR10)

        sdr_source = resolve_dolby_vision_policy(DolbyVisionMode.ON, HdrType.SDR, dv_cap)
        self.assertFalse(sdr_source.dolby_vision_active)

    def test_ai_diagnostics_and_http_classification(self) -> None:
        auth = classify_http_error(401)
        self.assertEqual(auth["error_category"], "auth_error")
        dns = classify_http_error(None, "DNS lookup failed: NXDOMAIN")
        self.assertEqual(dns["error_category"], "dns_error")

        report = diagnose_playback_failure(
            platform=Platform.WINDOWS,
            error_message="403 on https://host.test/live/user1/pass1/99.m3u8?token=xyz",
            http_status=403,
            video_codec="av1",
            source_hdr=HdrType.DOLBY_VISION_P5,
            dv_mode=DolbyVisionMode.AUTO,
            capability=VideoCapability(
                platform=Platform.WINDOWS,
                device_model="PC",
                os_version="11.0",
                max_width=1920,
                max_height=1080,
                supported_video_codecs=["h264", "hevc"],
                supported_audio_codecs=["aac"],
                supported_hdr_types=[HdrType.SDR],
                display_supports_hdr=False,
            ),
            temperature_celsius=48.0,
        )
        self.assertTrue(report["sanitized"])
        self.assertNotIn("pass1", report["rawErrorSanitized"])
        self.assertNotIn("xyz", report["rawErrorSanitized"])
        self.assertFalse(report["dolbyVisionActive"])
        self.assertEqual(report["hdrStatus"], "sdr")

    def test_pairing_expiry_replay_and_revoke(self) -> None:
        mgr = PairingManager(ttl_seconds=60)
        t0 = datetime(2026, 12, 22, 10, 0, tzinfo=timezone.utc)
        session, qr = mgr.create_session("tv_1", "Living Room TV", Platform.ANDROID_TV, now_utc=t0)
        qs = parse_qs(urlsplit(qr).query)
        raw_token = qs["tok"][0]

        ok, msg = mgr.authorize(session.session_id, session.pairing_code, raw_token, "nonce-1", now_utc=t0)
        self.assertTrue(ok)
        self.assertEqual(msg, "authorized")

        replay_ok, replay_msg = mgr.authorize(session.session_id, session.pairing_code, raw_token, "nonce-1", now_utc=t0)
        self.assertFalse(replay_ok)
        self.assertEqual(replay_msg, "replay_detected")

        exp_ok, exp_msg = mgr.authorize(
            session.session_id,
            session.pairing_code,
            raw_token,
            "nonce-2",
            now_utc=t0 + timedelta(seconds=61),
        )
        self.assertFalse(exp_ok)
        self.assertEqual(exp_msg, "session_expired")

        self.assertTrue(mgr.revoke(session.session_id))
        rev_ok, rev_msg = mgr.authorize(session.session_id, session.pairing_code, raw_token, "nonce-3", now_utc=t0)
        self.assertFalse(rev_ok)
        self.assertEqual(rev_msg, "session_revoked")

    def test_ota_manifest_validation_and_sha256(self) -> None:
        payload = b"nova-release-binary-stub"
        digest = hashlib.sha256(payload).hexdigest()
        self.assertTrue(verify_sha256_digest(payload, digest))

        manifest = OtaManifest(
            platform=Platform.ANDROID_TV,
            version_name="1.2.0",
            version_code=120,
            download_url="https://updates.example.invalid/nova-tv-1.2.0.apk",
            sha256=digest,
            package_name="com.bulusky.tv.tv",
            min_os_version="10.0",
            release_notes="Bug fixes",
            mandatory=False,
            published_at="2026-12-22T00:00:00Z",
        )
        ok, reasons = validate_ota_manifest(manifest, Platform.ANDROID_TV, 100, "14.0")
        self.assertTrue(ok, reasons)

        bad_ok, bad_reasons = validate_ota_manifest(manifest, Platform.IOS, 150, "9.0")
        self.assertFalse(bad_ok)
        self.assertTrue(any("platform_mismatch" in r for r in bad_reasons))
        self.assertTrue(any("os_version_too_low" in r for r in bad_reasons))
        self.assertTrue(any("no_newer_version" in r for r in bad_reasons))

    def test_sqlite_schema_integrity_and_favorite_persistence(self) -> None:
        schema_sql = (ROOT / "db" / "schema.sql").read_text(encoding="utf-8")
        conn = sqlite3.connect(":memory:")
        conn.executescript(schema_sql)

        conn.execute(
            """INSERT INTO subscriptions (id, name, source_type, created_at, updated_at)
               VALUES ('sub1', 'Test Sub', 'm3u_url', '2026-12-22T00:00:00Z', '2026-12-22T00:00:00Z')"""
        )
        conn.execute(
            """INSERT INTO channels (id, channel_key, subscription_id, name, stream_url)
               VALUES ('ch1', 'key_cctv1', 'sub1', 'CCTV-1', 'https://example.invalid/1.m3u8')"""
        )
        conn.execute(
            """INSERT INTO favorites (id, channel_key, subscription_id, channel_name, created_at)
               VALUES ('fav1', 'key_cctv1', 'sub1', 'CCTV-1', '2026-12-22T00:00:00Z')"""
        )
        # Deleting/refreshing subscription cascades channels but preserves favorites.
        conn.execute("DELETE FROM subscriptions WHERE id = 'sub1'")
        ch_count = conn.execute("SELECT COUNT(*) FROM channels").fetchone()[0]
        fav_count = conn.execute("SELECT COUNT(*) FROM favorites").fetchone()[0]
        self.assertEqual(ch_count, 0)
        self.assertEqual(fav_count, 1)
        conn.close()


if __name__ == "__main__":
    unittest.main()
