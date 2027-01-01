package com.bulusky.tv.mobile

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.bulusky.tv.mobile.ui.GlassState
import com.bulusky.tv.mobile.ui.buluskyGlassSurface
import java.net.URLDecoder

/**
 * 手机端挂载类型规格（图标切换单表单，与电视端/跨屏页同一矩阵）：
 * 名称可选；协议可切换；地址（主机）必填；端口可选、示例常显，
 * 不填按类型默认生效并在表单明文显示实际协议+端口。
 * 路径：仅 WebDAV（可选，留空探测）与 Jellyfin（可选基础路径，
 * 例 /jellyfin）有路径字段；Emby/飞牛/极空间/绿联无路径字段，
 * SMB 为共享名。账号/密码必填按类型：极空间两者必填；
 * Emby/Jellyfin/飞牛/绿联账号必填、密码可选（无密码用户）；
 * WebDAV/SMB 两者可选（匿名/访客）。SMB 尚未接通，只诚实
 * 显示表单与探测说明，确认按钮禁用，绝不假保存。
 */
enum class MobileMountPathKind { NONE, WEBDAV, JELLYFIN_BASE, SMB_SHARE }

data class MobileMountTypeSpec(
    val type: String,
    val monogram: String,
    val defaultScheme: String = "http",
    /** 端口不填时的生效默认端口；0 表示按协议默认（80/443）。 */
    val defaultPort: Int = 0,
    val usernameRequired: Boolean = false,
    val passwordRequired: Boolean = false,
    val pathKind: MobileMountPathKind = MobileMountPathKind.NONE,
    /** 尚未接通、只能探测说明的类型（SMB）：确认禁用。 */
    val probeOnly: Boolean = false,
    val hint: String = ""
) {
    val passwordOptional: Boolean get() = !passwordRequired
    val isLocal: Boolean get() = type == "本地影片"
}

val mobileMountTypeSpecs: List<MobileMountTypeSpec> = listOf(
    MobileMountTypeSpec(
        "WebDAV", "WD",
        pathKind = MobileMountPathKind.WEBDAV,
        hint = "路径可留空自动识别（先根目录再 /dav）；账号密码可不填（匿名）。"
    ),
    MobileMountTypeSpec(
        "Emby", "Em", defaultPort = 8096, usernameRequired = true,
        hint = "Emby 默认端口 8096，账号必填、密码可不填（无密码用户）。"
    ),
    MobileMountTypeSpec(
        "Jellyfin", "Jf", defaultPort = 8096, usernameRequired = true,
        pathKind = MobileMountPathKind.JELLYFIN_BASE,
        hint = "Jellyfin 默认端口 8096；反向代理子路径填基础路径，如 /jellyfin。"
    ),
    MobileMountTypeSpec(
        "飞牛影视", "飞牛", defaultPort = 8005, usernameRequired = true,
        hint = "飞牛影视默认 HTTP 8005，账号必填、密码可不填。"
    ),
    MobileMountTypeSpec(
        "绿联云", "绿联", defaultScheme = "https", defaultPort = 9443,
        usernameRequired = true,
        hint = "绿联云默认 HTTPS 9443，账号必填、密码可不填；自签证书可关证书校验（只对这一挂载）。"
    ),
    MobileMountTypeSpec(
        "极空间影视", "极空", defaultPort = 8021,
        usernameRequired = true, passwordRequired = true,
        hint = "极空间影视默认 HTTP 8021，账号密码均必填。"
    ),
    MobileMountTypeSpec(
        "SMB", "SMB", defaultScheme = "smb", defaultPort = 445,
        pathKind = MobileMountPathKind.SMB_SHARE, probeOnly = true,
        hint = "SMB 尚未接通：当前只能查看表单、不能保存或扫描影片。请开启 WebDAV 后用 WebDAV 挂载。"
    ),
    MobileMountTypeSpec(
        "本地影片", "本地",
        hint = "通过系统授权选择本地文件夹，名称可不填。"
    )
)

fun mobileMountSpec(type: String): MobileMountTypeSpec =
    mobileMountTypeSpecs.firstOrNull { it.type == type } ?: mobileMountTypeSpecs.first()

/** 端口示例（占位+常显说明共用）：类型默认端口优先，WebDAV 按协议。 */
fun mobileMountExamplePort(type: String, scheme: String): Int {
    val spec = mobileMountSpec(type)
    return when {
        spec.defaultPort > 0 -> spec.defaultPort
        scheme == "https" -> 443
        else -> 80
    }
}

/**
 * 实际生效端口：填了用填写值（非法返回 null），不填用类型/协议默认。
 * 表单以此明文显示「将使用：协议 · 端口 N」，保存拼同一端口。
 */
fun mobileMountEffectivePort(type: String, scheme: String, portText: String): Int? {
    val text = portText.trim()
    if (text.isEmpty()) return mobileMountExamplePort(type, scheme)
    return text.toIntOrNull()?.takeIf { it in 1..65535 }
}

private fun mobileMountHostError(host: String): String? {
    val h = host.trim()
    return when {
        h.isEmpty() -> "请填写服务器地址"
        h.contains("://") -> "地址只填主机，完整链接请用智能粘贴"
        h.any { it.isWhitespace() || it.isISOControl() } ||
            h.contains('@') || h.contains('/') ||
            h.contains('?') || h.contains('#') ->
            "服务器地址不正确，请只填主机名或 IP"
        // host:port 拆分走端口栏；裸 IPv6（含 :: 或方括号）放行。
        h.contains(':') && !h.contains("::") && !h.startsWith("[") ->
            "端口请填到端口栏，地址只填主机"
        else -> null
    }
}

/**
 * 表单校验（确认按钮禁用依据）：返回首个未满足项文案，null 为可确认。
 * SMB 探针未接通恒不可确认；本地影片名称可选恒可确认（选文件夹）。
 */
fun mobileMountFormError(
    type: String,
    scheme: String,
    host: String,
    portText: String,
    path: String,
    username: String,
    password: String
): String? {
    val spec = mobileMountSpec(type)
    if (spec.isLocal) return null
    if (spec.probeOnly) return "SMB 尚未接通，不能保存"
    mobileMountHostError(host)?.let { return it }
    if (portText.isNotBlank() &&
        mobileMountEffectivePort(type, scheme, portText) == null
    ) return "端口不正确，请填写 1–65535 或留空"
    if (spec.usernameRequired && username.isBlank()) return "请填写账号"
    if (spec.passwordRequired && password.isEmpty()) return "请填写密码"
    return null
}

/**
 * 拼保存地址：协议://主机[:端口][/基础路径]。
 * 端口：类型有默认端口时写生效端口（与明文显示一致）；
 * WebDAV 不填不写（协议默认端口隐式保留旧行为），填了才写。
 * Jellyfin 基础路径拼进地址（媒体客户端只读 serverUrl，
 * 单存路径字段不会生效）；WebDAV 路径单独存字段不拼地址；
 * 其余媒体类型无路径字段，[preservedSuffix] 仅保留编辑/粘贴
 * 带入的既有后缀（如 /emby），不新造路径。
 */
fun mobileMountBuildUrl(
    type: String,
    scheme: String,
    host: String,
    portText: String,
    path: String,
    preservedSuffix: String = ""
): String {
    val spec = mobileMountSpec(type)
    val cleanHost = host.trim().trim('/')
    val hostForUrl = if (cleanHost.contains(':') &&
        !cleanHost.startsWith("[")
    ) "[$cleanHost]" else cleanHost
    val effective = mobileMountEffectivePort(type, scheme, portText)
    val writePort = effective != null &&
        (portText.isNotBlank() || spec.defaultPort > 0)
    val suffix = when (spec.pathKind) {
        MobileMountPathKind.JELLYFIN_BASE -> {
            val base = path.trim().trim('/')
            if (base.isEmpty() || base == "dav") "" else "/$base"
        }
        MobileMountPathKind.WEBDAV, MobileMountPathKind.SMB_SHARE -> ""
        MobileMountPathKind.NONE -> {
            val kept = preservedSuffix.trim().trim('/')
            if (kept.isEmpty() || kept == "dav") "" else "/$kept"
        }
    }
    return buildString {
        append(scheme).append("://").append(hostForUrl)
        if (writePort) append(':').append(effective)
        append(suffix)
    }
}

/** 已保存地址拆回表单字段（编辑回填）：协议/主机/端口/路径后缀。 */
data class MobileMountUrlParts(
    val scheme: String,
    val host: String,
    val port: String,
    val path: String
)

fun mobileMountSplitUrl(type: String, raw: String): MobileMountUrlParts {
    val spec = mobileMountSpec(type)
    var addr = raw.trim()
    var scheme = spec.defaultScheme
    val schemeEnd = addr.indexOf("://")
    if (schemeEnd > 0) {
        scheme = addr.substring(0, schemeEnd).lowercase()
            .let { if (it == "webdav") "http" else if (it == "davs") "https" else it }
        addr = addr.substring(schemeEnd + 3)
    }
    // 内嵌 userinfo 不回显到地址栏（凭据走账号/密码字段）。
    val authority = addr.substringBefore('/').substringAfterLast('@')
    val path = addr.substringAfter('/', "")
        .let { if (it.isEmpty()) "" else "/$it" }.trimEnd('/')
    val host: String
    val port: String
    if (authority.startsWith("[")) {
        val close = authority.indexOf(']')
        host = if (close > 0) authority.substring(0, close + 1) else authority
        port = if (close > 0 && authority.getOrNull(close + 1) == ':') {
            authority.substring(close + 2)
        } else ""
    } else if (authority.count { it == ':' } == 1) {
        host = authority.substringBefore(':')
        port = authority.substringAfter(':')
    } else {
        host = authority
        port = ""
    }
    return MobileMountUrlParts(
        scheme = if (scheme in listOf("http", "https", "smb")) scheme
        else spec.defaultScheme,
        host = host,
        port = port.takeIf { it.toIntOrNull() in 1..65535 }.orEmpty(),
        path = path
    )
}

/**
 * 旧单地址框拼法保留兼容（其他调用方）：只填主机时补默认协议/端口，
 * 带基础路径（如 Jellyfin /jellyfin）也在路径前补默认端口；
 * 媒体类型地址内嵌恰为 /dav 属旧默认泄漏，清除（WebDAV 保留）；
 * 显式非默认协议（如 https 反代）不补类型端口，已写端口原样保留。
 */
fun mobileMountUrlWithDefaults(type: String, raw: String): String {
    val spec = mobileMountSpec(type)
    var addr = raw.trim().trimEnd('/')
    if (addr.isBlank() || spec.isLocal) return addr
    val hasScheme = addr.startsWith("http://", true) ||
        addr.startsWith("https://", true) ||
        addr.startsWith("smb://", true)
    if (!hasScheme) addr = "${spec.defaultScheme}://$addr"
    val scheme = addr.substringBefore("://").lowercase()
    val rest = addr.substringAfter("://")
    val authority = rest.substringBefore('/')
    var path = rest.substringAfter('/', "")
        .let { if (it.isEmpty()) "" else "/$it" }
    val isMedia = spec.usernameRequired
    if (isMedia && path.trimEnd('/') == "/dav") path = ""
    val hostPort = authority.substringAfterLast('@')
    val hasPort = if (hostPort.startsWith("[")) {
        hostPort.substringAfter("]:", "").toIntOrNull() != null
    } else {
        hostPort.contains(':') &&
            hostPort.substringAfterLast(':', "").toIntOrNull() != null
    }
    val portSuffix = if (!hasPort && spec.defaultPort > 0 &&
        scheme == spec.defaultScheme
    ) ":${spec.defaultPort}" else ""
    return "$scheme://$authority$portSuffix$path"
}

/** 智能粘贴解析结果（仅本机内存，预览打码，填入后清空粘贴框）。 */
data class MobileSmartPaste(
    val type: String,
    val scheme: String,
    val host: String,
    val port: String,
    val path: String,
    val name: String,
    val username: String,
    val password: String
)

private fun mobileSmartDecode(s: String): String =
    runCatching { URLDecoder.decode(s, "UTF-8") }.getOrDefault(s)

private fun mobileSmartTypeFromText(text: String): String {
    val s = text.lowercase()
    return when {
        Regex("极空间|极影视|zspace|jikongjian").containsMatchIn(s) -> "极空间影视"
        Regex("飞牛|feiniu|fnnas|fnos").containsMatchIn(s) -> "飞牛影视"
        Regex("绿联|ugreen").containsMatchIn(s) -> "绿联云"
        s.contains("jellyfin") -> "Jellyfin"
        s.contains("emby") -> "Emby"
        Regex("webdav|davs?://").containsMatchIn(s) -> "WebDAV"
        Regex("smb|cifs").containsMatchIn(s) -> "SMB"
        else -> ""
    }
}

/**
 * 智能粘贴本地解析：完整链接、带标签文本（地址/账号/密码…）、
 * JSON 字段、裸主机均可；不联网、不上报。解析不出返回 null。
 */
fun mobileParseSmartPaste(raw: String): MobileSmartPaste? {
    val text = raw.trim().take(4096)
    if (text.isEmpty()) return null
    val fields = mutableMapOf<String, String>()
    val labelRegex = Regex(
        "(?<![A-Za-z])(类型|type|名称|name|服务器地址|地址|server|url|host|端口|port|" +
            "路径|path|账号|用户名|username|user|密码|password|pass)\\s*[:：=]\\s*",
        RegexOption.IGNORE_CASE
    )
    val keyOf = mapOf(
        "类型" to "type", "type" to "type", "名称" to "name", "name" to "name",
        "服务器地址" to "address", "地址" to "address", "server" to "address",
        "url" to "address", "host" to "address", "端口" to "port",
        "port" to "port", "路径" to "path", "path" to "path",
        "账号" to "username", "用户名" to "username", "username" to "username",
        "user" to "username", "密码" to "password", "password" to "password",
        "pass" to "password"
    )
    val hits = labelRegex.findAll(text).toList()
    hits.forEachIndexed { index, match ->
        val end = hits.getOrNull(index + 1)?.range?.first ?: text.length
        val value = text.substring(match.range.last + 1, end)
            .substringBefore('\n').trim().trimEnd(',', '，', ';', '；')
        val key = keyOf[match.groupValues[1].lowercase()]
        if (key != null && value.isNotEmpty() && key !in fields) {
            fields[key] = value
        }
    }
    if (text.startsWith("{")) {
        listOf("type", "name", "address", "serverUrl", "url", "host",
            "port", "path", "username", "password").forEach { key ->
            val value = Regex(
                "\"$key\"\\s*:\\s*(?:\"([^\"]*)\"|(\\d+))"
            ).find(text)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
            val mapped = when (key) {
                "serverUrl", "url", "host" -> "address"
                else -> key
            }
            if (!value.isNullOrEmpty() && mapped !in fields) fields[mapped] = value
        }
    }
    var address = fields["address"].orEmpty()
    if (address.isEmpty()) {
        address = Regex(
            "(?:webdav|davs|https?|smb|emby|jellyfin)://[^\\s\"'<>，。；;]+",
            RegexOption.IGNORE_CASE
        ).find(text)?.value.orEmpty()
    }
    if (address.isEmpty()) {
        address = Regex(
            "(?:^|\\s)(((?:\\d{1,3}\\.){3}\\d{1,3}|localhost|" +
                "[a-z0-9-]+(?:\\.[a-z0-9-]+)+)(?::\\d{1,5})?(?:/[^\\s\"'<>]*)?)",
            RegexOption.IGNORE_CASE
        ).find(text)?.groupValues?.getOrNull(1).orEmpty()
    }
    if (address.isEmpty()) return null
    address = address.trimEnd('。', '，', '；', ';')
    var type = mobileSmartTypeFromText(fields["type"].orEmpty())
        .ifEmpty { mobileSmartTypeFromText(text) }
    var scheme = Regex("^([a-z][a-z0-9+.-]*)://", RegexOption.IGNORE_CASE)
        .find(address)?.groupValues?.getOrNull(1)?.lowercase().orEmpty()
    when (scheme) {
        "webdav" -> { scheme = "http"; if (type.isEmpty()) type = "WebDAV" }
        "davs" -> { scheme = "https"; if (type.isEmpty()) type = "WebDAV" }
        "emby" -> { scheme = "http"; if (type.isEmpty()) type = "Emby" }
        "jellyfin" -> { scheme = "http"; if (type.isEmpty()) type = "Jellyfin" }
        "smb" -> if (type.isEmpty()) type = "SMB"
    }
    if (scheme.isEmpty()) {
        scheme = if (fields["port"] == "443" || type == "绿联云") "https" else "http"
        address = "$scheme://$address"
    } else if (scheme !in listOf("http", "https", "smb")) {
        return null
    }
    val parts = mobileMountSplitUrl(type.ifEmpty { "WebDAV" }, address)
    if (parts.host.isBlank()) return null
    // userinfo 凭据拆到账号/密码，不留在地址。
    val authority = address.substringAfter("://").substringBefore('/')
    val userInfo = if (authority.contains('@')) {
        authority.substringBeforeLast('@')
    } else ""
    val port = fields["port"]?.takeIf { it.toIntOrNull() in 1..65535 }
        ?: parts.port
    if (type.isEmpty()) {
        type = when (port) {
            "8021" -> "极空间影视"
            "8005" -> "飞牛影视"
            "9443" -> "绿联云"
            else -> ""
        }
    }
    val path = fields["path"]?.let {
        if (it.startsWith("/")) it else "/$it"
    } ?: parts.path
    return MobileSmartPaste(
        type = type,
        scheme = scheme,
        host = parts.host,
        port = port,
        path = path.removeSuffix("/web/index.html")
            .removeSuffix("/web").let { if (it == "/") "" else it },
        name = fields["name"].orEmpty(),
        username = fields["username"]
            ?: mobileSmartDecode(userInfo.substringBefore(':')),
        password = fields["password"]
            ?: if (userInfo.contains(':')) {
                mobileSmartDecode(userInfo.substringAfter(':'))
            } else ""
    )
}

/** 打码预览：只露协议/端口/类型与凭据有无，主机打码，路径只说有无。 */
fun mobileSmartPastePreview(parsed: MobileSmartPaste, fallbackType: String): String {
    val type = parsed.type.ifEmpty { fallbackType }
    val host = parsed.host.trim('[', ']')
    val masked = if (host.length <= 2) "***" else {
        val dot = host.lastIndexOf('.')
        if (dot > 0) host.take(2) + "***." + host.substring(dot + 1)
        else host.take(2) + "***"
    }
    return "预览（本地解析，已打码）：$type · ${parsed.scheme}://$masked" +
        (if (parsed.port.isNotEmpty()) ":${parsed.port}" else "") +
        (if (parsed.path.isNotEmpty()) "（含路径）" else "（根路径）") +
        " · 账号" + (if (parsed.username.isNotEmpty()) "已填（打码）" else "无") +
        " · 密码" + (if (parsed.password.isNotEmpty()) "已填（打码）" else "无") +
        (if (type == "SMB") " · SMB 尚未接通，不能保存" else "")
}

/**
 * 8 类型图标网格（4 列 × 2 行对齐）：选中高亮，点哪个切哪个表单。
 * 无品牌图片素材，用文字字标，不造假图标；整行不横向滚动、不切字。
 */
@Composable
fun MobileMountTypeGrid(
    glass: GlassState,
    selectedType: String,
    onSelect: (String) -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        mobileMountTypeSpecs.chunked(4).forEach { rowSpecs ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                rowSpecs.forEach { spec ->
                    val selected = spec.type == selectedType
                    Column(
                        modifier = Modifier.weight(1f)
                            .then(
                                if (selected) {
                                    Modifier.clip(RoundedCornerShape(14.dp))
                                        .background(glass.accent.copy(alpha = 0.22f))
                                } else {
                                    Modifier.buluskyGlassSurface(glass, 14.dp)
                                }
                            )
                            .clickable { onSelect(spec.type) }
                            .padding(vertical = 10.dp, horizontal = 2.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Box(
                            modifier = Modifier.size(38.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(
                                    if (selected) glass.accent
                                    else glass.accent.copy(alpha = 0.16f)
                                ),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                spec.monogram,
                                color = if (selected) Color(0xFF04222B) else glass.accent,
                                fontSize = if (spec.monogram.length > 2) 11.sp else 13.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1
                            )
                        }
                        Text(
                            spec.type,
                            color = if (selected) glass.textPrimary else glass.textSecondary,
                            fontSize = 12.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            textAlign = TextAlign.Center
                        )
                    }
                }
            }
        }
    }
}

/** 已挂载列表行：与添加表单分区，启停/编辑/删除接线由调用方传入。 */
@Composable
fun MobileMountListRow(
    glass: GlassState,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, color = glass.textPrimary, fontSize = 14.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            Text(
                subtitle, color = glass.textSecondary, fontSize = 11.sp,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        androidx.compose.material3.Switch(checked = enabled, onCheckedChange = onToggle)
        androidx.compose.material3.TextButton(onClick = onEdit) {
            Text("编辑", color = glass.accent)
        }
        androidx.compose.material3.TextButton(onClick = onDelete) {
            Text("删除", color = Color(0xFFF28B82))
        }
    }
}
