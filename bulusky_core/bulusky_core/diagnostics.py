from __future__ import annotations

from dataclasses import dataclass, field
from datetime import datetime, timezone
from typing import Any, Dict, List, Optional

from .models import ChannelStatus, DolbyVisionMode, HdrType, Platform, VideoCapability
from .security import redact_sensitive_text


@dataclass
class DolbyVisionPolicyResult:
    requested_mode: DolbyVisionMode
    dolby_vision_active: bool
    output_hdr_type: HdrType
    reason: str
    fallback_applied: bool


def classify_http_error(http_status: Optional[int], error_text: str = "") -> Tuple_result:
    """Separate HTTP auth failures, server faults, rate limits, and network/TLS/DNS issues."""
    low = (error_text or "").lower()
    if http_status in (401, 403):
        return {
            "status": ChannelStatus.AUTH_FAILED.value,
            "error_category": "auth_error",
            "reason": f"HTTP {http_status}: 认证失败或被源站拒绝访问（请检查账号密码、Referer、User-Agent 或 Cookie）。",
        }
    if http_status == 404:
        return {
            "status": ChannelStatus.CHECK_FAILED.value,
            "error_category": "not_found",
            "reason": "HTTP 404: 频道或播放列表地址不存在。",
        }
    if http_status == 429:
        return {
            "status": ChannelStatus.TEMPORARILY_UNREACHABLE.value,
            "error_category": "rate_limited",
            "reason": "HTTP 429: 请求过于频繁，源站临时限流。",
        }
    if http_status in (500, 502, 503, 504):
        return {
            "status": ChannelStatus.TEMPORARILY_UNREACHABLE.value,
            "error_category": "server_error",
            "reason": f"HTTP {http_status}: 源站服务器暂时异常。",
        }
    if http_status in (301, 302, 307, 308):
        return {
            "status": ChannelStatus.TEMPORARILY_UNREACHABLE.value,
            "error_category": "redirect_unresolved",
            "reason": f"HTTP {http_status}: 发生重定向但未自动完成跳转，请检查重定向链或 HTTPS 降级策略。",
        }
    if "dns" in low or "name or service not known" in low or "nxdomain" in low:
        return {
            "status": ChannelStatus.NETWORK_ERROR.value,
            "error_category": "dns_error",
            "reason": "DNS 解析失败，请检查域名拼写或设备 DNS 配置。",
        }
    if "tls" in low or "ssl" in low or "certificate" in low:
        return {
            "status": ChannelStatus.NETWORK_ERROR.value,
            "error_category": "tls_error",
            "reason": "TLS/SSL 证书校验失败，请检查系统时间或源站证书有效性。",
        }
    if "timeout" in low or "timed out" in low:
        return {
            "status": ChannelStatus.TEMPORARILY_UNREACHABLE.value,
            "error_category": "timeout",
            "reason": "网络连接超时，建议稍后重试或切换网络。",
        }
    return {
        "status": ChannelStatus.CHECK_FAILED.value,
        "error_category": "unknown_network_error",
        "reason": "无法连接源站或响应异常。",
    }


Tuple_result = Dict[str, str]


def resolve_dolby_vision_policy(
    mode: DolbyVisionMode,
    source_hdr: HdrType,
    capability: VideoCapability,
) -> DolbyVisionPolicyResult:
    """Resolve real Dolby Vision output strategy without ever faking support."""
    is_dv_source = source_hdr in (
        HdrType.DOLBY_VISION_P5,
        HdrType.DOLBY_VISION_P7,
        HdrType.DOLBY_VISION_P8,
    )
    device_supports_profile = source_hdr in capability.supported_hdr_types and capability.display_supports_hdr
    supports_hdr10 = HdrType.HDR10 in capability.supported_hdr_types and capability.display_supports_hdr

    if mode == DolbyVisionMode.OFF:
        if is_dv_source:
            if supports_hdr10:
                return DolbyVisionPolicyResult(
                    requested_mode=mode,
                    dolby_vision_active=False,
                    output_hdr_type=HdrType.HDR10,
                    reason="已关闭 Dolby Vision 专用路径，已回退到 HDR10 兼容输出。",
                    fallback_applied=True,
                )
            return DolbyVisionPolicyResult(
                requested_mode=mode,
                dolby_vision_active=False,
                output_hdr_type=HdrType.SDR,
                reason="已关闭 Dolby Vision 专用路径，且当前显示链路不支持 HDR10，已回退到 SDR。",
                fallback_applied=True,
            )
        return DolbyVisionPolicyResult(
            requested_mode=mode,
            dolby_vision_active=False,
            output_hdr_type=source_hdr,
            reason="片源非 Dolby Vision，保持原始动态范围输出。",
            fallback_applied=False,
        )

    if not is_dv_source:
        return DolbyVisionPolicyResult(
            requested_mode=mode,
            dolby_vision_active=False,
            output_hdr_type=source_hdr if source_hdr in capability.supported_hdr_types else HdrType.SDR,
            reason="当前片源不包含 Dolby Vision 元数据，不会误标为 Dolby Vision。",
            fallback_applied=(source_hdr not in capability.supported_hdr_types),
        )

    if device_supports_profile:
        return DolbyVisionPolicyResult(
            requested_mode=mode,
            dolby_vision_active=True,
            output_hdr_type=source_hdr,
            reason=f"设备与显示链路均支持 {source_hdr.value}，已启用 Dolby Vision 播放路径。",
            fallback_applied=False,
        )

    if supports_hdr10:
        return DolbyVisionPolicyResult(
            requested_mode=mode,
            dolby_vision_active=False,
            output_hdr_type=HdrType.HDR10,
            reason=f"当前设备或显示链路不支持 {source_hdr.value}，未强制调用不兼容解码器，已回退至 HDR10。",
            fallback_applied=True,
        )

    return DolbyVisionPolicyResult(
        requested_mode=mode,
        dolby_vision_active=False,
        output_hdr_type=HdrType.SDR,
        reason=f"当前设备或显示链路不支持 {source_hdr.value} 及 HDR10，已安全回退至 SDR。",
        fallback_applied=True,
    )


def diagnose_playback_failure(
    platform: Platform,
    error_message: str = "",
    http_status: Optional[int] = None,
    video_codec: Optional[str] = None,
    audio_codec: Optional[str] = None,
    width: Optional[int] = None,
    height: Optional[int] = None,
    source_hdr: HdrType = HdrType.SDR,
    dv_mode: DolbyVisionMode = DolbyVisionMode.AUTO,
    capability: Optional[VideoCapability] = None,
    temperature_celsius: Optional[float] = None,
) -> Dict[str, Any]:
    """Local-first AI playback diagnostic report with guaranteed credential redaction."""
    safe_err = redact_sensitive_text(error_message)
    recommendations: List[str] = []
    error_category = "playback_error"
    summary = "检测到播放异常。"
    dv_active = False
    hdr_status = source_hdr.value

    if http_status is not None or any(k in safe_err.lower() for k in ("dns", "tls", "ssl", "timeout")):
        net_info = classify_http_error(http_status, safe_err)
        error_category = net_info["error_category"]
        summary = net_info["reason"]
        if error_category == "auth_error":
            recommendations.append("检查订阅账号密码、Token 有效期，以及自定义 User-Agent / Referer 请求头。")
        elif error_category in ("timeout", "server_error", "rate_limited"):
            recommendations.append("启用指数退避重试，避免短时间高频重连触发源站封禁。")
        elif error_category == "dns_error":
            recommendations.append("切换为公共 DNS 或检查本地网络代理设置。")
        elif error_category == "tls_error":
            recommendations.append("检查设备系统时间是否正确，确认源站证书未过期。")

    if capability is not None:
        if video_codec and video_codec.lower() not in {c.lower() for c in capability.supported_video_codecs}:
            error_category = "decoder_unsupported"
            summary = f"当前设备硬件解码不支持视频编码 {video_codec}。"
            recommendations.append("尝试回退到软件解码（若平台允许）或切换低码率 H.264/H.265 备用源。")
        if audio_codec and audio_codec.lower() not in {c.lower() for c in capability.supported_audio_codecs}:
            recommendations.append(f"音频编码 {audio_codec} 不受原生解码器支持，建议切换其他音轨。")
        if width and height and (width > capability.max_width or height > capability.max_height):
            recommendations.append(
                f"片源分辨率 {width}x{height} 超过设备能力上限 {capability.max_width}x{capability.max_height}，建议自动降级画质。"
            )
        dv_res = resolve_dolby_vision_policy(dv_mode, source_hdr, capability)
        dv_active = dv_res.dolby_vision_active
        hdr_status = dv_res.output_hdr_type.value
        if dv_res.fallback_applied:
            recommendations.append(dv_res.reason)

    if temperature_celsius is not None and temperature_celsius >= 45.0:
        recommendations.append(f"设备温度偏高（{temperature_celsius:.1f}°C），建议降低分辨率或帧率以防降频卡顿。")

    if not recommendations:
        recommendations.append("建议查看完整网络响应头、检查解码器日志并在备用源上交叉验证。")

    return {
        "timestamp": datetime.now(timezone.utc).isoformat(),
        "platform": platform.value,
        "errorCategory": error_category,
        "errorCode": f"HTTP_{http_status}" if http_status else None,
        "httpStatus": http_status,
        "resolution": f"{width}x{height}" if width and height else None,
        "hdrStatus": hdr_status,
        "dolbyVisionActive": dv_active,
        "summary": summary,
        "rawErrorSanitized": safe_err,
        "recommendations": recommendations,
        "sanitized": True,
    }
