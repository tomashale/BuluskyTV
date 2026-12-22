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
    val issues: List<ImportIssue> = emptyList()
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
