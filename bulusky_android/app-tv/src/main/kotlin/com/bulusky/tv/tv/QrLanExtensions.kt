package com.bulusky.tv.tv

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import android.view.KeyEvent
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.security.MessageDigest

/**
 * 局域网扫码服务的边界模块（与 QrSubscriptionServer 解耦，可独立审计/移除）：
 * LAN-only 判定、限流、手机遥控按键映射、配置导出脱敏、APK 推送安装的
 * 开关/签名校验/系统安装器会话。全部不记录令牌、配对码、密码或完整地址。
 */

/** LAN-only：只接受回环、私有网段与链路本地；公网/CGNAT/组播一律拒绝。 */
object QrLanGuard {
    fun isLanClient(address: InetAddress?): Boolean {
        if (address == null) return false
        if (address.isLoopbackAddress || address.isLinkLocalAddress) return true
        if (address.isMulticastAddress || address.isAnyLocalAddress) return false
        return when (address) {
            is Inet4Address -> {
                val b = address.address
                if (b.size != 4) return false
                val a = b[0].toInt() and 0xFF
                val c = b[1].toInt() and 0xFF
                when {
                    a == 10 -> true                       // 10.0.0.0/8
                    a == 172 && c in 16..31 -> true       // 172.16.0.0/12
                    a == 192 && c == 168 -> true          // 192.168.0.0/16
                    // 100.64.0.0/10（CGNAT/部分隧道）不在家庭局域网口径内，拒绝。
                    else -> false
                }
            }
            is Inet6Address -> address.isSiteLocalAddress // fc00::/7 ULA
            else -> false
        }
    }
}

/**
 * 按来源 IP 限流（滑动窗口，内存有界）：
 * - 一般请求 240/分钟（管理页加载+提交足够，刷接口会被挡）；
 * - 遥控按键 900/分钟（长按连发约 8 次/秒）；
 * - 认证失败 10 次/5 分钟后该 IP 认证类请求封禁 5 分钟（配对码爆破兜底，
 *   与 PairingManager 自身锁定叠加）。
 */
class QrRateLimiter {
    private val lock = Any()
    private val generalHits = HashMap<String, ArrayDeque<Long>>()
    private val remoteHits = HashMap<String, ArrayDeque<Long>>()
    private val authFailures = HashMap<String, ArrayDeque<Long>>()
    private val authBlockedUntil = HashMap<String, Long>()

    private fun tryAcquire(
        map: HashMap<String, ArrayDeque<Long>>, ip: String,
        limit: Int, windowMs: Long, now: Long
    ): Boolean = synchronized(lock) {
        if (map.size > MAX_TRACKED_IPS && !map.containsKey(ip)) {
            // 有界内存：超限时清掉最旧的窗口，绝不无界增长被打爆。
            map.entries.removeAll { (_, q) ->
                q.removeAll { now - it >= windowMs }; q.isEmpty()
            }
            if (map.size > MAX_TRACKED_IPS) return@synchronized false
        }
        val queue = map.getOrPut(ip) { ArrayDeque() }
        while (queue.isNotEmpty() && now - queue.first() >= windowMs) {
            queue.removeFirst()
        }
        if (queue.size >= limit) false else { queue.addLast(now); true }
    }

    fun tryGeneral(ip: String): Boolean =
        tryAcquire(generalHits, ip, 240, 60_000L, System.currentTimeMillis())

    fun tryRemote(ip: String): Boolean =
        tryAcquire(remoteHits, ip, 900, 60_000L, System.currentTimeMillis())

    fun isAuthBlocked(ip: String): Boolean = synchronized(lock) {
        val until = authBlockedUntil[ip] ?: 0L
        if (until > System.currentTimeMillis()) true
        else { authBlockedUntil.remove(ip); false }
    }

    fun recordAuthFailure(ip: String) {
        val now = System.currentTimeMillis()
        synchronized(lock) {
            val queue = authFailures.getOrPut(ip) { ArrayDeque() }
            while (queue.isNotEmpty() && now - queue.first() >= AUTH_WINDOW_MS) {
                queue.removeFirst()
            }
            queue.addLast(now)
            if (queue.size >= AUTH_FAILURE_LIMIT) {
                authBlockedUntil[ip] = now + AUTH_BLOCK_MS
                queue.clear()
            }
            if (authFailures.size > MAX_TRACKED_IPS) {
                authFailures.entries.removeAll { (_, q) -> q.isEmpty() }
            }
        }
    }

    private companion object {
        const val MAX_TRACKED_IPS = 256
        const val AUTH_WINDOW_MS = 5L * 60L * 1000L
        const val AUTH_BLOCK_MS = 5L * 60L * 1000L
        const val AUTH_FAILURE_LIMIT = 10
    }
}

/**
 * 手机遥控按键白名单。HOME 不映射为系统 KEYCODE_HOME（普通应用注入不了，
 * 注入了也不会被系统当主页键处理）；由电视端回调做应用内回主页。
 * 音量由电视端走 AudioManager（dispatchKeyEvent 的音量键不保证生效）。
 */
enum class RemoteKey(val wire: String, val keyCode: Int) {
    UP("up", KeyEvent.KEYCODE_DPAD_UP),
    DOWN("down", KeyEvent.KEYCODE_DPAD_DOWN),
    LEFT("left", KeyEvent.KEYCODE_DPAD_LEFT),
    RIGHT("right", KeyEvent.KEYCODE_DPAD_RIGHT),
    OK("ok", KeyEvent.KEYCODE_DPAD_CENTER),
    BACK("back", KeyEvent.KEYCODE_BACK),
    HOME("home", -1),
    MENU("menu", KeyEvent.KEYCODE_MENU),
    VOL_UP("vol_up", KeyEvent.KEYCODE_VOLUME_UP),
    VOL_DOWN("vol_down", KeyEvent.KEYCODE_VOLUME_DOWN),
    MUTE("mute", KeyEvent.KEYCODE_VOLUME_MUTE),
    PLAY_PAUSE("play_pause", KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE),
    CH_UP("ch_up", KeyEvent.KEYCODE_CHANNEL_UP),
    CH_DOWN("ch_down", KeyEvent.KEYCODE_CHANNEL_DOWN);

    companion object {
        fun fromWire(value: String): RemoteKey? =
            values().firstOrNull { it.wire == value.trim().lowercase() }
    }
}

/** 配置导出脱敏：凭据永不导出，含凭据的地址只留 scheme://host[:port]/path。 */
object ConfigExportSanitizer {
    private val sensitiveKeyParts = listOf(
        "password", "passwd", "token", "secret", "api_key", "apikey",
        "key", "credential", "auth", "cookie", "pin"
    )

    fun isSensitiveSettingKey(key: String): Boolean {
        val k = key.lowercase()
        return sensitiveKeyParts.any { k.contains(it) }
    }

    /**
     * 返回 (脱敏后地址, 是否发生过遮蔽)。userinfo、query、fragment 一律去掉
     * （订阅地址的 query 常含令牌）；非 http(s) 或无法解析返回空串+遮蔽标记。
     */
    fun sanitizeUrl(raw: String): Pair<String, Boolean> {
        val value = raw.trim()
        val schemeEnd = value.indexOf("://")
        if (schemeEnd <= 0) return "" to true
        val scheme = value.substring(0, schemeEnd).lowercase()
        if (scheme !in setOf("http", "https", "rtsp", "rtmp")) return "" to true
        var rest = value.substring(schemeEnd + 3)
        var redacted = false
        val hashIdx = rest.indexOf('#')
        if (hashIdx >= 0) { rest = rest.substring(0, hashIdx); redacted = true }
        val queryIdx = rest.indexOf('?')
        if (queryIdx >= 0) { rest = rest.substring(0, queryIdx); redacted = true }
        val slashIdx = rest.indexOf('/')
        val authority = if (slashIdx >= 0) rest.substring(0, slashIdx) else rest
        val path = if (slashIdx >= 0) rest.substring(slashIdx) else ""
        val hostPort = if (authority.contains('@')) {
            redacted = true
            authority.substringAfterLast('@')
        } else authority
        if (hostPort.isBlank() || hostPort.any { it.isWhitespace() }) return "" to true
        return "$scheme://$hostPort$path" to redacted
    }
}

/** APK 推送安装开关：默认关闭，只能在电视设置里显式打开（手机端无权开启）。 */
object ApkPushSettings {
    private const val PREF_NAME = "bulusky_tv_state"
    const val PREF_KEY = "pref_apk_push_enabled"

    fun isEnabled(context: Context): Boolean = runCatching {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getBoolean(PREF_KEY, false)
    }.getOrDefault(false)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(PREF_KEY, enabled).apply()
    }
}

data class ApkPushCandidate(
    val packageName: String,
    val versionName: String,
    val versionCode: Long,
    val sizeBytes: Long
)

/**
 * APK 推送校验（安装前硬门槛，任一不过即拒绝且不拉起安装器）：
 * 只允许与本应用同包名、同签名证书的覆盖更新包；降级包拒绝；
 * 其它应用的 APK 一律拒绝（手机推送不是通用装包通道）。
 */
object ApkPushVerifier {
    fun verify(context: Context, apkFile: File): Pair<ApkPushCandidate?, String?> {
        val pm = context.packageManager
        val archive = archiveInfo(pm, apkFile)
            ?: return null to "安装包无法解析，已拒绝"
        val pkg = archive.packageName.orEmpty()
        if (pkg != context.packageName) {
            return null to "只允许推送 Bulusky 自身更新包，其它应用安装包已拒绝"
        }
        val installed = runCatching {
            packageInfo(pm, context.packageName)
        }.getOrNull() ?: return null to "无法读取本机应用信息，已拒绝"
        val archiveCerts = signingCertDigests(archive)
        val installedCerts = signingCertDigests(installed)
        if (archiveCerts.isEmpty() || installedCerts.isEmpty() ||
            archiveCerts != installedCerts
        ) {
            return null to "安装包签名与本机 Bulusky 不一致，已拒绝"
        }
        val candidateCode = longVersionCode(archive)
        if (candidateCode < longVersionCode(installed)) {
            return null to "安装包版本低于当前版本（降级），已拒绝"
        }
        return ApkPushCandidate(
            packageName = pkg,
            versionName = archive.versionName.orEmpty(),
            versionCode = candidateCode,
            sizeBytes = apkFile.length()
        ) to null
    }

    @Suppress("DEPRECATION")
    private fun archiveInfo(pm: PackageManager, file: File): PackageInfo? {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return runCatching { pm.getPackageArchiveInfo(file.absolutePath, flags) }
            .getOrNull()
    }

    @Suppress("DEPRECATION")
    private fun packageInfo(pm: PackageManager, pkg: String): PackageInfo {
        val flags = if (Build.VERSION.SDK_INT >= 28) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            PackageManager.GET_SIGNATURES
        }
        return if (Build.VERSION.SDK_INT >= 33) {
            pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(flags.toLong()))
        } else {
            pm.getPackageInfo(pkg, flags)
        }
    }

    @Suppress("DEPRECATION")
    private fun signingCertDigests(info: PackageInfo): Set<String> {
        val certs: List<ByteArray> = if (Build.VERSION.SDK_INT >= 28) {
            val signing = info.signingInfo ?: return emptySet()
            val signers = if (signing.hasMultipleSigners()) {
                signing.apkContentsSigners
            } else {
                signing.signingCertificateHistory
            }
            signers?.map { it.toByteArray() }.orEmpty()
        } else {
            info.signatures?.map { it.toByteArray() }.orEmpty()
        }
        return certs.map { bytes ->
            MessageDigest.getInstance("SHA-256").digest(bytes)
                .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        }.toSet()
    }

    @Suppress("DEPRECATION")
    private fun longVersionCode(info: PackageInfo): Long =
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode
        else info.versionCode.toLong()
}

/**
 * 经系统 PackageInstaller 会话安装（系统还会再弹一次安装确认）：
 * 不需要 FileProvider，不静默安装。结果经动态注册的广播接收器处理，
 * PENDING_USER_ACTION 时拉起系统确认页。
 */
object ApkPushInstaller {
    private const val ACTION_RESULT = "com.bulusky.tv.APK_PUSH_RESULT"
    @Volatile
    private var receiverRegistered = false

    fun install(context: Context, apkFile: File): String? {
        val appContext = context.applicationContext
        if (Build.VERSION.SDK_INT >= 26 &&
            !appContext.packageManager.canRequestPackageInstalls()
        ) {
            return "电视未允许 Bulusky 安装应用，请先在系统设置中授权后再推送"
        }
        ensureReceiver(appContext)
        return runCatching {
            val installer = appContext.packageManager.packageInstaller
            val params = PackageInstaller.SessionParams(
                PackageInstaller.SessionParams.MODE_FULL_INSTALL
            ).apply {
                setAppPackageName(appContext.packageName)
                if (Build.VERSION.SDK_INT >= 31) {
                    setRequireUserAction(
                        PackageInstaller.SessionParams.USER_ACTION_REQUIRED
                    )
                }
            }
            val sessionId = installer.createSession(params)
            installer.openSession(sessionId).use { session ->
                apkFile.inputStream().use { input ->
                    session.openWrite("bulusky-push.apk", 0, apkFile.length())
                        .use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                }
                val intent = Intent(ACTION_RESULT).setPackage(appContext.packageName)
                val pending = PendingIntent.getBroadcast(
                    appContext, sessionId, intent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
                )
                session.commit(pending.intentSender)
            }
            null
        }.getOrElse { e ->
            Log.w("BuluskyQr", "apk push install failed: " + e.javaClass.simpleName)
            "拉起系统安装失败，请在电视上重试"
        }
    }

    private fun ensureReceiver(context: Context) {
        if (receiverRegistered) return
        synchronized(this) {
            if (receiverRegistered) return
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(ctx: Context, intent: Intent) {
                    val status = intent.getIntExtra(
                        PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE
                    )
                    when (status) {
                        PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                            @Suppress("DEPRECATION")
                            val confirm = intent.getParcelableExtra<Intent>(
                                Intent.EXTRA_INTENT
                            )
                            if (confirm != null) {
                                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                runCatching { ctx.startActivity(confirm) }
                            }
                        }
                        PackageInstaller.STATUS_SUCCESS ->
                            Log.i("BuluskyQr", "apk push install success")
                        else ->
                            Log.w("BuluskyQr", "apk push install status=$status")
                    }
                }
            }
            val filter = IntentFilter(ACTION_RESULT)
            if (Build.VERSION.SDK_INT >= 33) {
                context.registerReceiver(
                    receiver, filter, Context.RECEIVER_NOT_EXPORTED
                )
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                context.registerReceiver(receiver, filter)
            }
            receiverRegistered = true
        }
    }
}

/** 导出 JSON 顶层结构校验（导入侧共用）：只认 bulusky-config v1。 */
object ConfigTransferFormat {
    const val FORMAT = "bulusky-config"
    const val VERSION = 1
    const val MAX_IMPORT_CHARS = 2 * 1024 * 1024

    fun parse(raw: String): JSONObject? {
        if (raw.isBlank() || raw.length > MAX_IMPORT_CHARS) return null
        val obj = runCatching { JSONObject(raw) }.getOrNull() ?: return null
        if (obj.optString("format") != FORMAT) return null
        if (obj.optInt("version", 0) != VERSION) return null
        return obj
    }
}
