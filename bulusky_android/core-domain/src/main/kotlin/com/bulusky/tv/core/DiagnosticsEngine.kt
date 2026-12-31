package com.bulusky.tv.core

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
            httpStatus == 401 || httpStatus == 403 || httpStatus == 428 ->
                ChannelStatus.AUTH_FAILED to "源站拒绝访问，线路暂时不可用。"
            httpStatus == 404 ->
                ChannelStatus.CHECK_FAILED to "线路地址已失效。"
            httpStatus == 429 ->
                ChannelStatus.TEMPORARILY_UNREACHABLE to "源站繁忙，稍后重试。"
            httpStatus != null && httpStatus in 500..599 ->
                ChannelStatus.TEMPORARILY_UNREACHABLE to "源站暂时异常，稍后重试。"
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

/**
 * 订阅原子解析结果（第十四节第 4 项）：[success] 为 false 时调用方必须整次判失败，
 * 保留旧频道表/收藏/历史/用户修改，禁止把残缺 [channels] 写入。
 */
data class M3uParseOutcome(
    val success: Boolean,
    val channels: List<Channel>,
    val report: ImportReport,
    /** 失败原因（中文，不含订阅地址）；成功时为空。 */
    val error: String = ""
)

object M3uSubscriptionParser {
    private val attrRegex = Regex("""([A-Za-z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s,]+))""")

    fun parse(
        content: String,
        subscriptionId: String,
        baseUrl: String? = null
    ): Pair<List<Channel>, ImportReport> {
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
        var pendingGroup: String? = null
        var dangling = 0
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
                        .find(line)?.let {
                            val candidate = it.groupValues[1].trim()
                                .split(",").firstOrNull()?.trim().orEmpty()
                            if (PlaybackUrlSafety.isHttpUrl(candidate)) epgUrl = candidate
                        }
                }
                line.startsWith("#EXTINF", ignoreCase = true) &&
                    (line.length == 7 || line[7] in ": \t-0123456789.,") -> {
                    if (pendingAttrs != null) {
                        // 上一条 EXTINF 没有等到 URL 行就被下一条覆盖：条目残缺。
                        pendingGroup = null
                        dangling++
                        issues.add(ImportIssue(pendingLine, "频道条目缺少播放地址"))
                    }
                    total++
                    val body = line.substring(7).trimStart(':', ' ', '\t').trim()
                    val splitIdx = findSplitComma(body)
                    val meta = if (splitIdx >= 0) body.substring(0, splitIdx) else body
                    pendingName = if (splitIdx >= 0) body.substring(splitIdx + 1).trim() else ""
                    pendingAttrs = attrRegex.findAll(meta).associate { m ->
                        m.groupValues[1].lowercase() to
                            m.groupValues.drop(2).firstOrNull { it.isNotEmpty() }
                                .orEmpty().trim()
                    }
                    pendingHeaders.clear()
                    // 部分订阅把请求头写在 EXTINF 属性里，同样要透传到播放请求。
                    pendingAttrs?.let { attrs ->
                        attrs["http-user-agent"]?.let { putHeader(pendingHeaders, "User-Agent", it) }
                        attrs["http-referrer"]?.let { putHeader(pendingHeaders, "Referer", it) }
                        attrs["http-referer"]?.let { putHeader(pendingHeaders, "Referer", it) }
                    }
                    pendingLine = lineNo
                }
                line.startsWith("#EXTGRP:", ignoreCase = true) -> {
                    pendingGroup = line.substringAfter(':').trim().ifEmpty { null }
                }
                line.startsWith("#EXTVLCOPT:", ignoreCase = true) -> {
                    val kv = line.substringAfter(":").split("=", limit = 2)
                    if (kv.size == 2) {
                        when (kv[0].trim().lowercase()) {
                            "http-user-agent" -> putHeader(pendingHeaders, "User-Agent", kv[1])
                            "http-referrer", "http-referer" ->
                                putHeader(pendingHeaders, "Referer", kv[1])
                            "http-cookie" -> putHeader(pendingHeaders, "Cookie", kv[1])
                            "http-origin" -> putHeader(pendingHeaders, "Origin", kv[1])
                        }
                    }
                }
                line.startsWith("#EXTHTTP:", ignoreCase = true) -> {
                    // #EXTHTTP:{"User-Agent":"...","Referer":"..."} 扁平 JSON 请求头。
                    parseFlatJsonHeaders(line.substringAfter(':').trim())
                        .forEach { (k, v) -> putHeader(pendingHeaders, canonicalHeaderName(k), v) }
                }
                line.startsWith("#KODIPROP:", ignoreCase = true) -> {
                    val kv = line.substringAfter(":").split("=", limit = 2)
                    if (kv.size == 2 && kv[0].trim().lowercase()
                            .endsWith("stream_headers")
                    ) {
                        parsePipeHeaders(kv[1]).forEach { (k, v) ->
                            putHeader(pendingHeaders, k, v)
                        }
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    val parts = line.split("|", limit = 2)
                    var urlRaw = parts[0].trim()
                    // 相对地址（部分面板 M3U 用相对路径）按订阅地址解析；
                    // 地址内未编码空格/中文先百分号编码再校验，不整条误杀。
                    if (!urlRaw.contains("://") && !baseUrl.isNullOrBlank()) {
                        urlRaw = runCatching {
                            java.net.URI(baseUrl).resolve(
                                urlRaw.replace(" ", "%20")
                            ).toASCIIString()
                        }.getOrDefault(urlRaw)
                    }
                    urlRaw = encodeUnsafeUrlChars(urlRaw)
                    // URL 注入拒绝（第十四节第 6 项）：控制字符、file:// 等非播放
                    // scheme、无主机名一律跳过该条目；问题记录不回显原始地址，
                    // 避免订阅令牌进日志/界面。
                    val safety = PlaybackUrlSafety.validateStreamUrl(urlRaw)
                    if (!safety.ok) {
                        skipped++
                        issues.add(
                            ImportIssue(
                                pendingLine.takeIf { it > 0 } ?: lineNo,
                                "无效或不支持的播放地址（${safety.message}）"
                            )
                        )
                        pendingAttrs = null
                        pendingGroup = null
                        pendingHeaders.clear()
                        return@forEachIndexed
                    }

                    val headers = pendingHeaders.toMutableMap()
                    if (parts.size == 2) {
                        parsePipeHeaders(parts[1]).forEach { (k, v) ->
                            putHeader(headers, k, v)
                        }
                    }

                    val attrs = pendingAttrs.orEmpty()
                    val name = pendingName.ifBlank { attrs["tvg-name"].orEmpty().ifBlank { "Channel $total" } }
                    val tvgId = attrs["tvg-id"]
                    val rawGroup = listOf("group-title", "group_title", "group", "category")
                        .firstNotNullOfOrNull { attrs[it]?.trim()?.ifBlank { null } }
                        ?: pendingGroup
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
                    pendingGroup = null
                    pendingHeaders.clear()
                }
            }
        }

        if (pendingAttrs != null) {
            // 文件以 EXTINF 结尾、URL 行没下完：订阅被截断（半截刷新）。
            dangling++
            issues.add(ImportIssue(pendingLine, "订阅内容不完整：最后一条频道缺少播放地址"))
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
            issues = issues,
            danglingEntries = dangling,
            truncated = dangling > 0
        )
    }

    /**
     * 原子解析：全部解析与校验成功才返回可替换结果。HLS 清单、空结果、
     * 截断（尾部 EXTINF 无 URL）整次判失败，[M3uParseOutcome.channels]
     * 在失败时为空，调用方保留旧频道表与用户修改。
     */
    fun parseAtomic(
        content: String,
        subscriptionId: String,
        baseUrl: String? = null
    ): M3uParseOutcome {
        if (content.isBlank()) {
            return M3uParseOutcome(
                false, emptyList(),
                ImportReport(subscriptionId, "empty", 0, 0, 0, 0),
                "订阅内容为空，已保留原频道列表"
            )
        }
        val (channels, report) = parse(content, subscriptionId, baseUrl)
        val error = when {
            report.detectedFormat.startsWith("hls_") ->
                "该地址是 HLS 播放清单，不是频道订阅列表，已保留原频道列表"
            // 个别残缺条目（EXTINF 无地址）只跳过该条，不整表拒绝：
            // 常见订阅尾部/中间有一两条残缺就把整源判死是「添加了没节目」
            // 的主因之一。只有残缺占比高（真截断/半截下载）才整次失败。
            report.truncated && channels.isNotEmpty() &&
                report.danglingEntries > maxOf(4, channels.size / 4) ->
                "订阅下载不完整（内容被截断），已保留原频道列表"
            channels.isEmpty() && report.totalEntries > 0 ->
                "订阅里有 ${report.totalEntries} 条条目但地址均不可用" +
                    "（已跳过 ${report.skippedInvalid} 条），已保留原频道列表"
            channels.isEmpty() ->
                "未解析到可用频道（内容不是 M3U/TXT 频道列表），已保留原频道列表"
            else -> ""
        }
        return if (error.isEmpty()) {
            M3uParseOutcome(true, channels, report)
        } else {
            M3uParseOutcome(false, emptyList(), report, error)
        }
    }

    /** 请求头写入统一校验：头名合法、头值无 CRLF/控制字符才接受。 */
    private fun putHeader(target: MutableMap<String, String>, name: String, rawValue: String) {
        val value = rawValue.trim().trim('"')
        if (PlaybackUrlSafety.isSafeHeaderName(name) &&
            PlaybackUrlSafety.isSafeHeaderValue(value)
        ) {
            target[name] = value
        }
    }

    private fun canonicalHeaderName(raw: String): String =
        when (raw.trim().lowercase()) {
            "user-agent", "ua" -> "User-Agent"
            "referer", "referrer" -> "Referer"
            "cookie" -> "Cookie"
            "origin" -> "Origin"
            "authorization" -> "Authorization"
            else -> raw.trim()
        }

    /** 管道头 `url|User-Agent=..&Referer=..`：值可能百分号编码，解码后校验。 */
    private fun parsePipeHeaders(raw: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        raw.split("&").forEach { pair ->
            val kv = pair.split("=", limit = 2)
            if (kv.size == 2) {
                val name = canonicalHeaderName(kv[0])
                val value = percentDecode(kv[1].trim().trim('"'))
                if (PlaybackUrlSafety.isSafeHeaderName(name) &&
                    PlaybackUrlSafety.isSafeHeaderValue(value)
                ) {
                    out[name] = value
                }
            }
        }
        return out
    }

    /** #EXTHTTP 扁平 JSON（字符串值）解析，不依赖 org.json，兼容 JVM 单测。 */
    private fun parseFlatJsonHeaders(raw: String): Map<String, String> {
        val out = mutableMapOf<String, String>()
        val pairRegex = Regex(""""([^"\\]+)"\s*:\s*"((?:[^"\\]|\\.)*)"""")
        pairRegex.findAll(raw).forEach { m ->
            val value = m.groupValues[2]
                .replace("\\/", "/")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
            out[m.groupValues[1]] = value
        }
        return out
    }

    private fun percentDecode(value: String): String {
        if (!value.contains('%')) return value
        val bytes = java.io.ByteArrayOutputStream()
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '%' && i + 2 < value.length) {
                val hex = value.substring(i + 1, i + 3).toIntOrNull(16)
                if (hex != null) {
                    bytes.write(hex)
                    i += 3
                    continue
                }
            }
            bytes.write(c.toString().toByteArray(Charsets.UTF_8))
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /**
     * EXTINF 分隔逗号 = 属性区之后第一个未被引号包裹的逗号。
     * 频道名本身可含逗号（如「新闻, 天气」），取最后一个逗号会把名称前半
     * 截进属性区、名称错位；属性值里的逗号在引号内，不误判。
     */
    /** 地址内空格/非 ASCII 等未编码字符百分号编码（已有 %XX 保留）。 */
    private fun encodeUnsafeUrlChars(url: String): String {
        if (url.none { it.code > 0x7F || it == ' ' || it in "<>\"{ }|^`" }) return url
        val out = StringBuilder(url.length)
        for (ch in url) {
            if (ch.code > 0x7F || ch == ' ' || ch in "<>\"{ }|^`") {
                for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                    out.append('%').append("%02X".format(b.toInt() and 0xFF))
                }
            } else {
                out.append(ch)
            }
        }
        return out.toString()
    }

    private fun findSplitComma(body: String): Int {
        var quote: Char? = null
        for (i in body.indices) {
            val ch = body[i]
            when {
                quote != null -> if (ch == quote) quote = null
                ch == '"' || ch == '\'' -> quote = ch
                ch == ',' -> return i
            }
        }
        return -1
    }

    private fun sha1Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-1").digest(input.toByteArray())
        return digest.take(8).joinToString("") { "%02x".format(it) }
    }
}
