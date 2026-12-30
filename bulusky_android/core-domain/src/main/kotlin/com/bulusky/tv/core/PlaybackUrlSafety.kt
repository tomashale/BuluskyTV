package com.bulusky.tv.core

import java.net.URI

/**
 * 订阅/播放 URL 安全校验（统一提示词第十四节第 6 项）。
 *
 * 规则：
 * - 含换行、回车、制表符或任何控制字符（U+0000–U+001F、U+007F）、原始空白
 *   （含空格）的条目直接拒绝，防止 CRLF/请求行注入；已百分号编码的
 *   %00/%0D/%0A（不分大小写）同样拒绝——下游任一层解码都可能把它还原成
 *   控制字符。合法地址的路径/查询里不应出现这三者。
 * - 超长地址（> [MAX_URL_LENGTH]）拒绝，防超长令牌/畸形条目拖垮解析与请求。
 * - scheme 只允许播放用白名单；file://、javascript:、data:、intent: 等本地文件/
 *   脚本注入一律拒绝，绝不交给播放引擎。content:// 仅在调用方明确允许本地
 *   SAF 挂载时放行（[allowLocalContent]），订阅解析层永不放行。
 * - 全部播放 scheme（含 udp/rtp 组播）都必须有可解析的主机名，端口若出现
 *   必须在 1–65535。
 * - userinfo（user:pass@host）不拒绝：RTSP/带账号的 http 线路是合法形态，
 *   且播放层（Media3PlayerAdapter.stripUserInfo）会把它剥离转 Authorization
 *   头、不让明文凭据留在播放 URL 里；校验层只保证它能被 URI 正确解析、
 *   主机名取的是 @ 之后那一段，不被 userinfo 混淆。空 userinfo（://@host）
 *   除 udp/rtp 的组播写法（udp://@239.x）外拒绝。
 *
 * 重定向校验点：播放层（Media3PlayerAdapter 的 OkHttp 网络拦截器）与订阅/EPG
 * 拉取层（GithubMirrorFetcher、EnhancedEpgEngine 的手动重定向循环）对每一跳
 * 目标都调用本校验，跳到非 http/https 或带控制字符即中止，敏感请求头不跨主机转发。
 */
object PlaybackUrlSafety {

    enum class RejectReason {
        EMPTY,
        CONTROL_CHARACTERS,
        TOO_LONG,
        MISSING_SCHEME,
        SCHEME_NOT_ALLOWED,
        MISSING_HOST,
        MALFORMED
    }

    data class Result(val ok: Boolean, val reason: RejectReason? = null) {
        /** 面向用户的中文说明，不含 URL 本身（可能带令牌查询参数）。 */
        val message: String
            get() = when (reason) {
                null -> ""
                RejectReason.EMPTY -> "地址为空"
                RejectReason.CONTROL_CHARACTERS -> "地址含非法控制字符，已拒绝"
                RejectReason.TOO_LONG -> "地址过长，已拒绝"
                RejectReason.MISSING_SCHEME -> "地址缺少协议头，已拒绝"
                RejectReason.SCHEME_NOT_ALLOWED -> "地址协议不允许播放，已拒绝"
                RejectReason.MISSING_HOST -> "地址缺少主机名，已拒绝"
                RejectReason.MALFORMED -> "地址格式不正确，已拒绝"
            }
    }

    /** 地址长度上限：正常签名/令牌地址远低于此，超过视为畸形条目。 */
    const val MAX_URL_LENGTH = 8192

    private val streamSchemes = setOf("http", "https", "rtsp", "rtmp", "udp", "rtp")

    // 百分号编码的 NUL/CR/LF（不分大小写）；双重编码 %250D 不命中。
    private val encodedControlRegex = Regex("%(00|0[da])", RegexOption.IGNORE_CASE)

    fun hasControlCharacters(value: String): Boolean =
        value.any { it.code < 0x20 || it.code == 0x7F }

    /** 含原始控制字符、原始空白或编码后控制字符（%00/%0D/%0A）。 */
    private fun hasUnsafeCharacters(value: String): Boolean =
        hasControlCharacters(value) ||
            value.any { it.isWhitespace() } ||
            encodedControlRegex.containsMatchIn(value)

    /**
     * 仅供校验解析：把非 ASCII（中文路径/IDN 主机）与查询里常见的
     * {}|^` 等字符百分号编码后再交给 URI，避免合法地址被 URI 语法误杀；
     * 原始地址不变，播放/拉取层自行编码。反斜杠不编码，仍判格式错误。
     */
    private fun parseUriForValidation(url: String): URI? {
        val encoded = buildString(url.length) {
            for (ch in url) {
                if (ch.code > 0x7F || ch in "{}|^`\"<>") {
                    for (b in ch.toString().toByteArray(Charsets.UTF_8)) {
                        append('%').append("%02X".format(b.toInt() and 0xFF))
                    }
                } else {
                    append(ch)
                }
            }
        }
        return runCatching { URI(encoded) }.getOrNull()
    }

    /** 订阅条目/播放地址校验。订阅解析层用默认参数（不放行 content://）。 */
    fun validateStreamUrl(raw: String, allowLocalContent: Boolean = false): Result {
        val url = raw.trim()
        if (url.isEmpty()) return Result(false, RejectReason.EMPTY)
        if (url.length > MAX_URL_LENGTH) return Result(false, RejectReason.TOO_LONG)
        if (hasUnsafeCharacters(url)) return Result(false, RejectReason.CONTROL_CHARACTERS)
        val schemeEnd = url.indexOf("://")
        if (schemeEnd <= 0) {
            // javascript:、data: 等无 // 的 scheme 同样拒绝；无 scheme 也拒绝。
            return Result(
                false,
                if (url.contains(':')) RejectReason.SCHEME_NOT_ALLOWED
                else RejectReason.MISSING_SCHEME
            )
        }
        val scheme = url.substring(0, schemeEnd).lowercase()
        if (scheme == "content") {
            return if (allowLocalContent) Result(true)
            else Result(false, RejectReason.SCHEME_NOT_ALLOWED)
        }
        if (scheme !in streamSchemes) return Result(false, RejectReason.SCHEME_NOT_ALLOWED)
        // 全部播放 scheme（含 udp/rtp 组播）都验主机名与端口。
        val uri = parseUriForValidation(url)
            ?: return Result(false, RejectReason.MALFORMED)
        val authority = uri.authority.orEmpty()
        if (authority.isBlank()) return Result(false, RejectReason.MISSING_HOST)
        // 空 userinfo（http://@host）拒绝；udp://@239.x 是组播合法写法，放行。
        if (authority.startsWith("@") && scheme != "udp" && scheme != "rtp") {
            return Result(false, RejectReason.MALFORMED)
        }
        if (!uri.host.isNullOrBlank()) {
            if (uri.port != -1 && uri.port !in 1..65535) {
                return Result(false, RejectReason.MALFORMED)
            }
            return Result(true)
        }
        // URI 对下划线主机名（局域网 NAS 常见）返回 host=null，手工拆
        // authority 兜底：取 @ 之后一段，校验主机字符集与端口数字。
        val hostPort = authority.substringAfterLast('@')
        val hostPart: String
        val portPart: String?
        if (hostPort.startsWith("[")) {
            val close = hostPort.indexOf(']')
            if (close <= 1) return Result(false, RejectReason.MALFORMED)
            hostPart = hostPort.substring(1, close)
            portPart = hostPort.substring(close + 1)
                .takeIf { it.isNotEmpty() }?.removePrefix(":")
            if (hostPort.substring(close + 1).let { it.isNotEmpty() && !it.startsWith(":") }) {
                return Result(false, RejectReason.MALFORMED)
            }
        } else {
            hostPart = hostPort.substringBefore(':')
            portPart = hostPort.substringAfter(':', "").takeIf { ':' in hostPort }
        }
        if (hostPart.isBlank()) return Result(false, RejectReason.MISSING_HOST)
        if (!hostPart.all { it.isLetterOrDigit() || it in "._-%:" }) {
            return Result(false, RejectReason.MALFORMED)
        }
        if (portPart != null) {
            val port = portPart.toIntOrNull()
            if (port == null || port !in 1..65535) {
                return Result(false, RejectReason.MALFORMED)
            }
        }
        return Result(true)
    }

    fun isPlayableStreamUrl(raw: String, allowLocalContent: Boolean = false): Boolean =
        validateStreamUrl(raw, allowLocalContent).ok

    /** 订阅源/EPG 等 http(s) 拉取地址校验（重定向每一跳也用它）。 */
    fun validateHttpUrl(raw: String): Result {
        val base = validateStreamUrl(raw)
        if (!base.ok) return base
        val scheme = raw.trim().substringBefore("://").lowercase()
        return if (scheme == "http" || scheme == "https") Result(true)
        else Result(false, RejectReason.SCHEME_NOT_ALLOWED)
    }

    fun isHttpUrl(raw: String): Boolean = validateHttpUrl(raw).ok

    /**
     * 请求头值校验：含 CRLF/控制字符的头值拒绝（防请求头注入）。
     * 解析层（EXTVLCOPT/EXTHTTP/管道头）与播放层共用。
     */
    fun isSafeHeaderValue(value: String): Boolean =
        value.isNotBlank() && !hasControlCharacters(value) &&
            !encodedControlRegex.containsMatchIn(value)

    fun isSafeHeaderName(name: String): Boolean =
        name.isNotBlank() && name.all {
            it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '-' || it == '_'
        }

    /**
     * 凭据型请求头（小写名）：重定向跨 origin 时逐跳剥离，绝不带到其他
     * 主机/端口/scheme。Range/User-Agent/Referer 不在此列，播放请求保留。
     */
    val sensitiveHeaderNames: Set<String> = setOf(
        "authorization",
        "proxy-authorization",
        "cookie",
        "x-emby-authorization",
        "x-emby-token",
        "x-mediabrowser-token",
        "x-auth",
        "x-token"
    )

    fun isSensitiveHeader(name: String): Boolean =
        name.lowercase() in sensitiveHeaderNames

    /** 有效端口：显式端口优先，否则按 scheme 默认（https 443 / http 80）。 */
    fun effectivePort(scheme: String, port: Int): Int =
        if (port > 0) port else if (scheme.equals("https", true)) 443 else 80

    /**
     * origin 全等校验：scheme + host（不分大小写）+ 有效端口三者全一致
     * 才算同源；任一不同（含 https→http 降级、同主机不同端口）都不是。
     * 任一地址解析不出主机时返回 false（宁可剥离凭据，不可误放行）。
     */
    fun isSameOrigin(first: String, second: String): Boolean {
        val a = parseUriForValidation(first.trim()) ?: return false
        val b = parseUriForValidation(second.trim()) ?: return false
        val hostA = a.host?.removeSurrounding("[", "]") ?: return false
        val hostB = b.host?.removeSurrounding("[", "]") ?: return false
        val schemeA = a.scheme.orEmpty().lowercase()
        val schemeB = b.scheme.orEmpty().lowercase()
        return schemeA == schemeB &&
            hostA.equals(hostB, ignoreCase = true) &&
            effectivePort(schemeA, a.port) == effectivePort(schemeB, b.port)
    }
}
