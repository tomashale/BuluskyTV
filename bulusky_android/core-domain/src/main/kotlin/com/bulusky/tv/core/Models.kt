package com.bulusky.tv.core

enum class Platform(val wireName: String) {
    ANDROID_MOBILE("android_mobile"),
    ANDROID_TV("android_tv"),
    IOS("ios"),
    IPADOS("ipados"),
    MACOS("macos"),
    WINDOWS("windows")
}

enum class ChannelStatus {
    UNCHECKED,
    AVAILABLE,
    CHECK_FAILED,
    NETWORK_ERROR,
    AUTH_FAILED,
    TEMPORARILY_UNREACHABLE,
    UNSUPPORTED_FORMAT
}

enum class ChannelCategory {
    DOMESTIC,
    OVERSEAS,
    HK_MO_TW,
    SPORTS,
    NEWS,
    MOVIES,
    TV_SERIES,
    KIDS,
    MUSIC,
    ADULT,
    OTHER
}

enum class HdrType {
    SDR,
    HLG,
    HDR10,
    HDR10_PLUS,
    DOLBY_VISION_P5,
    DOLBY_VISION_P7,
    DOLBY_VISION_P8
}

enum class DolbyVisionMode {
    AUTO,
    ON,
    OFF
}

data class Channel(
    val id: String,
    val channelKey: String,
    val subscriptionId: String,
    val name: String,
    val streamUrl: String,
    val tvgId: String? = null,
    val tvgName: String? = null,
    val logoUrl: String? = null,
    val rawGroup: String? = null,
    val category: ChannelCategory = ChannelCategory.OTHER,
    val categoryManualOverride: Boolean = false,
    val status: ChannelStatus = ChannelStatus.UNCHECKED,
    val statusMessage: String? = null,
    val httpHeaders: Map<String, String> = emptyMap(),
    val detectedFormat: String? = null
)

data class ImportIssue(
    val lineNumber: Int,
    val reason: String,
    val rawSnippet: String = ""
)

data class ImportReport(
    val subscriptionId: String,
    val detectedFormat: String,
    val totalEntries: Int,
    val parsedChannels: Int,
    val skippedInvalid: Int,
    val duplicateCount: Int,
    val epgUrl: String? = null,
    val categoryCounts: Map<ChannelCategory, Int> = emptyMap(),
    val issues: List<ImportIssue> = emptyList(),
    // 原子刷新校验（第十四节第 4 项）：文件尾部有 EXTINF 却没有对应 URL 行，
    // 说明订阅只下了一半（截断），整次刷新必须判失败、保留旧频道表。
    val danglingEntries: Int = 0,
    val truncated: Boolean = false
)

/**
 * 播放错误分类（第十四节第 3 项 HLS 黑屏分类）：UI 据此区分提示文案，
 * 不把参数集缺失误报成网络问题，也不靠换 UA 糊弄解码问题。
 */
enum class PlaybackErrorKind {
    /** SPS/PPS 等解码参数集缺失：换 UA 无用，需换线路或软解/兼容内核。 */
    PARAMETER_SET_MISSING,

    /** 源站拒绝请求（403/428 等）：可保留原请求头规则换浏览器式 UA 重试一次。 */
    REQUEST_REJECTED,

    /** 解码器初始化/解码失败：不是线路问题，不记死线路。 */
    DECODER_FAILURE,

    /** 容器/清单解析失败或格式不支持。 */
    FORMAT_UNSUPPORTED,

    /** 只有声音、视频轨不受支持（黑屏有声）。 */
    VIDEO_TRACK_UNSUPPORTED,

    /** HTTP 错误（非 403/428）。 */
    HTTP_ERROR,

    /** 网络连接/超时/DNS/TLS。 */
    NETWORK_ERROR,

    UNKNOWN
}

data class PlaybackErrorInfo(
    val kind: PlaybackErrorKind,
    val httpStatus: Int? = null,
    /** 面向用户的中文说明，不含播放地址/请求头。 */
    val message: String,
    /** 是否值得换浏览器式 UA 重试一次（仅 REQUEST_REJECTED 为 true）。 */
    val retryWithBrowserUa: Boolean = false
)

data class VideoCapability(
    val platform: Platform,
    val deviceModel: String,
    val osVersion: String,
    val maxWidth: Int,
    val maxHeight: Int,
    val hardwareDecodeSupported: Boolean,
    val supportedVideoCodecs: Set<String>,
    val supportedAudioCodecs: Set<String>,
    val supportedHdrTypes: Set<HdrType>,
    val displaySupportsHdr: Boolean,
    val hdmiOutputCapable: Boolean = false
)

data class DolbyVisionPolicyResult(
    val requestedMode: DolbyVisionMode,
    val dolbyVisionActive: Boolean,
    val outputHdrType: HdrType,
    val reason: String,
    val fallbackApplied: Boolean
)
