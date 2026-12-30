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

/**
 * 手机端挂载类型规格（图标切换表单，v20）：
 * 8 种类型点图标切换同一位置的表单，不再纵向堆叠 8 份表单。
 * 默认协议/端口只在用户未填写时补齐，用户写了什么用什么，不覆盖。
 */
data class MobileMountTypeSpec(
    val type: String,
    val monogram: String,
    val defaultScheme: String = "http",
    val defaultPort: Int = 0,
    val passwordOptional: Boolean = false,
    val hint: String = ""
)

val mobileMountTypeSpecs: List<MobileMountTypeSpec> = listOf(
    MobileMountTypeSpec(
        "WebDAV", "WD",
        hint = "路径默认 /dav；填其他路径会自动识别。账号密码只加密存本机。"
    ),
    MobileMountTypeSpec(
        "Emby", "Em", defaultPort = 8096,
        hint = "Emby 媒体服务器，登录后同步影视库。只填主机时自动补 http 与 8096 端口。"
    ),
    MobileMountTypeSpec(
        "Jellyfin", "Jf", defaultPort = 8096,
        hint = "Jellyfin 媒体服务器，登录后同步影视库。只填主机时自动补 http 与 8096 端口。"
    ),
    MobileMountTypeSpec(
        "飞牛影视", "飞牛", defaultPort = 8005, passwordOptional = true,
        hint = "飞牛影视默认 HTTP 8005，密码可不填。走媒体服务登录，未经真机验证的机型可能不兼容。"
    ),
    MobileMountTypeSpec(
        "绿联云", "绿联", defaultScheme = "https", defaultPort = 9443,
        passwordOptional = true,
        hint = "绿联云默认 HTTPS 9443，密码可不填。自签证书登录失败时可关闭证书校验（只对这一挂载生效）。"
    ),
    MobileMountTypeSpec(
        "极空间影视", "极空", defaultPort = 8021,
        hint = "极空间影视默认 HTTP 8021。走媒体服务登录，未经真机验证的机型可能不兼容。"
    ),
    MobileMountTypeSpec(
        "SMB", "SMB",
        hint = "SMB 尚未接通（待引入 SMB 客户端依赖后实现），当前不能保存。请在 NAS/电脑上开启 WebDAV 后用 WebDAV 挂载。"
    ),
    MobileMountTypeSpec(
        "本地影片", "本地",
        hint = "通过系统授权选择本地文件夹，重启/升级后仍可读。"
    )
)

fun mobileMountSpec(type: String): MobileMountTypeSpec =
    mobileMountTypeSpecs.firstOrNull { it.type == type } ?: mobileMountTypeSpecs.first()

/**
 * 地址默认值补齐：用户只填主机（无协议/无端口）时按类型补默认协议与端口；
 * 已写协议或端口的原样保留（去尾斜杠）。带路径的地址不补端口，避免拼错。
 */
fun mobileMountUrlWithDefaults(type: String, raw: String): String {
    val spec = mobileMountSpec(type)
    var addr = raw.trim().trimEnd('/')
    if (addr.isBlank()) return addr
    val hasScheme = addr.startsWith("http://", true) || addr.startsWith("https://", true)
    if (!hasScheme) addr = "${spec.defaultScheme}://$addr"
    if (spec.defaultPort > 0) {
        val afterScheme = addr.substringAfter("://")
        val hostPort = afterScheme.substringBefore('/')
        val hasPath = afterScheme.contains('/')
        // IPv6 字面量带方括号时端口在 ]: 后；普通主机看最后一个冒号后是否为数字。
        val hasPort = if (hostPort.startsWith("[")) {
            hostPort.substringAfter("]:", "").toIntOrNull() != null
        } else {
            hostPort.substringAfterLast(':', "").toIntOrNull() != null &&
                hostPort.contains(':')
        }
        if (!hasPort && !hasPath) addr = "$addr:${spec.defaultPort}"
    }
    return addr
}

/** 地址输入框占位提示：展示该类型默认协议/端口形态，不预填假地址。 */
fun mobileMountUrlPlaceholder(type: String): String {
    val spec = mobileMountSpec(type)
    return if (spec.defaultPort > 0) {
        "${spec.defaultScheme}://主机:${spec.defaultPort}（只填主机自动补齐）"
    } else {
        "${spec.defaultScheme}://主机:端口"
    }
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
