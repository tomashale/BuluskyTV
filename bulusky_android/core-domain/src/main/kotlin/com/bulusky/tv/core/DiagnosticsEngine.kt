package com.bulusky.tv.core

import java.net.URI
import java.security.MessageDigest

object DiagnosticsEngine {
    fun resolveDolbyVisionPolicy(
        mode: DolbyVisionMode,
        sourceHdr: HdrType,
        capability: VideoCapability
    ): DolbyVisionPolicyResult {
        val isDvSource = sourceHdr in setOf(
            HdrType.DOLBY_VISION_P5,
            HdrType.DOLBY_VISION_P7,
            HdrType.DOLBY_VISION_P8
        )
        val deviceSupportsProfile = sourceHdr in capability.supportedHdrTypes && capability.displaySupportsHdr
        val supportsHdr10 = HdrType.HDR10 in capability.supportedHdrTypes && capability.displaySupportsHdr

        if (mode == DolbyVisionMode.OFF) {
            return if (isDvSource) {
                val fallback = if (supportsHdr10) HdrType.HDR10 else HdrType.SDR
                DolbyVisionPolicyResult(
                    requestedMode = mode,
                    dolbyVisionActive = false,
                    outputHdrType = fallback,
                    reason = "已关闭 Dolby Vision 专用路径，已回退到 ${fallback.name}。",
                    fallbackApplied = true
                )
            } else {
                DolbyVisionPolicyResult(mode, false, sourceHdr, "片源非 Dolby Vision。", false)
            }
        }

        if (!isDvSource) {
            val out = if (sourceHdr in capability.supportedHdrTypes) sourceHdr else HdrType.SDR
            return DolbyVisionPolicyResult(
                requestedMode = mode,
                dolbyVisionActive = false,
                outputHdrType = out,
                reason = "当前片源不含 Dolby Vision 元数据。",
                fallbackApplied = out != sourceHdr
            )
        }

        if (deviceSupportsProfile) {
            return DolbyVisionPolicyResult(
                requestedMode = mode,
                dolbyVisionActive = true,
                outputHdrType = sourceHdr,
                reason = "设备与显示链路均支持 ${sourceHdr.name}，已启用 Dolby Vision。",
                fallbackApplied = false
            )
        }

        val fallback = if (supportsHdr10) HdrType.HDR10 else HdrType.SDR
        return DolbyVisionPolicyResult(
            requestedMode = mode,
            dolbyVisionActive = false,
            outputHdrType = fallback,
            reason = "设备或显示链路不支持 ${sourceHdr.name}，已安全回退至 ${fallback.name}。",
            fallbackApplied = true
        )
    }

    fun classifyHttpFailure(httpStatus: Int?, errorMessage: String = ""): Pair<ChannelStatus, String> {
        val low = errorMessage.lowercase()
        return when {
            httpStatus == 401 || httpStatus == 403 ->
                ChannelStatus.AUTH_FAILED to "HTTP $httpStatus: 认证失败或被拒绝访问（检查账号密码、UA/Referer/Cookie）。"
            httpStatus == 404 ->
                ChannelStatus.CHECK_FAILED to "HTTP 404: 地址不存在。"
            httpStatus == 429 ->
                ChannelStatus.TEMPORARILY_UNREACHABLE to "HTTP 429: 源站限流，稍后重试。"
            httpStatus != null && httpStatus in 500..599 ->
                ChannelStatus.TEMPORARILY_UNREACHABLE to "HTTP $httpStatus: 源站服务器异常。"
            "dns" in low || "nxdomain" in low ->
                ChannelStatus.NETWORK_ERROR to "DNS 解析失败。"
            "ssl" in low || "tls" in low || "certificate" in low ->
                ChannelStatus.NETWORK_ERROR to "TLS/SSL 证书校验失败。"
            "timeout" in low || "timed out" in low ->
                ChannelStatus.TEMPORARILY_UNREACHABLE to "网络请求超时。"
            else ->
                ChannelStatus.CHECK_FAILED to "无法连接或响应异常。"
        }
    }
}

object M3uSubscriptionParser {
    private val attrRegex = Regex("""([A-Za-z0-9_-]+)\s*=\s*"([^"]*)"""")
    private val supportedSchemes = setOf("http", "https", "rtsp", "rtmp", "udp", "rtp", "file")

    fun parse(content: String, subscriptionId: String): Pair<List<Channel>, ImportReport> {
        val cleaned = content.trimStart('\uFEFF')
        val lowerHead = cleaned.take(2048).lowercase()
        if (lowerHead.contains("#ext-x-stream-inf") || lowerHead.contains("#ext-x-targetduration")) {
            return emptyList<Channel>() to ImportReport(
                subscriptionId = subscriptionId,
                detectedFormat = if (lowerHead.contains("#ext-x-stream-inf")) "hls_master" else "hls_media",
                totalEntries = 0,
                parsedChannels = 0,
                skippedInvalid = 0,
                duplicateCount = 0,
                issues = listOf(ImportIssue(1, "输入为 HLS 视频播放清单，不是 M3U 频道订阅列表。"))
            )
        }

        val channels = mutableListOf<Channel>()
        val issues = mutableListOf<ImportIssue>()
        val seenKeys = mutableSetOf<String>()
        val categoryCounts = mutableMapOf<ChannelCategory, Int>()
        var epgUrl: String? = null
        var pendingAttrs: Map<String, String>? = null
        var pendingName = ""
        val pendingHeaders = mutableMapOf<String, String>()
        var pendingLine = 0
        var total = 0
        var skipped = 0
        var duplicates = 0

        cleaned.lineSequence().forEachIndexed { zeroIdx, rawLine ->
            val lineNo = zeroIdx + 1
            val line = rawLine.trim()
            if (line.isEmpty()) return@forEachIndexed

            when {
                line.startsWith("#EXTM3U", ignoreCase = true) -> {
                    Regex("""(?:x-tvg-url|url-tvg)\s*=\s*"([^"]+)"""", RegexOption.IGNORE_CASE)
                        .find(line)?.let { epgUrl = it.groupValues[1].trim() }
                }
                line.startsWith("#EXTINF:", ignoreCase = true) -> {
                    total++
                    val body = line.removePrefix("#EXTINF:").trim()
                    val splitIdx = findSplitComma(body)
                    val meta = if (splitIdx >= 0) body.substring(0, splitIdx) else body
                    pendingName = if (splitIdx >= 0) body.substring(splitIdx + 1).trim() else ""
                    pendingAttrs = attrRegex.findAll(meta).associate {
                        it.groupValues[1].lowercase() to it.groupValues[2].trim()
                    }
                    pendingHeaders.clear()
                    pendingLine = lineNo
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val kv = line.substringAfter(":").split("=", limit = 2)
                    if (kv.size == 2) {
                        when (kv[0].trim().lowercase()) {
                            "http-user-agent" -> pendingHeaders["User-Agent"] = kv[1].trim()
                            "http-referrer" -> pendingHeaders["Referer"] = kv[1].trim()
                            "http-cookie" -> pendingHeaders["Cookie"] = kv[1].trim()
                        }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val parts = line.split("|", limit = 2)
                    val urlRaw = parts[0].trim()
                    val uri = runCatching { URI(urlRaw.replace(" ", "%20")) }.getOrNull()
                    val scheme = uri?.scheme?.lowercase()
                    if (uri == null || scheme !in supportedSchemes || (scheme != "file" && uri.host.isNullOrBlank())) {
                        skipped++
                        issues.add(ImportIssue(pendingLine.takeIf { it > 0 } ?: lineNo, "无效或不支持的播放地址", urlRaw.take(120)))
                        pendingAttrs = null
                        pendingHeaders.clear()
                        return@forEachIndexed
                    }

                    val headers = pendingHeaders.toMutableMap()
                    if (parts.size == 2) {
                        parts[1].split("&").forEach { pair ->
                            val kv = pair.split("=", limit = 2)
                            if (kv.size == 2) {
                                val k = kv[0].trim().lowercase()
                                val v = kv[1].trim().trim('"')
                                when (k) {
                                    "user-agent", "ua" -> headers["User-Agent"] = v
                                    "referer", "referrer" -> headers["Referer"] = v
                                    "cookie" -> headers["Cookie"] = v
                                }
                            }
                        }
                    }

                    val attrs = pendingAttrs.orEmpty()
                    val name = pendingName.ifBlank { attrs["tvg-name"].orEmpty().ifBlank { "Channel $total" } }
                    val tvgId = attrs["tvg-id"]
                    val rawGroup = attrs["group-title"]
                    val category = ChannelClassifier.classify(name, rawGroup)
                    val key = sha1Short((tvgId ?: name).lowercase())
                    if (!seenKeys.add(key)) duplicates++

                    val format = when {
                        urlRaw.lowercase().contains(".m3u8") -> "hls"
                        urlRaw.lowercase().contains(".mpd") -> "dash"
                        urlRaw.lowercase().contains(".ts") -> "mpeg-ts"
                        urlRaw.lowercase().contains(".mkv") -> "mkv"
                        urlRaw.lowercase().contains(".mp4") -> "mp4"
                        else -> null
                    }

                    channels.add(
                        Channel(
                            id = sha1Short("$subscriptionId:$lineNo:$urlRaw"),
                            channelKey = key,
                            subscriptionId = subscriptionId,
                            name = name,
                            streamUrl = urlRaw,
                            tvgId = tvgId,
                            tvgName = attrs["tvg-name"],
                            logoUrl = attrs["tvg-logo"],
                            rawGroup = rawGroup,
                            category = category,
                            httpHeaders = headers,
                            detectedFormat = format
                        )
                    )
                    categoryCounts[category] = (categoryCounts[category] ?: 0) + 1
                    pendingAttrs = null
                    pendingHeaders.clear()
                }
            }
        }

        return channels to ImportReport(
            subscriptionId = subscriptionId,
            detectedFormat = "m3u_playlist",
            totalEntries = total,
            parsedChannels = channels.size,
            skippedInvalid = skipped,
            duplicateCount = duplicates,
            epgUrl = epgUrl,
            categoryCounts = categoryCounts,
            issues = issues
        )
    }

    private fun findSplitComma(body: String): Int {
        var inQuotes = false
        var idx = -1
        for (i in body.indices) {
            when (body[i]) {
                '"' -> inQuotes = !inQuotes
                ',' -> if (!inQuotes) idx = i
            }
        }
        return idx
    }

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
