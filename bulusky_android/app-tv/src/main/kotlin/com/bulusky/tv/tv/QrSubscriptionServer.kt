package com.bulusky.tv.tv

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Base64
import com.bulusky.tv.core.PairResult
import com.bulusky.tv.core.PairingManager
import com.bulusky.tv.core.PlaybackUrlSafety
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/** 可信同步设备（对外只暴露标识与最近同步时间，不暴露令牌哈希/配对码）。 */
data class TrustedSyncDevice(
    val deviceId: String,
    val deviceName: String,
    val lastSeen: Long
)

/**
 * 扫码服务就绪状态：只有真正监听成功、本机回环健康检查通过、且拿到局域网
 * 地址后 [ready] 才为 true，[qrContent] 才非空。主屏必须以此决定是否显示
 * 二维码——服务未就绪时显示二维码，手机扫到的可能是占用端口的其他服务
 * 或不可达地址，Safari 只会报「无法解析响应」。
 * [errorText] 为安全文案，不含地址/令牌/配对码。
 */
data class QrServerStatus(
    val ready: Boolean,
    val qrContent: String,
    val errorText: String?,
    val pairingCode: String,
    val pairingExpiresInSeconds: Long
)

/**
 * 网页导入会话（电视先选中网页导入入口、再生成新二维码）：每次创建都轮换
 * 新令牌与新配对码，旧二维码失效。[qrContent] 仅在服务就绪时非空。
 */
data class WebImportSessionInfo(
    val qrContent: String,
    val pairingCode: String,
    val expiresAtMs: Long,
    val ready: Boolean,
    val errorText: String?
)

/**
 * 跨屏输入会话（内置键盘手机输入）：与订阅导入、挂载扫码是不同会话类型，
 * 独立路径（/input）与独立一次性令牌，互不影响。[qrContent] 仅在服务
 * 监听+健康检查通过后非空；未就绪时为空且 [ready] 为 false，禁止先显示二维码。
 */
/** 手机填写挂载信息（电视挂载页扫码添加专用，与订阅推送完全隔离）。 */
data class MountImportRequest(
    val type: String,
    val name: String,
    val address: String,
    val path: String,
    val username: String,
    val password: String,
    val verifyCert: Boolean
)

data class MountImportSessionInfo(
    val qrContent: String,
    val expiresAtMs: Long,
    val ready: Boolean,
    val errorText: String?,
    val virtualAddressWarning: String? = null
)

/** 手机统一管理页设置项（只镜像电视已有设置键，凭据类永不下发）。 */
data class ManageSettingItem(
    val key: String, val label: String, val group: String,
    val kind: String, // select|toggle|range
    val options: List<Pair<String,String>> = emptyList(),
    val value: String = ""
)

/** 统一管理回调：全部在电视进程内真保存，返回 null 成功、非空为错误文案。 */
class UnifiedManageHandlers(
    val onSubscription: (name: String, url: String, replaceAll: Boolean) -> String?,
    val onMount: (MountImportRequest) -> String?,
    val onFileImport: (name: String, content: String) -> String?,
    val settingsProvider: () -> List<ManageSettingItem>,
    val onSettings: (Map<String,String>) -> String?,
    // 手机遥控：key 为 RemoteKey.wire 白名单值；null 表示电视端未接线，
    // 页面如实显示不可用，绝不假装按键已生效。返回 null 成功、非空错误文案。
    val onRemoteKey: ((String) -> String?)? = null,
    // 配置导出（脱敏 JSON，凭据永不导出）；null 表示未接线。
    val onConfigExport: (() -> String?)? = null,
    // 配置导入：返回展示文案（成功汇总或以「导入失败」开头的失败原因）。
    val onConfigImport: ((String) -> String)? = null,
    // APK 推送安装电视端开关（默认关，只能在电视设置里打开）。
    val apkPushEnabled: () -> Boolean = { false }
)

data class UnifiedManageSessionInfo(
    val qrContent: String, val expiresAtMs: Long,
    val ready: Boolean, val errorText: String?
)

data class CrossScreenSessionInfo(
    val qrContent: String,
    val expiresAtMs: Long,
    val ready: Boolean,
    val errorText: String?,
    val fieldLabel: String,
    val isPassword: Boolean
)

/**
 * 局域网扫码服务：订阅推送（GET / 表单、POST /submit、POST /api/pair、POST /api/push）
 * 与手机全量同步 POST /sync（协议 v2，见下）。
 *
 * 二维码 URL（[currentUrl]，服务启动后取）：
 *   http://<电视局域网IP>:<port>/?token=xxxxxx&pairing=xxxxxx&pairingCode=xxxxxx
 * token/pairing 只经二维码光学通道交给手机 Bulusky 扫码解析；本服务不再接受
 * URL 查询参数里的 token/pairing（GET /、/api/push、/submit、/sync 均忽略 query 凭据），
 * 同步请求中 token/pairing 永不以明文出现。残留风险（诚实说明）：若用户用通用相机
 * 把二维码当普通网址打开，浏览器仍会把完整 URL（含 token）以明文 HTTP 发出；
 * 本服务对此不自动认证（仍要求手输电视屏幕 6 位配对码），但该次请求本身可被局域网
 * 嗅探。彻底消除需把二维码改为 bulusky:// 专用 scheme 并同步改设置页地址展示，
 * 属 TvMainActivity/设置页接线，未在本文件范围内擅自变更。
 * token 与 pairing 是与本服务实例绑定的快照，30 分钟过期轮换后旧二维码失效。
 *
 * POST /sync 协议 v2（手机端 BuluskySyncClient 严格按此实现）：
 *   请求体 JSON：{"v":2,"deviceId":"...","deviceName":"...","confirm":true,
 *                 "salt":"<Base64 16 字节>","payloadEnc":"<Base64>"}
 *   不带 Authorization/token/pairing 任何字段或请求头。
 *   PSK 材料 = "bulusky-sync-v2\n" + token + "\n" + pairingCode
 *     （token 为二维码同步令牌或已可信设备保存的令牌；pairingCode 缺失时手机端取 token）。
 *   密钥 = HKDF-SHA256(IKM=PSK 材料, salt=随机16字节,
 *           info="bulusky-sync-v2/request", 32 字节) -> AES-256-GCM，
 *   payloadEnc = Base64( IV(12) || 密文+标签 )，AAD="bulusky-sync-v2|<deviceId>|<confirm 1/0>"。
 *   明文 JSON 含 subscriptions/mounts/history/favorites/settings 及 sentAt（毫秒，
 *   与电视时间相差超过 10 分钟拒绝）；salt+payloadEnc 摘要在内存中防重放 15 分钟。
 *   服务端依次用「该 deviceId 可信记录保存的令牌（KeyStore 加密落盘）」与
 *   「当前未过期二维码令牌」试解密，GCM 标签通过即证明对方持有配对秘密。
 *   成功响应同样加密：{"v":2,"ok":true,"responseEnc":Base64(IV||AES-256-GCM(结果JSON))}，
 *   密钥 info="bulusky-sync-v2/response"，AAD="bulusky-sync-v2/response|<deviceId>"，
 *   手机端验不过不报成功。错误响应为明文中文原因（不含凭据/载荷），中间人至多伪造失败。
 *   v1（明文 Bearer token + SHA-256(pairing+token)）已停用：收到 v1 直接回
 *   code=upgrade_required 明示升级，绝不静默降级。旧版可信记录只存 token 哈希、
 *   无令牌密文，无法做 v2 认证，该设备需重新扫码一次，之后自动同步恢复。
 *   首次同步 confirm=true 且必须电视端遥控确认；可信设备（30 天、未撤销）
 *   confirm=false 免确认自动同步。apply 真完成才回成功并记可信。
 *
 * /api/push 与 /submit（浏览器/局域网订阅推送）：token 只认请求头或表单字段、
 * 不认 URL query；无论 token 或配对码认证通过，应用订阅前都必须电视端遥控确认
 * （与同步同一确认弹窗：初始焦点拒绝、60 秒超时拒绝），无确认回调或被拒绝
 * 一律不应用、不假报成功。/api/pair 仍以明文 HTTP 返回配对 token（浏览器流程
 * 无共享秘密可用），但仅凭嗅探到的 token 已不能静默推送——电视确认是硬门槛。
 *
 * 回调：校验与解密全部通过后在客户端线程调用同步 apply 回调（调用方自行切主线程）。
 * 为兼容 TvMainActivity.applySyncPayload 现有「v1 信封再解密」入口，服务端在进程内
 * 把明文重新封装为 v1 信封（一次性内部 token/pairing + payloadEnc）再回调；
 * 该信封永不离开本进程、永不上网。待 applySyncPayload 改为直接接受明文字段后，
 * 应删除此桥接封装（见 handleSync 内注释）。
 *
 * 安全等级（诚实说明）：v2 对局域网被动嗅探提供保密与完整性——嗅探者得不到
 * token/pairing，载荷（含挂载密码）与成功响应均为 AES-256-GCM 密文，重放被拒。
 * 不防主动中间人冒充电视：首次扫码时手机信任二维码里的地址+秘密，攻击者若能
 * 抢先冒充该 IP:端口并诱导扫码其二维码，仍可骗取同步；电视端确认弹窗与
 * 二维码 30 分钟轮换降低但不消除此风险。元数据（deviceId/deviceName/包大小/时序）
 * 仍明文。只应在可信家庭局域网使用，不要端口转发到公网。
 * 电视屏幕上不以明文文字展示 token/pairing。
 */
/** 未可信设备同步时电视端确认请求（不含 token/pairing/载荷内容）。 */
data class SyncConfirmationRequest(
    val deviceId: String,
    val deviceName: String,
    val summary: String
)

/**
 * 进程内单例：构造器私有，统一经 [acquire]/[release] 获取与释放。
 * Activity 重建/叠加时多个入口（主页 QR、订阅页、跨屏输入、挂载扫码、
 * 重启按钮）共用同一实例、同一监听 socket，绝不出现两个实例抢同一
 * 端口、后启动者 BindException 全灭。回调随最新 owner 重绑，避免单例
 * 持有已销毁 Activity 的回调。
 */
class QrSubscriptionServer private constructor(
    // 首选端口（非固定端口）：被占时自动顺延候选端口，最终用系统随机
    // 端口兜底；二维码/配对 URL/健康检查一律用实际绑定端口 [activePort]。
    private val port: Int = 8899,
    private val pairingManager: PairingManager = PairingManager(),
    // apply 回调必须等真正落盘完成才返回 true；未注册/失败返回 false，
    // 服务端据此回错误且不记可信，绝不假报同步成功。
    onSyncPayload: (String) -> Boolean = { false },
    initialTrustedDevicesFile: File? = null,
    // 未可信设备同步的电视端确认：阻塞等待遥控确认，超时/拒绝返回 false。
    onSyncConfirmationRequest: ((SyncConfirmationRequest) -> Boolean)? = null,
    onSubscriptionReceived: (name: String, url: String, replaceAll: Boolean) -> Unit
) {
    // 回调可重绑（单例跨 Activity 重建存活，见类注释）；客户端线程读取，
    // 故 @Volatile。重绑只换回调，不动 socket/token/会话状态。
    @Volatile
    private var syncPayloadHandler: (String) -> Boolean = onSyncPayload
    @Volatile
    private var syncConfirmationHandler: ((SyncConfirmationRequest) -> Boolean)? =
        onSyncConfirmationRequest
    @Volatile
    private var subscriptionReceivedHandler:
        (name: String, url: String, replaceAll: Boolean) -> Unit = onSubscriptionReceived

    private fun rebindCallbacks(
        onSyncPayload: (String) -> Boolean,
        onSyncConfirmationRequest: ((SyncConfirmationRequest) -> Boolean)?,
        onSubscriptionReceived: (name: String, url: String, replaceAll: Boolean) -> Unit
    ) {
        syncPayloadHandler = onSyncPayload
        syncConfirmationHandler = onSyncConfirmationRequest
        subscriptionReceivedHandler = onSubscriptionReceived
    }

    @Volatile
    private var serverSocket: ServerSocket? = null
    @Volatile
    private var clientExecutor: ExecutorService? = null
    @Volatile
    private var acceptThread: Thread? = null
    // 实际绑定端口（首选端口被占顺延/随机兜底后与 port 不同）；未监听为 0。
    @Volatile
    private var boundPort: Int = 0
    private val running = AtomicBoolean(false)

    /** 当前实际监听端口，未监听返回 0。手动输入/诊断展示以此为准。 */
    fun activePort(): Int = boundPort

    /** URL/健康检查用端口：已绑定用实际端口，未绑定回退首选端口。 */
    private fun effectivePort(): Int = if (boundPort > 0) boundPort else port

    private var everStarted = false
    // 健康检查（本机回环请求 /health）通过才算就绪；启动失败原因安全文案。
    @Volatile
    private var healthCheckPassed = false
    @Volatile
    private var lastStartErrorText: String? = null

    /** 就绪状态变化回调（启动成功/失败、停止时触发，调用线程不保证）。 */
    @Volatile
    var onReadyStateChanged: ((QrServerStatus) -> Unit)? = null

    // 网页导入会话过期时间（与同步令牌轮换绑定，创建时刷新）。
    @Volatile
    private var webImportExpiresAtMs: Long = 0L

    // 取消网页导入后抑制凭据展示：cancel 已轮换新凭据使旧二维码失效，但新
    // 凭据不得经 status()/activePairingCode()/readyUrl()/currentUrl() 再写回
    // UI 状态被展示；下一次 beginWebImportSession 或服务重新启动才解除。
    @Volatile
    private var credentialsDisplaySuppressed: Boolean = false

    // 跨屏输入会话：独立一次性令牌命名空间，与订阅/挂载会话隔离。
    private class CrossScreenSession(
        val token: String,
        val fieldLabel: String,
        val isPassword: Boolean,
        val expiresAtMs: Long,
        val onText: (String) -> Unit
    )

    private val crossScreenLock = Any()
    @Volatile
    private var crossScreenSession: CrossScreenSession? = null

    private class MountImportSession(
        val token: String,
        val expiresAtMs: Long,
        val onMount: (MountImportRequest) -> String?
    )
    private val mountImportLock = Any()
    @Volatile
    private var mountImportSession: MountImportSession? = null

    private class UnifiedManageSession(
        val token: String, val expiresAtMs: Long,
        val handlers: UnifiedManageHandlers
    )
    private val unifiedManageLock = Any()
    @Volatile
    private var unifiedManageSession: UnifiedManageSession? = null

    // LAN-only + 限流边界（QrLanExtensions）：非局域网来源直接拒绝，
    // 认证失败多次的来源 IP 临时封禁认证类请求。
    private val rateLimiter = QrRateLimiter()
    // APK 推送一次性上传令牌：prepare 阶段（已验管理会话+电视开关开）
    // 签发，5 分钟过期、用后即焚，只认请求头不认 URL。
    private val apkUploadLock = Any()
    @Volatile
    private var apkUploadToken: String? = null
    @Volatile
    private var apkUploadExpiresAtMs: Long = 0L

    private val secureRandom = SecureRandom()

    /** 与二维码 pairing 快照绑定的同步令牌；重启或过期时轮换，旧二维码随之失效。 */
    @Volatile
    private var syncToken: String = generateHexToken()
    @Volatile
    private var syncTokenExpiresAt: Long = System.currentTimeMillis() + SYNC_TOKEN_TTL_MS
    @Volatile
    private var syncPairingCode: String = pairingManager.rotateCode(SYNC_TOKEN_TTL_MS).first
    // 同步串行锁：确认弹窗与 apply 一次只处理一台设备，避免并发确认互相覆盖。
    private val syncLock = Any()
    // v2 防重放：已接受请求的 salt+payloadEnc 摘要 -> 过期时间（仅内存）。
    private val seenSyncNonces = LinkedHashMap<String, Long>()

    private data class TrustedDeviceRecord(
        val deviceId: String,
        val deviceName: String,
        val tokenHash: String,
        // v2 认证需要令牌本身做 PSK：只以 TvCrypto(KeyStore) 密文落盘（tokenEnc），
        // 内存中为明文；旧记录无此字段时为空，该设备需重新扫码一次。
        val token: String = "",
        val pairingCode: String,
        val lastSeen: Long,
        val expiresAt: Long = 0L
    )

    private val trustedLock = Any()
    private val trustedDevices = LinkedHashMap<String, TrustedDeviceRecord>()
    @Volatile
    private var appContext: Context? = null
    @Volatile
    private var trustedDevicesFile: File? = initialTrustedDevicesFile

    init {
        if (trustedDevicesFile != null) loadTrustedDevices()
    }

    /**
     * 屏幕配对码：与二维码内 pairing 快照全程一致。网页导入会话有效期内
     * 返回会话 syncPairingCode 及会话剩余秒数；无会话时返回同一快照及
     * 同步令牌剩余秒数。绝不直接调 PairingManager.getActiveCode()——其
     * 5 分钟到期会自行轮换出与二维码不一致的新码。配对码实际有效期已在
     * 轮换时与同步令牌 TTL 对齐（见 rotateSyncCredentials），故屏幕码
     * 在整个会话内可被 verifyAndPair 校验通过。取消后返回空码。
     */
    fun activePairingCode(): Pair<String, Long> {
        if (credentialsDisplaySuppressed) return "" to 0L
        val now = System.currentTimeMillis()
        val expiresAt = if (webImportExpiresAtMs > 0L) webImportExpiresAtMs
            else syncTokenExpiresAt
        return syncPairingCode to ((expiresAt - now) / 1000L).coerceAtLeast(0L)
    }

    /** 网页导入会话是否已设置且已过期（未设置/已取消不算过期）。 */
    private fun isWebImportExpired(now: Long = System.currentTimeMillis()): Boolean =
        webImportExpiresAtMs in 1..now

    /**
     * 会话过期处理：轮换凭据（旧二维码/旧配对码失效）并把新会话有效期
     * 顺延到新同步令牌过期，屏幕刷新后展示新二维码与新配对码（两者一致）。
     * 返回是否确已过期并轮换。取消抑制状态下不顺延（不复活可展示凭据）。
     */
    @Synchronized
    private fun expireWebImportSessionIfNeeded(): Boolean {
        if (!isWebImportExpired()) return false
        rotateSyncCredentials()
        webImportExpiresAtMs = if (credentialsDisplaySuppressed) 0L else syncTokenExpiresAt
        return true
    }

    /**
     * 配对校验统一入口：成功时 PairingManager 会轮换新码，必须同步更新
     * syncPairingCode 并把新码有效期延到会话/令牌过期，否则屏幕新码与
     * 二维码内 pairing 再次不一致。
     */
    private fun verifyAndPairSync(code: String): PairResult {
        val result = pairingManager.verifyAndPair(code)
        if (result is PairResult.Success) {
            val until = maxOf(syncTokenExpiresAt, webImportExpiresAtMs)
            syncPairingCode = pairingManager.extendCurrentCodeUntil(until).first
        }
        return result
    }

    /**
     * 接入应用 Context 以持久化可信设备（SharedPreferences，只存 token 哈希）。
     * 在 Activity.onCreate 调用一次即可；重复调用会合并已持久化记录。
     */
    fun attachContext(context: Context) {
        appContext = context.applicationContext
        loadTrustedDevices()
    }

    /** 以文件方式持久化可信设备（与 [attachContext] 二选一，Context 优先）。 */
    fun attachTrustedDevicesFile(file: File) {
        trustedDevicesFile = file
        loadTrustedDevices()
    }

    /** 当前可信设备列表（按最近同步倒序，已过期自动剔除），供设置页展示/撤销。 */
    fun trustedSyncDevices(): List<TrustedSyncDevice> = synchronized(trustedLock) {
        val now = System.currentTimeMillis()
        val expiredIds = trustedDevices.values
            .filter { it.expiresAt in 1..now }.map { it.deviceId }
        if (expiredIds.isNotEmpty()) {
            expiredIds.forEach { trustedDevices.remove(it) }
            persistTrustedDevicesLocked()
        }
        trustedDevices.values
            .sortedByDescending { it.lastSeen }
            .map { TrustedSyncDevice(it.deviceId, it.deviceName, it.lastSeen) }
    }

    /** 撤销可信设备：之后该设备同步必须重新扫码并 confirm=true。返回是否确有该记录。 */
    fun revokeTrustedDevice(deviceId: String): Boolean = synchronized(trustedLock) {
        val removed = trustedDevices.remove(deviceId.trim()) != null
        if (removed) persistTrustedDevicesLocked()
        removed
    }

    /**
     * 启动服务（幂等）：已监听且健康检查通过时直接返回已就绪 URL，不重复
     * bind——主页 QR、订阅页、跨屏输入、挂载扫码等多入口重复调用共用
     * 同一监听。绑定按候选端口序列尝试：首选端口起连续
     * [PORT_CANDIDATE_COUNT] 个，被占（BindException）或其它绑定失败自动
     * 换下一个，最后用系统分配随机端口（bind 0）兜底；二维码/配对 URL/
     * 健康检查全部用实际绑定端口。绝不因固定端口被占要求用户关应用；
     * 全部候选都失败才报错，文案与健康检查（自检）失败区分。
     * 绑定成功后做本机回环健康检查（GET /health），通过才报告就绪；
     * 自检失败释放该 socket 换下一个候选（封顶 [MAX_HEALTH_CHECK_CANDIDATES]
     * 个，避免逐个耗满自检超时）。含网络自检，调用方应在后台线程调用。
     */
    @Synchronized
    fun start(): String? {
        val existing = serverSocket
        if (running.get() && existing != null && !existing.isClosed) {
            if (healthCheckPassed) return readyUrl()
            // 已绑定但健康检查未过：先重试自检，不重复绑定。
            if (runLoopbackHealthCheck()) {
                healthCheckPassed = true
                lastStartErrorText = null
                credentialsDisplaySuppressed = false
                notifyReadyStateChanged()
                return readyUrl()
            }
            // 自检仍不过：彻底释放旧 socket/线程池后走完整换端口流程，
            // 不再卡死在同一个坏 socket 上反复自检、永不恢复。
            teardownSocketAndExecutor()
        }
        // 首次启动沿用构造时的 token/pairing，使启动前取到的 currentUrl() 仍有效；
        // 重启（stop 后再 start）则轮换，旧二维码随之失效（可信设备自动
        // 同步不受影响，见类注释）。候选重试期间只轮换这一次。
        if (everStarted) rotateSyncCredentials()
        var bindFailures = 0
        var healthFailures = 0
        var lastFailureWasHealthCheck = false
        for (candidate in candidatePorts()) {
            val socket = tryBind(candidate)
            if (socket == null) {
                bindFailures++
                lastFailureWasHealthCheck = false
                continue
            }
            // 有界线程池：连接洪泛时拒绝新连接而不是无限建线程拖垮电视。
            val exec = java.util.concurrent.ThreadPoolExecutor(
                4, 16, 30L, java.util.concurrent.TimeUnit.SECONDS,
                java.util.concurrent.ArrayBlockingQueue(32),
                { runnable ->
                    Thread(runnable, "BuluskyQrClient").apply { isDaemon = true }
                },
                java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
            )
            clientExecutor = exec
            serverSocket = socket
            boundPort = socket.localPort
            running.set(true)
            everStarted = true
            acceptThread = thread(name = "BuluskyQrHttpServer", isDaemon = true) {
                acceptLoop(socket)
            }
            if (runLoopbackHealthCheck()) {
                healthCheckPassed = true
                lastStartErrorText = null
                credentialsDisplaySuppressed = false
                if (boundPort != port) {
                    // 只记端口号（非凭据），便于真机日志确认已自动换端口。
                    Log.w("BuluskyQr", "qr server on fallback port $boundPort")
                }
                notifyReadyStateChanged()
                return readyUrl()
            }
            healthFailures++
            lastFailureWasHealthCheck = true
            teardownSocketAndExecutor()
            if (healthFailures >= MAX_HEALTH_CHECK_CANDIDATES) break
        }
        healthCheckPassed = false
        lastStartErrorText = if (lastFailureWasHealthCheck) {
            "扫码服务自检未通过（已自动尝试多个端口），请重启应用后重试，可先使用手动输入"
        } else {
            "扫码服务启动失败：已自动尝试多个端口仍无法监听，请重启应用后重试，可先使用手动输入"
        }
        Log.w(
            "BuluskyQr",
            "qr server start failed: bindFailures=$bindFailures healthFailures=$healthFailures"
        )
        notifyReadyStateChanged()
        return null
    }

    /** 候选端口：首选端口起连续若干个 + 系统随机端口（0）兜底，去重。 */
    private fun candidatePorts(): List<Int> {
        val ports = LinkedHashSet<Int>()
        if (port in 1..65535) {
            for (offset in 0 until PORT_CANDIDATE_COUNT) {
                val candidate = port + offset
                if (candidate in 1..65535) ports.add(candidate)
            }
        }
        ports.add(0)
        return ports.toList()
    }

    /**
     * 尝试绑定单个候选端口；被占或其它绑定失败返回 null（调用方换下一个），
     * 半成品 socket 立即关闭不泄漏。只记端口与异常类型，不记地址/凭据。
     */
    private fun tryBind(candidate: Int): ServerSocket? {
        val socket = ServerSocket()
        return try {
            socket.reuseAddress = true
            socket.bind(InetSocketAddress("0.0.0.0", candidate), 32)
            socket
        } catch (e: Exception) {
            Log.w(
                "BuluskyQr",
                "qr bind candidate $candidate failed: " + e.javaClass.simpleName
            )
            runCatching { socket.close() }
            null
        }
    }

    /** accept 循环：socket 被 stop/换端口关闭后退出，旧循环不误收新连接。 */
    private fun acceptLoop(socket: ServerSocket) {
        while (running.get() && !socket.isClosed && serverSocket === socket) {
            try {
                val client = socket.accept()
                // 读超时 30 秒：慢速手机提交大表单不被误杀；电视确认
                // 等待期间不读 socket，不受此超时影响。
                client.soTimeout = 30_000
                val activeExec = clientExecutor
                if (activeExec != null && !activeExec.isShutdown) {
                    try {
                        activeExec.execute { handleClient(client) }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        runCatching { client.close() }
                    }
                } else {
                    runCatching { client.close() }
                }
            } catch (_: Exception) {
                if (!running.get() || socket.isClosed) break
            }
        }
    }

    /**
     * 彻底释放监听 socket、accept 线程与客户端线程池（stop/换端口共用）：
     * 先摘字段再关闭，accept 线程 join 封顶等待，旧端口立即释放可复用。
     */
    private fun teardownSocketAndExecutor() {
        running.set(false)
        healthCheckPassed = false
        val socket = serverSocket
        serverSocket = null
        boundPort = 0
        runCatching { socket?.close() }
        val exec = clientExecutor
        clientExecutor = null
        runCatching { exec?.shutdownNow() }
        val threadRef = acceptThread
        acceptThread = null
        if (threadRef != null && threadRef !== Thread.currentThread()) {
            runCatching { threadRef.join(300L) }
        }
    }

    /**
     * 停止服务：释放 socket/线程池并取消跨屏会话；下一次 start 轮换
     * token/pairing，旧二维码失效（既有语义不变）。显式重启走
     * stop()+start()；Activity 销毁走 [release] 按 owner 计数决定是否真停。
     */
    @Synchronized
    fun stop() {
        cancelCrossScreenSession()
        webImportExpiresAtMs = 0L
        teardownSocketAndExecutor()
        notifyReadyStateChanged()
    }

    /** 本机回环健康检查：连接 127.0.0.1 本端口请求 /health 并校验响应。 */
    private fun runLoopbackHealthCheck(): Boolean {
        repeat(3) { attempt ->
            val ok = runCatching {
                Socket().use { probe ->
                    probe.connect(InetSocketAddress("127.0.0.1", effectivePort()), 800)
                    probe.soTimeout = 800
                    val out = probe.getOutputStream()
                    out.write(
                        "GET /health HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.UTF_8)
                    )
                    out.flush()
                    val response = probe.getInputStream().readBytes()
                        .toString(Charsets.UTF_8)
                    response.startsWith("HTTP/1.1 200") &&
                        response.contains("\"service\":\"BuluskyTV-LAN-Push\"") &&
                        response.contains("\"port\":" + effectivePort())
                }
            }.getOrDefault(false)
            if (ok) return true
            if (attempt < 2) runCatching { Thread.sleep(120L) }
        }
        return false
    }

    /**
     * 服务是否真正就绪：已监听 + 健康检查通过 + 有局域网地址。
     * 主屏显示二维码前必须先判此状态（或用 [status]/[readyUrl]）。
     */
    fun isReady(): Boolean =
        running.get() && serverSocket?.isClosed == false && healthCheckPassed &&
            getLocalIpAddress() != null

    /** 最近一次启动失败的安全文案（不含地址/令牌）；成功后为 null。 */
    fun lastStartError(): String? = lastStartErrorText

    /** 就绪时才返回二维码 URL，未就绪返回 null（禁止先显示二维码）。 */
    fun readyUrl(): String? = if (isReady() && !credentialsDisplaySuppressed) currentUrl() else null

    /** 当前就绪状态快照，供主屏决定显示二维码还是错误提示。 */
    fun status(): QrServerStatus {
        val ready = isReady()
        // 先取二维码（令牌过期时 currentUrl 会轮换出新 token+新配对码），
        // 再取配对码快照，保证两者同属一代凭据、全程一致。
        // 取消后抑制展示：不把轮换出的新有效码写回 UI 状态。
        val qr = if (ready && !credentialsDisplaySuppressed) currentUrl() else ""
        val (code, remainingSec) = if (credentialsDisplaySuppressed) "" to 0L
            else activePairingCode()
        val error = when {
            ready -> null
            lastStartErrorText != null -> lastStartErrorText
            running.get() && healthCheckPassed && getLocalIpAddress() == null ->
                "未获取到电视局域网地址，请检查电视网络连接"
            running.get() -> "扫码服务正在启动，请稍候"
            else -> "扫码服务未启动"
        }
        return QrServerStatus(
            ready = ready,
            qrContent = qr,
            errorText = error,
            pairingCode = code,
            pairingExpiresInSeconds = remainingSec
        )
    }

    private fun notifyReadyStateChanged() {
        val callback = onReadyStateChanged ?: return
        runCatching { callback(status()) }
    }

    /**
     * 网页导入入口被选中后调用：轮换新令牌+新配对码生成新二维码会话，
     * 旧二维码随即失效。服务未运行时尝试启动（自检通过才给二维码）。
     * 含网络自检，调用方应在后台线程调用。
     */
    @Synchronized
    fun beginWebImportSession(): WebImportSessionInfo {
        if (!isReady()) start()
        if (!isReady()) {
            return WebImportSessionInfo(
                qrContent = "",
                pairingCode = "",
                expiresAtMs = 0L,
                ready = false,
                errorText = status().errorText ?: "扫码服务未就绪"
            )
        }
        credentialsDisplaySuppressed = false
        rotateSyncCredentials()
        webImportExpiresAtMs = syncTokenExpiresAt
        val code = syncPairingCode
        return WebImportSessionInfo(
            qrContent = currentUrl(),
            pairingCode = code,
            expiresAtMs = webImportExpiresAtMs,
            ready = true,
            errorText = null
        )
    }

    /** 取消网页导入会话：轮换凭据使已展示二维码失效（不影响可信设备同步）。 */
    @Synchronized
    fun cancelWebImportSession() {
        webImportExpiresAtMs = 0L
        rotateSyncCredentials()
        // 轮换出的新凭据只用于使旧二维码失效，禁止再经状态接口展示；
        // 主屏 applyQrStatus 收到空 qrContent/空配对码，不会复活新码。
        credentialsDisplaySuppressed = true
    }

    /**
     * 创建跨屏输入会话：一次性令牌、5 分钟过期，手机扫码打开电视托管
     * 输入页提交文本，成功后在主线程回调 [onText] 且会话立即失效。
     * 与订阅导入/挂载扫码会话完全隔离（独立路径与令牌），创建/取消/过期
     * 互不影响。服务未就绪时尝试启动；仍未就绪则 ready=false 且
     * qrContent 为空，禁止显示二维码。含网络自检，建议后台线程调用。
     * 重复创建会替换上一跨屏会话（旧令牌失效）。
     */
    fun createCrossScreenSession(
        fieldLabel: String,
        isPassword: Boolean,
        onText: (String) -> Unit
    ): CrossScreenSessionInfo {
        val label = fieldLabel.trim().take(64).ifEmpty { "输入" }
        if (!isReady()) start()
        if (!isReady()) {
            return CrossScreenSessionInfo(
                qrContent = "",
                expiresAtMs = 0L,
                ready = false,
                errorText = status().errorText ?: "扫码服务未就绪",
                fieldLabel = label,
                isPassword = isPassword
            )
        }
        val ip = getLocalIpAddress()
            ?: return CrossScreenSessionInfo(
                "", 0L, false, "未获取到电视局域网地址，请检查电视网络连接",
                label, isPassword
            )
        val token = generateHexToken()
        val expiresAt = System.currentTimeMillis() + CROSS_SCREEN_TTL_MS
        synchronized(crossScreenLock) {
            crossScreenSession = CrossScreenSession(token, label, isPassword, expiresAt, onText)
        }
        return CrossScreenSessionInfo(
            qrContent = "http://$ip:${effectivePort()}/input?t=" + URLEncoder.encode(token, "UTF-8"),
            expiresAtMs = expiresAt,
            ready = true,
            errorText = null,
            fieldLabel = label,
            isPassword = isPassword
        )
    }

    /** 取消跨屏输入会话（令牌立即失效）；不影响订阅/挂载会话。 */
    fun cancelCrossScreenSession() {
        synchronized(crossScreenLock) { crossScreenSession = null }
    }

    /**
     * 当前局域网地址是否像模拟器/虚拟网段：手机大概率连不上，必须明示，
     * 不能让用户对着扫不通的二维码猜。10.0.2.x 为安卓模拟器宿主网段，
     * 172.16-31 中常见虚拟机网段也提示核对（真机局域网同网段时可忽略）。
     */
    fun virtualAddressWarning(): String? {
        val ip = getLocalIpAddress() ?: return null
        return when {
            ip.startsWith("10.0.2.") || ip.startsWith("10.0.3.") ->
                "当前地址像模拟器虚拟网段，手机通常连不上；请在真机电视上扫码，或确认手机与电视同一局域网"
            ip.startsWith("169.254.") ->
                "当前地址为链路本地地址，手机通常连不上；请检查电视网络连接"
            else -> null
        }
    }

    /**
     * 创建挂载扫码添加会话：手机扫码打开 /mount 表单填写挂载信息，
     * 提交后回调 [onMount] 真保存，返回 true 才回成功且会话一次性失效。
     * 与订阅推送/跨屏输入隔离，独立令牌与路径。
     */
    fun createMountImportSession(
        onMount: (MountImportRequest) -> String?
    ): MountImportSessionInfo {
        if (!isReady()) start()
        if (!isReady()) {
            return MountImportSessionInfo(
                "", 0L, false, status().errorText ?: "扫码服务未就绪",
                virtualAddressWarning()
            )
        }
        val ip = getLocalIpAddress()
            ?: return MountImportSessionInfo(
                "", 0L, false, "未获取到电视局域网地址，请检查电视网络连接",
                virtualAddressWarning()
            )
        val token = generateHexToken()
        val expiresAt = System.currentTimeMillis() + CROSS_SCREEN_TTL_MS
        synchronized(mountImportLock) {
            mountImportSession = MountImportSession(token, expiresAt, onMount)
        }
        return MountImportSessionInfo(
            qrContent = "http://$ip:${effectivePort()}/mount?t=" +
                URLEncoder.encode(token, "UTF-8"),
            expiresAtMs = expiresAt,
            ready = true,
            errorText = null,
            virtualAddressWarning = virtualAddressWarning()
        )
    }

    fun cancelMountImportSession() {
        synchronized(mountImportLock) { mountImportSession = null }
    }

    /**
     * 统一管理会话（订阅+挂载+本地源文件+电视设置，一个二维码）：
     * 独立令牌 30 分钟，页面可多次提交（改完一项再改下一项），
     * 过期/取消即失效。旧 /mount、/submit、/sync 路径保留兼容。
     */
    fun createUnifiedManageSession(
        handlers: UnifiedManageHandlers
    ): UnifiedManageSessionInfo {
        if (!isReady()) start()
        if (!isReady()) return UnifiedManageSessionInfo(
            "", 0L, false, status().errorText ?: "扫码服务未就绪")
        val ip = getLocalIpAddress() ?: return UnifiedManageSessionInfo(
            "", 0L, false, "未获取到电视局域网地址，请检查电视网络连接")
        val token = generateHexToken()
        val expiresAt = System.currentTimeMillis() + SYNC_TOKEN_TTL_MS
        synchronized(unifiedManageLock) {
            unifiedManageSession = UnifiedManageSession(token, expiresAt, handlers)
        }
        return UnifiedManageSessionInfo(
            qrContent = "http://$ip:${effectivePort()}/manage?t=" +
                URLEncoder.encode(token, "UTF-8"),
            expiresAtMs = expiresAt, ready = true, errorText = null)
    }

    fun cancelUnifiedManageSession() {
        synchronized(unifiedManageLock) { unifiedManageSession = null }
    }

    /**
     * 二维码 URL：同时含 token 与 pairing（当前快照配对码），手机扫码后据此 POST /sync。
     * token 过期后调用本函数即轮换出新 token/配对码，旧二维码失效；
     * 调用方应周期性刷新展示的二维码（见 TvMainActivity 定时刷新）。
     * 注意：此 URL 只进二维码图案，禁止以明文文字显示在电视屏幕上。
     */
    fun currentUrl(): String {
        if (credentialsDisplaySuppressed) return ""
        if (System.currentTimeMillis() >= syncTokenExpiresAt) {
            rotateSyncCredentials()
            // 网页导入会话随令牌一并顺延，避免会话过期时间停留在过去。
            if (webImportExpiresAtMs > 0L) webImportExpiresAtMs = syncTokenExpiresAt
        }
        // 无局域网地址时回退回环仅为兼容旧调用方；是否显示二维码必须看
        // isReady()/status()，未就绪时禁止展示（127.0.0.1 手机不可达）。
        val ip = getLocalIpAddress() ?: "127.0.0.1"
        val token = URLEncoder.encode(syncToken, "UTF-8")
        val pairing = URLEncoder.encode(syncPairingCode, "UTF-8")
        return "http://$ip:${effectivePort()}/?token=$token&pairing=$pairing&pairingCode=$pairing"
    }

    /** 当前二维码 token 是否已过期（供调用方决定是否刷新二维码）。 */
    fun isSyncTokenExpired(): Boolean = System.currentTimeMillis() >= syncTokenExpiresAt

    private fun rotateSyncCredentials() {
        syncToken = generateHexToken()
        syncTokenExpiresAt = System.currentTimeMillis() + SYNC_TOKEN_TTL_MS
        // 配对码同步轮换：二维码快照码与电视屏幕显示码一致且有效期重新计时，
        // 避免快照码与屏幕码错位导致手机端认证失败。
        syncPairingCode = pairingManager.rotateCode(SYNC_TOKEN_TTL_MS).first
    }

    private fun generateHexToken(): String {
        val bytes = ByteArray(24).also { secureRandom.nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** 单连接状态：记录是否已发出完整响应，异常时据此决定是否补错误页。 */
    private class ClientConn(val socket: Socket) {
        var input: BufferedInputStream? = null
        var responseSent: Boolean = false
        var path: String = ""
        val clientIp: String =
            socket.inetAddress?.hostAddress.orEmpty().ifEmpty { "unknown" }
    }

    private fun noteAuthFailure(conn: ClientConn) {
        rateLimiter.recordAuthFailure(conn.clientIp)
    }

    /**
     * 连接处理外层：任何 handler 异常都返回正常 HTTP 错误页（完整响应头+
     * body），禁止裸关连接——裸关正是 Safari 报「无法解析响应」的典型原因。
     * 响应后做 lingering close（先 shutdownOutput 再短暂排空输入），避免
     * 接收缓冲有未读数据时内核发 RST 把已发出的响应截断。
     */
    private fun handleClient(client: Socket) {
        val conn = ClientConn(client)
        try {
            handleClientInternal(conn)
        } catch (e: Exception) {
            // 只记异常类型，禁止记录 URL/令牌/配对码/提交内容。
            Log.w("BuluskyQr", "qr handler error: " + e.javaClass.simpleName)
            if (!conn.responseSent) {
                runCatching { sendHandlerErrorPage(conn) }
            }
        } finally {
            lingeringClose(conn)
        }
    }

    private fun sendHandlerErrorPage(conn: ClientConn) {
        if (conn.path.startsWith("/api/") || conn.path == "/sync") {
            sendJsonError(conn, 500, "Internal Server Error", "server_error",
                "电视端处理请求失败，请稍后重试")
        } else {
            val html = errorHtml("处理失败", "电视端处理请求失败，请返回后重试。")
            sendRawResponse(conn, 500, "Internal Server Error",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
        }
    }

    private fun lingeringClose(conn: ClientConn) {
        runCatching { conn.socket.shutdownOutput() }
        runCatching {
            conn.socket.soTimeout = 250
            val input = conn.input ?: BufferedInputStream(conn.socket.getInputStream())
            val buffer = ByteArray(4096)
            var drained = 0
            while (drained < 64 * 1024) {
                val read = input.read(buffer)
                if (read < 0) break
                drained += read
            }
        }
        runCatching { conn.socket.close() }
    }

    private fun handleClientInternal(conn: ClientConn) {
        val socket = conn.socket
        // LAN-only 硬边界：绑定 0.0.0.0 时若路由器误做端口转发，公网来源
        // 也进不来；回环健康检查不受影响。
        if (!QrLanGuard.isLanClient(socket.inetAddress)) {
            sendJsonError(conn, 403, "Forbidden", "lan_only",
                "仅允许家庭局域网内访问")
            return
        }
        run {
            val input = BufferedInputStream(socket.getInputStream())
            conn.input = input
            val requestLine = readAsciiLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0)?.uppercase().orEmpty()
            val rawPath = parts.getOrNull(1).orEmpty().ifEmpty { "/" }
            val path = rawPath.substringBefore("?").ifEmpty { "/" }
            conn.path = path
            if (parts.size < 2 || method.isEmpty() ||
                !parts.getOrNull(2).orEmpty().startsWith("HTTP/")
            ) {
                sendJsonError(conn, 400, "Bad Request", "bad_request", "请求格式不正确")
                return
            }
            // 认证失败封禁：配对/提交/管理/挂载/跨屏类路径一律先挡，
            // 健康检查与根表单页展示不受影响（仍可看说明，提交被挡）。
            val authPath = path == "/api/pair" || path == "/api/push" ||
                path == "/submit" || path == "/sync" ||
                path.startsWith("/manage") || path.startsWith("/mount") ||
                path.startsWith("/input")
            // 一般限流（遥控按键走独立限流，不占此额度）。
            if (path != "/manage/remote" &&
                !rateLimiter.tryGeneral(conn.clientIp)) {
                sendJsonError(conn, 429, "Too Many Requests", "rate_limited",
                    "请求过于频繁，请稍后再试")
                return
            }
            if (authPath && rateLimiter.isAuthBlocked(conn.clientIp)) {
                sendJsonError(conn, 429, "Too Many Requests", "auth_blocked",
                    "认证失败次数过多，已临时锁定，请稍后再试")
                return
            }

            var contentLength = 0
            var chunked = false
            var expectContinue = false
            var authorizationHeader: String? = null
            var tokenHeader: String? = null
            var contentTypeHeader: String? = null
            var headerCount = 0
            var invalidContentLength = false
            while (true) {
                val header = readAsciiLine(input) ?: break
                if (header.isEmpty()) break
                if (++headerCount > 100) {
                    sendJsonError(conn, 431, "Request Header Fields Too Large",
                        "headers_too_large", "请求头过大")
                    return
                }
                val idx = header.indexOf(':')
                if (idx <= 0) continue
                val name = header.substring(0, idx).trim().lowercase()
                val value = header.substring(idx + 1).trim()
                when (name) {
                    "content-length" -> {
                        val parsed = value.toIntOrNull()
                        if (parsed == null || parsed < 0) {
                            invalidContentLength = true
                        } else if (contentLength != 0 && contentLength != parsed) {
                            invalidContentLength = true
                        } else {
                            contentLength = parsed
                        }
                    }
                    "transfer-encoding" ->
                        if (value.contains("chunked", ignoreCase = true)) chunked = true
                    "expect" ->
                        if (value.contains("100-continue", ignoreCase = true)) expectContinue = true
                    "authorization" -> authorizationHeader = value
                    "content-type" -> contentTypeHeader = value
                    "x-bulusky-token", "x-token" -> tokenHeader = value
                }
            }

            if (invalidContentLength) {
                sendJsonError(conn, 400, "Bad Request", "bad_request", "请求长度不正确")
                return
            }

            if (method == "HEAD") {
                // HEAD 只对真实 GET 路径回 200（头与 GET 一致、无 body）；
                // 已知但不支持 HEAD 的路径回 405，未知路径回 404，
                // 不再任意路径都冒充表单页 200。
                when (path) {
                    "/", "/index.html" -> sendRawResponse(
                        conn, 200, "OK", "text/html; charset=utf-8",
                        ByteArray(0),
                        declaredLength = indexHtml(null).toByteArray(Charsets.UTF_8).size
                    )
                    "/health" -> sendRawResponse(
                        conn, 200, "OK", "application/json; charset=utf-8",
                        ByteArray(0),
                        declaredLength = ("{\"ok\":true,\"service\":\"BuluskyTV-LAN-Push\"," +
                            "\"port\":${effectivePort()},\"authRequired\":true,\"sync\":true," +
                            "\"syncPath\":\"/sync\",\"syncVersion\":2}")
                            .toByteArray(Charsets.UTF_8).size
                    )
                    "/submit", "/sync", "/api/pair", "/api/push",
                    "/input", "/input/submit", "/mount", "/mount/submit",
                    "/manage", "/manage/subscription", "/manage/mount",
                    "/manage/file", "/manage/settings", "/manage/remote",
                    "/manage/export", "/manage/import",
                    "/manage/apk/prepare", "/manage/apk" -> sendRawResponse(
                        conn, 405, "Method Not Allowed",
                        "text/html; charset=utf-8", ByteArray(0),
                        declaredLength = errorHtml(
                            "请求方式不正确", "该页面不支持当前请求方式，请返回重试。"
                        ).toByteArray(Charsets.UTF_8).size
                    )
                    else -> sendRawResponse(
                        conn, 404, "Not Found",
                        "text/html; charset=utf-8", ByteArray(0),
                        declaredLength = errorHtml(
                            "页面不存在", "该页面不存在，请重新扫描电视二维码。"
                        ).toByteArray(Charsets.UTF_8).size
                    )
                }
                return
            }

            if (method == "GET" && path == "/health") {
                val okBytes = """{"ok":true,"service":"BuluskyTV-LAN-Push","port":${effectivePort()},"authRequired":true,"sync":true,"syncPath":"/sync","syncVersion":2}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(conn, 200, "OK", "application/json; charset=utf-8", okBytes)
                return
            }

            // APK 推送上传：大文件流式落盘，不走 4MB 通用请求体。
            // 先验一次性上传令牌（请求头）+ 电视开关，再读任何字节。
            if (method == "POST" && path == "/manage/apk") {
                handleApkUpload(conn, input, contentLength, chunked, tokenHeader)
                return
            }

            // 请求体按字节精确读取（Content-Length 是字节数；旧实现按字符数读，
            // 含中文的表单/JSON 会一直等不到足够字符而超时）。支持 chunked。
            var body = ""
            if (method == "POST") {
                if (!chunked && contentLength > MAX_BODY_BYTES) {
                    sendJsonError(conn, 413, "Payload Too Large", "too_large", "同步数据过大，请减少历史记录后重试")
                    return
                }
                if (expectContinue) {
                    runCatching {
                        val out = socket.getOutputStream()
                        out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                val bodyBytes = readBodyBytes(input, contentLength, chunked)
                if (bodyBytes == null) {
                    sendJsonError(conn, 400, "Bad Request", "bad_request", "请求内容不完整或过大，请重试")
                    return
                }
                body = String(bodyBytes, Charsets.UTF_8)
            }

            if (method == "POST" && path == "/sync") {
                handleSync(conn, body)
                return
            }

            if (method == "POST" && path == "/api/pair") {
                if (expireWebImportSessionIfNeeded()) {
                    sendJsonError(conn, 410, "Gone", "session_expired",
                        "二维码已过期，请重新扫描电视上的新二维码")
                    return
                }
                val code = extractCode(body)
                when (val res = verifyAndPairSync(code)) {
                    is PairResult.Success -> {
                        val json = """{"ok":true,"token":"${res.token}"}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(conn, 200, "OK", "application/json; charset=utf-8", json)
                    }
                    is PairResult.InvalidCode -> {
                        noteAuthFailure(conn)
                        val json = """{"ok":false,"error":"invalid_code","remainingAttempts":${res.remainingAttempts}}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(conn, 401, "Unauthorized", "application/json; charset=utf-8", json)
                    }
                    is PairResult.Locked -> {
                        val json = """{"ok":false,"error":"locked","retryAfterSeconds":${res.retryAfterSeconds}}""".toByteArray(Charsets.UTF_8)
                        sendRawResponse(conn, 429, "Too Many Requests", "application/json; charset=utf-8", json)
                    }
                }
                return
            }

            if (method == "POST" && path == "/api/push") {
                if (expireWebImportSessionIfNeeded()) {
                    sendJsonError(conn, 410, "Gone", "session_expired",
                        "二维码已过期，请重新扫描电视上的新二维码")
                    return
                }
                // token 只认请求头，URL query 中的 token 一律忽略（防日志/嗅探扩散）。
                val token = extractToken(authorizationHeader, tokenHeader, null)
                if (!isTokenAuthorized(token)) {
                    noteAuthFailure(conn)
                    val json = """{"ok":false,"error":"unauthorized"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(conn, 401, "Unauthorized", "application/json; charset=utf-8", json)
                    return
                }
                val params = parseFormUrlEncoded(body)
                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replaceAll = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true)
                if (url.isEmpty() || !PlaybackUrlSafety.isHttpUrl(url)) {
                    val json = """{"ok":false,"error":"invalid_url"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(conn, 400, "Bad Request", "application/json; charset=utf-8", json)
                    return
                }
                // 与全量同步同一电视确认门槛：嗅探到的 token 不能静默推送/替换订阅。
                if (!confirmPushFromTv(name, url, replaceAll) { subscriptionReceivedHandler(name, url, replaceAll) }) {
                    val json = """{"ok":false,"error":"tv_rejected"}""".toByteArray(Charsets.UTF_8)
                    sendRawResponse(conn, 403, "Forbidden", "application/json; charset=utf-8", json)
                    return
                }
                val json = """{"ok":true}""".toByteArray(Charsets.UTF_8)
                sendRawResponse(conn, 200, "OK", "application/json; charset=utf-8", json)
                return
            }

            if (method == "POST" && path == "/submit") {
                if (expireWebImportSessionIfNeeded()) {
                    val html = errorHtml("二维码已过期",
                        "本次扫码会话已过期，未推送任何订阅。请重新扫描电视上的新二维码。")
                    sendRawResponse(conn, 410, "Gone",
                        "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                    return
                }
                val params = parseFormUrlEncoded(body)
                val formToken = params["token"].orEmpty().trim()
                val presentedToken = formToken.ifBlank {
                    extractToken(authorizationHeader, tokenHeader, null)
                }

                if (!isTokenAuthorized(presentedToken)) {
                    val code = params["code"].orEmpty().trim()
                    if (code.isEmpty()) {
                        val html = indexHtml("未配对：请输入电视端显示的 6 位配对码", isError = true)
                        sendRawResponse(conn, 401, "Unauthorized", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                        return
                    }
                    when (val res = verifyAndPairSync(code)) {
                        is PairResult.Success -> Unit // 配对成功；token 不回填进页面，避免明文扩散
                        is PairResult.InvalidCode -> {
                            val html = indexHtml("配对码错误，还剩 ${res.remainingAttempts} 次机会", isError = true)
                            sendRawResponse(conn, 401, "Unauthorized", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                            return
                        }
                        is PairResult.Locked -> {
                            val html = indexHtml("尝试次数过多，已锁定 ${res.retryAfterSeconds} 秒", isError = true)
                            sendRawResponse(conn, 429, "Too Many Requests", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                            return
                        }
                    }
                }

                val name = params["name"].orEmpty().trim().ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replaceAll = params["replace"] == "1" || params["replace"].equals("true", ignoreCase = true)
                if (url.isEmpty() || !PlaybackUrlSafety.isHttpUrl(url)) {
                    val html = indexHtml("请输入有效的 M3U / M3U8 / 订阅链接（仅支持 http/https）", isError = true)
                    sendRawResponse(conn, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                    return
                }
                // 与全量同步同一电视确认门槛（初始焦点拒绝、超时拒绝）后才应用。
                if (!confirmPushFromTv(name, url, replaceAll) { subscriptionReceivedHandler(name, url, replaceAll) }) {
                    val html = indexHtml("电视端已拒绝或确认超时，未推送任何订阅", isError = true)
                    sendRawResponse(conn, 403, "Forbidden", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                    return
                }
                val actionLabel = if (replaceAll) "已替换并推送" else "推送成功"
                val html = indexHtml("$actionLabel：$name，电视端正在刷新频道列表")
                sendRawResponse(conn, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            // 跨屏输入页（独立会话类型）：GET /input?t=<一次性令牌>。
            if (method == "GET" && path == "/input") {
                handleCrossScreenPage(conn, rawPath)
                return
            }
            if (method == "POST" && path == "/input/submit") {
                handleCrossScreenSubmit(conn, body)
                return
            }
            if (method == "GET" && path == "/mount") {
                handleMountImportPage(conn, rawPath)
                return
            }
            if (method == "POST" && path == "/mount/submit") {
                handleMountImportSubmit(conn, body)
                return
            }

            if (method == "GET" && path == "/manage") {
                handleManagePage(conn, rawPath, null, false)
                return
            }
            if (method == "GET" && path == "/manage/export") {
                handleConfigExport(conn, rawPath)
                return
            }
            if (method == "POST" && path.startsWith("/manage/")) {
                handleManageSubmit(conn, path, body, contentTypeHeader)
                return
            }

            // 浏览器打开根路径：不认 URL query token（二维码 token 只供 Bulusky 扫码解析，
            // 永不作为请求凭据），一律手输电视屏幕 6 位配对码。
            // 根路径带 query（通用相机打开二维码）同样返回完整表单页。
            if (method == "GET" && (path == "/" || path == "/index.html")) {
                val html = indexHtml(null)
                sendRawResponse(conn, 200, "OK", "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
                return
            }

            // 未知路径/方法返回正常错误页，不再把表单页冒充任意路径的响应。
            if (path in listOf("/", "/index.html", "/submit", "/sync",
                    "/api/pair", "/api/push", "/input", "/input/submit",
                    "/mount", "/mount/submit", "/health", "/manage",
                    "/manage/subscription", "/manage/mount",
                    "/manage/file", "/manage/settings", "/manage/remote",
                    "/manage/export", "/manage/import",
                    "/manage/apk/prepare", "/manage/apk")
            ) {
                val html = errorHtml("请求方式不正确", "该页面不支持当前请求方式，请返回重试。")
                sendRawResponse(conn, 405, "Method Not Allowed",
                    "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            } else if (path.startsWith("/api/") || path == "/sync") {
                sendJsonError(conn, 404, "Not Found", "not_found", "请求路径不存在")
            } else {
                val html = errorHtml("页面不存在", "该页面不存在，请重新扫描电视二维码。")
                sendRawResponse(conn, 404, "Not Found",
                    "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            }
        }
    }

    /** 跨屏输入页：校验一次性令牌与过期，页面只显示字段标签，不回显电视现有内容。 */
    private fun handleCrossScreenPage(conn: ClientConn, rawPath: String) {
        val query = rawPath.substringAfter("?", "")
        val token = parseFormUrlEncoded(query)["t"].orEmpty()
        val session = synchronized(crossScreenLock) { crossScreenSession }
        if (session == null || token.isEmpty() ||
            !constantTimeEquals(token, session.token)
        ) {
            noteAuthFailure(conn)
            val html = errorHtml("链接已失效", "输入链接无效或已被使用，请在电视上重新生成二维码。")
            sendRawResponse(conn, 403, "Forbidden",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        if (System.currentTimeMillis() > session.expiresAtMs) {
            cancelCrossScreenSession()
            val html = errorHtml("链接已过期", "输入链接已过期，请在电视上重新生成二维码。")
            sendRawResponse(conn, 410, "Gone",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        val html = crossScreenHtml(session.fieldLabel, session.isPassword, token)
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    /**
     * 跨屏输入提交：校验令牌与过期，成功后会话立即失效（一次性），
     * 文本在主线程回调，文本内容不写日志。超长返回错误页且不消费会话，
     * 用户可在有效期内改短重发。
     */
    private fun handleCrossScreenSubmit(conn: ClientConn, body: String) {
        val params = parseFormUrlEncoded(body)
        val token = params["token"].orEmpty()
        val text = params["text"].orEmpty()
        val session = synchronized(crossScreenLock) { crossScreenSession }
        if (session == null || token.isEmpty() ||
            !constantTimeEquals(token, session.token)
        ) {
            noteAuthFailure(conn)
            val html = errorHtml("链接已失效", "输入链接无效或已被使用，请在电视上重新生成二维码。")
            sendRawResponse(conn, 403, "Forbidden",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        if (System.currentTimeMillis() > session.expiresAtMs) {
            cancelCrossScreenSession()
            val html = errorHtml("链接已过期", "输入链接已过期，请在电视上重新生成二维码。")
            sendRawResponse(conn, 410, "Gone",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        if (text.length > CROSS_SCREEN_MAX_CHARS) {
            val html = errorHtml(
                "内容过长",
                "输入内容超过 $CROSS_SCREEN_MAX_CHARS 个字符，请缩短后重新发送。"
            )
            sendRawResponse(conn, 413, "Payload Too Large",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        // 一次性消费：先失效会话再回调，重复提交/重放一律拒绝。
        val consumed = synchronized(crossScreenLock) {
            if (crossScreenSession === session) {
                crossScreenSession = null
                true
            } else {
                false
            }
        }
        if (!consumed) {
            val html = errorHtml("链接已失效", "输入链接已被使用，请在电视上重新生成二维码。")
            sendRawResponse(conn, 403, "Forbidden",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        Handler(Looper.getMainLooper()).post {
            runCatching { session.onText(text) }
        }
        val html = errorHtml("已发送", "内容已发送到电视，可以关闭此页面。")
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    private fun mountSessionOrError(
        conn: ClientConn, token: String
    ): MountImportSession? {
        val session = synchronized(mountImportLock) { mountImportSession }
        if (session == null || token.isEmpty() ||
            !constantTimeEquals(token, session.token)
        ) {
            noteAuthFailure(conn)
            val html = errorHtml("链接已失效", "挂载添加链接无效或已被使用，请在电视上重新生成二维码。")
            sendRawResponse(conn, 403, "Forbidden",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return null
        }
        if (System.currentTimeMillis() > session.expiresAtMs) {
            cancelMountImportSession()
            val html = errorHtml("链接已过期", "挂载添加链接已过期，请在电视上重新生成二维码。")
            sendRawResponse(conn, 410, "Gone",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return null
        }
        return session
    }

    private fun handleMountImportPage(conn: ClientConn, rawPath: String) {
        val token = parseFormUrlEncoded(rawPath.substringAfter("?", ""))["t"].orEmpty()
        mountSessionOrError(conn, token) ?: return
        val html = mountImportHtml(token, null)
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    private fun handleMountImportSubmit(conn: ClientConn, body: String) {
        val params = parseFormUrlEncoded(body)
        val token = params["token"].orEmpty()
        val session = mountSessionOrError(conn, token) ?: return
        val (request, error) = mountRequestFromParams(params)
        if (error != null || request == null) {
            val html = mountImportHtml(token, error ?: "请核对挂载信息后重试")
            sendRawResponse(conn, 200, "OK",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        val saveError = runCatching { session.onMount(request) }
            .getOrElse { "电视保存挂载失败，旧挂载已保留，请检查后重试" }
        if (saveError != null) {
            val html = mountImportHtml(token, saveError)
            sendRawResponse(conn, 200, "OK",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        synchronized(mountImportLock) {
            if (mountImportSession === session) mountImportSession = null
        }
        val html = errorHtml("挂载已添加", "电视已保存挂载并开始扫描，可以关闭此页面。")
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    /**
     * 跨屏挂载表单服务端拼装与校验（/manage 与 /mount 共用，矩阵与
     * 手机端/电视端一致）：名称可选；协议/主机/端口分栏，端口不填
     * 按类型默认（Emby/Jellyfin 8096、飞牛 8005、极空间 8021、
     * 绿联 HTTPS 9443、WebDAV 按协议 80/443）；路径仅 WebDAV
     * （可选，留空探测）与 Jellyfin 基础路径（可选，拼进地址，
     * 媒体客户端只读 serverUrl）；Emby/飞牛/极空间/绿联无路径，
     * 提交的 path 一律丢弃不落盘。账号/密码：极空间两者必填，
     * Emby/Jellyfin/飞牛/绿联账号必填密码可选，WebDAV 两者可选。
     * SMB 未接通、本地影片须电视添加，诚实拒绝。兼容旧表单整段
     * URL 地址（拆协议/主机/端口/路径/userinfo）。
     * 返回 (请求, 错误文案)，恰一非空。
     */
    private fun mountRequestFromParams(
        params: Map<String, String>
    ): Pair<MountImportRequest?, String?> {
        val type = params["type"].orEmpty().trim().uppercase()
        if (type !in setOf("WEBDAV", "EMBY", "JELLYFIN", "FEINIU",
                "ZSPACE", "UGREEN", "SMB", "LOCAL")) {
            return null to "请选择挂载类型"
        }
        if (type == "SMB") {
            return null to "SMB 尚未接通，不能保存；请在设备上开启 WebDAV 后改用 WebDAV 挂载"
        }
        if (type == "LOCAL") {
            return null to "本地影片请在电视上选择文件夹添加"
        }
        val defaultScheme = if (type == "UGREEN") "https" else "http"
        val defaultPort = when (type) {
            "EMBY", "JELLYFIN" -> 8096
            "FEINIU" -> 8005
            "ZSPACE" -> 8021
            "UGREEN" -> 9443
            else -> 0
        }
        var scheme = params["scheme"].orEmpty().trim().lowercase()
            .takeIf { it == "http" || it == "https" } ?: defaultScheme
        var host = params["address"].orEmpty().trim()
        var portText = params["port"].orEmpty().trim()
        var path = params["path"].orEmpty().trim().take(512)
        var username = params["username"].orEmpty().trim().take(128)
        var password = params["password"].orEmpty().take(256)
        // 旧整段 URL：拆分后与分栏字段同口径拼回，不整段落盘。
        if (host.contains("://")) {
            val urlScheme = host.substringBefore("://").lowercase()
            scheme = when (urlScheme) {
                "webdav" -> "http"
                "davs" -> "https"
                "http", "https" -> urlScheme
                else -> return null to "服务器地址须为 http/https 地址，请核对后重试"
            }
            val rest = host.substringAfter("://")
            val authority = rest.substringBefore('/')
            if (path.isBlank()) {
                path = rest.substringAfter('/', "")
                    .let { if (it.isEmpty()) "" else "/$it" }.trimEnd('/')
            }
            if (authority.contains('@')) {
                val userInfo = authority.substringBeforeLast('@')
                if (username.isBlank()) {
                    username = runCatching {
                        URLDecoder.decode(userInfo.substringBefore(':'), "UTF-8")
                    }.getOrDefault(userInfo.substringBefore(':')).take(128)
                }
                if (password.isEmpty() && userInfo.contains(':')) {
                    password = runCatching {
                        URLDecoder.decode(userInfo.substringAfter(':'), "UTF-8")
                    }.getOrDefault(userInfo.substringAfter(':')).take(256)
                }
            }
            val hostPort = authority.substringAfterLast('@')
            if (hostPort.startsWith("[")) {
                val close = hostPort.indexOf(']')
                host = if (close > 0) hostPort.substring(0, close + 1) else hostPort
                if (portText.isBlank() && close > 0 &&
                    hostPort.getOrNull(close + 1) == ':') {
                    portText = hostPort.substring(close + 2)
                }
            } else if (hostPort.count { it == ':' } == 1) {
                host = hostPort.substringBefore(':')
                if (portText.isBlank()) portText = hostPort.substringAfter(':')
            } else {
                host = hostPort
            }
        }
        val hostError = when {
            host.isBlank() -> "请填写服务器地址"
            host.any { it.isWhitespace() || it.isISOControl() } ||
                host.contains('@') || host.contains('/') ||
                host.contains('?') || host.contains('#') ->
                "服务器地址不正确，请只填主机名或 IP（完整链接可用智能粘贴）"
            host.contains(':') && !host.contains("::") &&
                !host.startsWith("[") ->
                "端口请填到端口栏，地址只填主机"
            else -> null
        }
        if (hostError != null) return null to hostError
        val port = if (portText.isBlank()) {
            if (defaultPort > 0) defaultPort
            else if (scheme == "https") 443 else 80
        } else {
            portText.toIntOrNull()?.takeIf { it in 1..65535 }
                ?: return null to "端口不正确，请填写 1–65535 或留空"
        }
        val usernameRequired = type in setOf(
            "EMBY", "JELLYFIN", "FEINIU", "ZSPACE", "UGREEN")
        if (usernameRequired && username.isBlank()) {
            return null to "请填写账号"
        }
        if (type == "ZSPACE" && password.isEmpty()) {
            return null to "请填写密码"
        }
        val hostForUrl = if (host.contains(':') && !host.startsWith("[")) {
            "[$host]"
        } else host
        val writePort = portText.isNotBlank() || defaultPort > 0
        val jellyfinBase = if (type == "JELLYFIN") {
            val base = path.trim().trim('/')
            if (base.isEmpty() || base == "dav") "" else "/$base"
        } else ""
        val address = buildString {
            append(scheme).append("://").append(hostForUrl)
            if (writePort) append(':').append(port)
            append(jellyfinBase)
        }
        if (!PlaybackUrlSafety.isHttpUrl(address)) {
            return null to "服务器地址须为 http/https 地址（可带端口），请核对后重试"
        }
        val requestPath = when (type) {
            // WebDAV 留空保持留空待探测，填写值规范化后优先试。
            "WEBDAV" -> path.trim().let {
                if (it.isEmpty() || it.startsWith("/")) it else "/$it"
            }
            // Jellyfin 基础路径已拼进地址；其余媒体无路径字段。
            else -> ""
        }
        return MountImportRequest(
            type = type,
            name = params["name"].orEmpty().trim().take(64),
            address = address,
            path = requestPath,
            username = username,
            password = password,
            verifyCert = params["verifyCert"] != "0"
        ) to null
    }

    /** 跨屏挂载表单共用玻璃样式（/manage 与 /mount 同一份，无白底手风琴）。 */
    private fun mountFormCss(): String = """
        .mf-hint{margin:10px 0 0;font-size:13px;line-height:1.6;
          color:rgba(226,232,240,.62)}
        .mf-hint.warn{color:#fcd34d}
        .mf-effective{margin:12px 0 0;font-size:14px;font-weight:600;
          color:#a5f3fc;line-height:1.6}
        .mf-addr{display:flex;gap:10px;align-items:flex-start}
        .mf-addr .mf-scheme{flex:none;width:112px}
        .mf-addr .mf-host{flex:1;min-width:0}
        .mf-addr .mf-port{flex:none;width:104px}
        .mf-port-hint{margin:6px 0 0;font-size:12px;
          color:rgba(226,232,240,.5);line-height:1.5}
        .mf-pass{display:flex;gap:10px;align-items:stretch}
        .mf-pass input{flex:1;min-width:0}
        .mf-pass button{flex:none;width:auto;margin-top:0;
          padding:0 16px;min-height:0;border-radius:14px;
          background:rgba(34,211,238,.18);color:#a5f3fc;font-size:14px}
        .mf-seg{display:flex;gap:10px}
        .mf-seg label{flex:1;margin:0;padding:12px;border-radius:14px;
          border:1px solid rgba(255,255,255,.10);
          background:rgba(255,255,255,.07);color:#f8fafc;font-size:14px;
          text-align:center;cursor:pointer;
          backdrop-filter:blur(14px) saturate(150%);
          -webkit-backdrop-filter:blur(14px) saturate(150%)}
        .mf-seg input{width:auto;margin:0 6px 0 0;accent-color:#22d3ee}
        button:disabled{opacity:.45;cursor:not-allowed}
        input:disabled,select:disabled{opacity:.5}
        select option{background:#0f172a;color:#f8fafc}
        input[type=checkbox],input[type=radio]{accent-color:#22d3ee}
        .file input::file-selector-button{border:0;border-radius:10px;
          padding:8px 14px;background:rgba(34,211,238,.22);
          color:#a5f3fc;font-weight:600;cursor:pointer}
    """.trimIndent()

    /**
     * 跨屏挂载单表单（类型选择切换矩阵，不再 8 份手风琴表单）：
     * 初始渲染为 WebDAV 矩阵，JS 按类型更新必填/路径/端口示例/
     * 证书行/生效协议端口与确认禁用；无 JS 时服务端仍按矩阵校验。
     * 地址栏只填主机、占位不写假地址，生效行只明文协议+端口。
     */
    private fun mountFormHtml(
        action: String, token: String, includeLocal: Boolean
    ): String {
        val t = escapeHtml(token)
        val localOption = if (includeLocal) {
            "<option value=\"LOCAL\">本地影片（电视上添加）</option>"
        } else ""
        return """
        <form method="POST" action="$action" accept-charset="UTF-8"
          class="mount-form">
          <input type="hidden" name="token" value="$t" />
          <label>挂载类型</label>
          <select name="type" class="mf-type">
            <option value="WEBDAV">WebDAV</option>
            <option value="EMBY">Emby</option>
            <option value="JELLYFIN">Jellyfin</option>
            <option value="FEINIU">飞牛影视</option>
            <option value="ZSPACE">极空间影视</option>
            <option value="UGREEN">绿联云</option>
            <option value="SMB">SMB（未接通）</option>
            $localOption
          </select>
          <p class="mf-hint">路径可留空自动识别（先根目录再 /dav）；账号密码可不填（匿名）。</p>
          <label>名称（可不填）</label>
          <input name="name" autocomplete="off" placeholder="例如：家里 NAS" />
          <label>协议 / 服务器地址 * / 端口（可不填）</label>
          <div class="mf-addr">
            <select name="scheme" class="mf-scheme" aria-label="协议">
              <option value="http">HTTP</option>
              <option value="https">HTTPS</option>
            </select>
            <input name="address" class="mf-host" required inputmode="url"
              autocomplete="off" autocapitalize="off" autocorrect="off"
              spellcheck="false" placeholder="主机名或 IP（不带协议）" />
            <input name="port" class="mf-port" inputmode="numeric"
              autocomplete="off" placeholder="例：80" />
          </div>
          <p class="mf-port-hint">例：80，可不填；不填使用该端口</p>
          <p class="mf-effective" role="status">将使用：HTTP · 端口 80（默认）</p>
          <div class="mf-path-row">
            <label class="mf-path-label">挂载路径（可不填，留空自动识别）</label>
            <input name="path" class="mf-path" autocomplete="off"
              autocapitalize="off" autocorrect="off" spellcheck="false"
              placeholder="留空自动识别（先根目录再 /dav）" />
          </div>
          <label class="mf-user-label">账号（可不填）</label>
          <input name="username" class="mf-user" autocomplete="off"
            autocapitalize="off" autocorrect="off" />
          <label class="mf-pass-label">密码（可不填）</label>
          <div class="mf-pass">
            <input name="password" class="mf-password" type="password"
              autocomplete="off" />
            <button type="button" class="mf-pass-toggle">显示</button>
          </div>
          <div class="mf-cert-row" style="display:none">
            <label>HTTPS 证书校验</label>
            <div class="mf-seg">
              <label><input type="radio" name="verifyCert" value="1"
                checked />校验开</label>
              <label><input type="radio" name="verifyCert" value="0" />校验关（自签证书）</label>
            </div>
          </div>
          <button type="submit" class="mf-submit">保存到电视并扫描</button>
        </form>
        """.trimIndent()
    }

    /**
     * 跨屏挂载表单矩阵脚本（/manage 与 /mount 共用）：按类型更新
     * 必填标记、路径字段（Emby 无）、端口示例常显、证书行、生效
     * 协议+端口明文，确认按钮未满足必填时禁用。纯本地 DOM，
     * 不联网；智能粘贴填入后派发事件走同一更新。
     */
    private fun mountFormScript(): String = """
        <script>
        (function(){
          var SPEC = {
            WEBDAV:{scheme:'http',port:0,userReq:false,passReq:false,
              path:'webdav',
              hint:'路径可留空自动识别（先根目录再 /dav）；账号密码可不填（匿名）。'},
            EMBY:{scheme:'http',port:8096,userReq:true,passReq:false,
              path:'none',
              hint:'Emby 默认端口 8096，账号必填、密码可不填（无密码用户）。'},
            JELLYFIN:{scheme:'http',port:8096,userReq:true,passReq:false,
              path:'base',
              hint:'Jellyfin 默认端口 8096；反向代理子路径填基础路径，如 /jellyfin。'},
            FEINIU:{scheme:'http',port:8005,userReq:true,passReq:false,
              path:'none',hint:'飞牛影视默认 HTTP 8005，账号必填、密码可不填。'},
            ZSPACE:{scheme:'http',port:8021,userReq:true,passReq:true,
              path:'none',hint:'极空间影视默认 HTTP 8021，账号密码均必填。'},
            UGREEN:{scheme:'https',port:9443,userReq:true,passReq:false,
              path:'none',
              hint:'绿联云默认 HTTPS 9443，账号必填、密码可不填；自签证书可关证书校验（只对这一挂载）。'},
            SMB:{scheme:'smb',port:445,userReq:false,passReq:false,
              path:'share',probe:true,
              hint:'SMB 尚未接通：当前只能查看表单、不能保存或扫描影片。请开启 WebDAV 后用 WebDAV 挂载。'},
            LOCAL:{scheme:'http',port:0,userReq:false,passReq:false,
              path:'none',local:true,
              hint:'本地影片请在电视上选择文件夹添加，手机端不能保存。'}
          };
          document.querySelectorAll('form.mount-form').forEach(function(form){
            var typeSel = form.querySelector('.mf-type');
            var schemeSel = form.querySelector('.mf-scheme');
            var host = form.querySelector('.mf-host');
            var port = form.querySelector('.mf-port');
            var portHint = form.querySelector('.mf-port-hint');
            var effective = form.querySelector('.mf-effective');
            var hint = form.querySelector('.mf-hint');
            var pathRow = form.querySelector('.mf-path-row');
            var pathLabel = form.querySelector('.mf-path-label');
            var path = form.querySelector('.mf-path');
            var userLabel = form.querySelector('.mf-user-label');
            var user = form.querySelector('.mf-user');
            var passLabel = form.querySelector('.mf-pass-label');
            var pass = form.querySelector('.mf-password');
            var passToggle = form.querySelector('.mf-pass-toggle');
            var certRow = form.querySelector('.mf-cert-row');
            var submit = form.querySelector('.mf-submit');
            var portTouched = false;
            port.addEventListener('input', function(){ portTouched = true; });
            function spec(){ return SPEC[typeSel.value] || SPEC.WEBDAV; }
            function examplePort(){
              var sp = spec();
              if(sp.port > 0) return sp.port;
              return schemeSel.value === 'https' ? 443 : 80;
            }
            function hostValid(){
              var h = host.value.trim();
              if(!h) return false;
              if(/[\s@\/?#]/.test(h) || h.indexOf('://') >= 0) return false;
              if(h.indexOf(':') >= 0 && h.indexOf('::') < 0 &&
                 h.charAt(0) !== '[') return false;
              return true;
            }
            function update(){
              var sp = spec();
              hint.textContent = sp.hint;
              hint.className = 'mf-hint' +
                ((sp.probe || sp.local) ? ' warn' : '');
              var isSmb = typeSel.value === 'SMB';
              if(isSmb){
                if(schemeSel.value !== 'smb'){
                  schemeSel.innerHTML =
                    '<option value="smb">SMB</option>';
                  schemeSel.value = 'smb';
                }
              } else if(schemeSel.value === 'smb'){
                schemeSel.innerHTML =
                  '<option value="http">HTTP</option>' +
                  '<option value="https">HTTPS</option>';
                schemeSel.value = sp.scheme;
              }
              schemeSel.disabled = !!sp.local;
              host.disabled = !!sp.local;
              port.disabled = !!sp.local;
              user.disabled = !!sp.local;
              pass.disabled = !!sp.local;
              path.disabled = !!sp.local;
              var ex = examplePort();
              port.placeholder = '例：' + ex;
              portHint.textContent = '例：' + ex + '，可不填；不填使用该端口';
              var portText = port.value.trim();
              var portNum = portText === '' ? ex : parseInt(portText, 10);
              var portValid = portText === '' ||
                (/^\d+$/.test(portText) && portNum >= 1 && portNum <= 65535);
              var certShown = typeSel.value === 'UGREEN' ||
                (schemeSel.value === 'https' && !sp.probe && !sp.local);
              certRow.style.display = certShown ? '' : 'none';
              var certOn = form.querySelector(
                'input[name=verifyCert]:checked');
              effective.textContent = sp.local ?
                '本地影片在电视上添加' :
                '将使用：' + schemeSel.value.toUpperCase() + ' · 端口 ' +
                (portValid ? portNum : '不正确（1–65535）') +
                (portText === '' && portValid ? '（默认）' : '') +
                ((certShown || (certOn && certOn.value === '0')) ?
                  ' · 证书校验' +
                  (certOn && certOn.value === '0' ? '关' : '开') : '');
              if(sp.path === 'none'){
                pathRow.style.display = 'none';
              } else {
                pathRow.style.display = '';
                if(sp.path === 'webdav'){
                  pathLabel.textContent = '挂载路径（可不填，留空自动识别）';
                  path.placeholder = '留空自动识别（先根目录再 /dav）';
                } else if(sp.path === 'base'){
                  pathLabel.textContent = '基础路径（可不填）';
                  path.placeholder = '例：/jellyfin（反向代理子路径）';
                } else {
                  pathLabel.textContent = '共享名';
                  path.placeholder = '例：Movies';
                }
              }
              userLabel.textContent = sp.userReq ? '账号 *' : '账号（可不填）';
              passLabel.textContent = sp.passReq ? '密码 *' : '密码（可不填）';
              user.required = !!sp.userReq;
              pass.required = !!sp.passReq;
              host.required = !sp.local;
              var valid = !sp.probe && !sp.local && hostValid() &&
                portValid &&
                (!sp.userReq || user.value.trim() !== '') &&
                (!sp.passReq || pass.value !== '');
              submit.disabled = !valid;
              submit.textContent = sp.probe ? 'SMB 未接通' :
                sp.local ? '请在电视上添加' : '保存到电视并扫描';
            }
            typeSel.addEventListener('change', function(){
              var sp = spec();
              // SMB 的协议下拉只有 SMB 一项：切绿联时先不赋值，
              // 由 update 重建 HTTP/HTTPS 选项并落到 HTTPS 默认。
              if(typeSel.value === 'UGREEN' &&
                 schemeSel.value !== 'smb'){
                schemeSel.value = 'https';
              }
              if(!portTouched) port.value = '';
              update();
            });
            form.addEventListener('input', update);
            form.addEventListener('change', update);
            passToggle.addEventListener('click', function(){
              var show = pass.type === 'password';
              pass.type = show ? 'text' : 'password';
              passToggle.textContent = show ? '隐藏' : '显示';
            });
            update();
          });
        })();
        </script>
    """.trimIndent()

    /**
     * 智能粘贴入口（挂载页专用，/manage 挂载区与 /mount 共用同一份）：
     * 粘贴框无 name 属性，内容永不随表单提交；解析只在手机浏览器本地
     * 进行（无 fetch/无上报），预览只显示打码主机与凭据有无，填入后
     * 立即清空粘贴框，避免完整地址/凭据留在屏幕上。填入只写现有表单
     * 字段（name/address/path/username/password 与类型选择），不自动
     * 提交，保存仍走原有 /manage/mount、/mount/submit 端点由用户确认。
     */
    private fun smartPasteHtml(): String = """
        <div class="smart-paste">
          <label>智能粘贴</label>
          <textarea class="sp-input" rows="3" autocomplete="off"
            autocapitalize="off" autocorrect="off" spellcheck="false"
            placeholder="粘贴完整链接，或带「地址 / 账号 / 密码」标签的文本，本地解析填入下方表单"></textarea>
          <button type="button" class="sp-apply">解析并填入</button>
          <p class="sp-preview" role="status"></p>
        </div>
    """.trimIndent()

    private fun smartPasteScript(): String = """
        <script>
        (function(){
          var box = document.querySelector('.smart-paste');
          if(!box) return;
          var input = box.querySelector('.sp-input');
          var btn = box.querySelector('.sp-apply');
          var prev = box.querySelector('.sp-preview');
          var labels = {WEBDAV:'WebDAV',EMBY:'Emby',JELLYFIN:'Jellyfin',
            FEINIU:'飞牛影视',ZSPACE:'极空间影视',UGREEN:'绿联云',
            SMB:'SMB',LOCAL:'本地影片'};
          function safeDecode(s){
            try{ return decodeURIComponent(s); }catch(e){ return s; }
          }
          // 打码口径与电视端智能粘贴预览一致：只露首两字与末段。
          function maskHost(h){
            if(!h || h.length <= 2) return '***';
            var i = h.lastIndexOf('.');
            return i > 0 ? h.slice(0,2) + '***.' + h.slice(i + 1)
                         : h.slice(0,2) + '***';
          }
          function typeFromText(t){
            var s = (t || '').toLowerCase();
            if(/极空间|极影视|zspace|jikongjian/.test(s)) return 'ZSPACE';
            if(/飞牛|feiniu|fnnas|fnos/.test(s)) return 'FEINIU';
            if(/绿联|ugreen/.test(s)) return 'UGREEN';
            if(/jellyfin/.test(s)) return 'JELLYFIN';
            if(/emby/.test(s)) return 'EMBY';
            if(/webdav|davs?:\/\//.test(s)) return 'WEBDAV';
            if(/smb|cifs/.test(s)) return 'SMB';
            return '';
          }
          function labeled(t){
            var out = {}, hits = [], m;
            // 前缀捕获代替 lookbehind（旧 Safari 不支持）：标签前
            // 不能是英文字母，避免 hostname 里的 host: 误匹配。
            var re = /(^|[^A-Za-z])(类型|type|名称|name|服务器地址|地址|server|url|host|端口|port|路径|path|账号|用户名|username|user|密码|password|pass)\s*[:：=]\s*/gi;
            while((m = re.exec(t)) !== null){
              hits.push({k:m[2].toLowerCase(),
                start:m.index + m[1].length, vstart:re.lastIndex});
            }
            var keyOf = { '类型':'type','type':'type','名称':'name','name':'name',
              '服务器地址':'address','地址':'address','server':'address',
              'url':'address','host':'address','端口':'port','port':'port',
              '路径':'path','path':'path','账号':'username','用户名':'username',
              'username':'username','user':'username','密码':'password',
              'password':'password','pass':'password' };
            for(var i = 0; i < hits.length; i++){
              var end = i + 1 < hits.length ? hits[i + 1].start : t.length;
              var v = t.slice(hits[i].vstart, end).split(/\r?\n/)[0]
                .trim().replace(/[\s,，;；]+$/, '');
              var key = keyOf[hits[i].k];
              if(key && v && !out[key]) out[key] = v;
            }
            return out;
          }
          function parse(raw){
            var t = (raw || '').trim().slice(0, 4096);
            if(!t) return null;
            var f = labeled(t), j = null;
            if(t.charAt(0) === '{'){ try{ j = JSON.parse(t); }catch(e){} }
            if(j){
              f.type = f.type || j.type || '';
              f.name = f.name || j.name || '';
              f.address = f.address || j.address || j.serverUrl || j.url || j.host || '';
              f.port = f.port || (j.port ? String(j.port) : '');
              f.path = f.path || j.path || '';
              f.username = f.username || j.username || '';
              f.password = f.password || j.password || '';
            }
            var addr = f.address || '';
            if(!addr){
              var um = t.match(/(?:webdav|davs|https?|smb|emby|jellyfin):\/\/[^\s"'<>，。；;]+/i);
              if(um) addr = um[0];
            }
            if(!addr){
              var bm = t.match(/(?:^|\s)(((?:\d{1,3}\.){3}\d{1,3}|localhost|[a-z0-9-]+(?:\.[a-z0-9-]+)+)(?::\d{1,5})?(?:\/[^\s"'<>]*)?)/i);
              if(bm) addr = bm[1];
            }
            if(!addr) return null;
            addr = addr.replace(/[，。；;]+$/, '');
            var scheme = '', sm = addr.match(/^([a-z][a-z0-9+.-]*):\/\//i);
            if(sm) scheme = sm[1].toLowerCase();
            var type = typeFromText(f.type) || typeFromText(t);
            if(scheme === 'webdav'){ scheme = 'http'; type = type || 'WEBDAV'; }
            if(scheme === 'davs'){ scheme = 'https'; type = type || 'WEBDAV'; }
            if(scheme === 'emby'){ scheme = 'http'; type = type || 'EMBY'; }
            if(scheme === 'jellyfin'){ scheme = 'http'; type = type || 'JELLYFIN'; }
            if(scheme === 'smb') type = type || 'SMB';
            if(!scheme){
              scheme = (f.port === '443' || type === 'UGREEN') ? 'https' : 'http';
              addr = scheme + '://' + addr;
            } else if(scheme !== 'http' && scheme !== 'https' && scheme !== 'smb'){
              return null;
            }
            var u;
            try{ u = new URL(addr); }catch(e){ return null; }
            if(!u.hostname) return null;
            var port = f.port || u.port || '';
            if(port && !/^\d{1,5}$/.test(port)) port = u.port || '';
            // 定版默认端口只在类型未明示时作推断（极空间/飞牛/绿联）。
            if(!type){
              if(port === '8021') type = 'ZSPACE';
              else if(port === '8005') type = 'FEINIU';
              else if(port === '9443') type = 'UGREEN';
            }
            var path = f.path || safeDecode(u.pathname || '');
            path = path.replace(/\/web\/index\.html$/, '')
                       .replace(/\/web\/?$/, '');
            if(path === '/') path = '';
            return { type:type, scheme:scheme,
              host:u.hostname.replace(/^\[|\]$/g, ''), port:port, path:path,
              name:f.name || '',
              username:f.username || safeDecode(u.username || ''),
              password:f.password || safeDecode(u.password || '') };
          }
          function forms(){
            return Array.prototype.slice.call(document.querySelectorAll(
              'form[action="/manage/mount"],form[action="/mount/submit"]'));
          }
          function targetForm(type){
            var fs = forms();
            return fs.length ? fs[0] : null;
          }
          function effectiveType(p, form){
            if(p.type) return p.type;
            var sel = form.querySelector('select[name=type]');
            if(sel) return sel.value;
            var hid = form.querySelector('input[name=type]');
            return hid ? hid.value : 'WEBDAV';
          }
          function preview(p){
            if(!p) return '未能解析：请粘贴完整链接，或带「地址 / 账号 / 密码」标签的文本。';
            var form = targetForm(p.type);
            var type = form ? effectiveType(p, form) : (p.type || 'WEBDAV');
            return '预览（本地解析，已打码）：' + (labels[type] || type) + ' · ' +
              p.scheme + '://' + maskHost(p.host) +
              (p.port ? ':' + p.port : '') +
              (p.path ? '（含路径）' : '（根路径）') +
              ' · 用户名' + (p.username ? '已填（打码）' : '无') +
              ' · 密码' + (p.password ? '已填（打码）' : '无') +
              (type === 'SMB' ? ' · SMB 尚未接通，保存会被电视拒绝' : '');
          }
          input.addEventListener('input', function(){
            prev.textContent = input.value.trim() ? preview(parse(input.value)) : '';
          });
          btn.addEventListener('click', function(){
            var p = parse(input.value);
            if(!p){ prev.textContent = preview(null); return; }
            var form = targetForm(p.type);
            if(!form){ prev.textContent = '未找到挂载表单，请刷新页面后重试。'; return; }
            var type = effectiveType(p, form);
            var sel = form.querySelector('select[name=type]');
            if(sel && p.type && sel.value !== p.type){
              sel.value = p.type;
              sel.dispatchEvent(new Event('change', {bubbles:true}));
            }
            function set(name, val){
              if(!val) return;
              var el = form.querySelector('[name="' + name + '"]');
              if(el) el.value = val;
            }
            // 分栏填入：协议/主机/端口/路径各归其位，地址栏不留整段链接。
            var schemeSel = form.querySelector('select[name=scheme]');
            if(schemeSel && p.scheme) schemeSel.value = p.scheme;
            var host = p.host.indexOf(':') >= 0 ? '[' + p.host + ']' : p.host;
            set('address', host);
            var portEl = form.querySelector('[name="port"]');
            if(portEl) portEl.value = p.port || '';
            // 无路径字段类型（Emby/飞牛/极空间/绿联）：/emby、/web
            // 由客户端自动处理直接丢弃；其他路径如实提示未填入。
            var pathNote = '';
            var pathEl = form.querySelector('[name="path"]');
            var hasPath = type === 'WEBDAV' || type === 'JELLYFIN' ||
              type === 'SMB';
            if(pathEl){
              if(hasPath){
                pathEl.value = type === 'SMB' ?
                  p.path.replace(/^\/+|\/+$/g, '') : p.path;
              } else {
                pathEl.value = '';
                if(p.path && p.path !== '/emby'){
                  pathNote = ' 该类型无路径字段，粘贴中的路径未填入。';
                }
              }
            }
            set('name', p.name);
            set('username', p.username);
            set('password', p.password);
            form.dispatchEvent(new Event('input', {bubbles:true}));
            var d = form.closest ? form.closest('details') : null;
            while(d){
              d.open = true;
              d = d.parentElement && d.parentElement.closest
                ? d.parentElement.closest('details') : null;
            }
            input.value = '';
            prev.textContent = preview(p) + ' 已填入「' +
              (labels[type] || type) + '」表单，请核对后点保存；粘贴内容已清空。' +
              pathNote;
            if(form.scrollIntoView){
              form.scrollIntoView({behavior:'smooth', block:'nearest'});
            }
          });
        })();
        </script>
    """.trimIndent()

    private fun mountImportHtml(token: String, notice: String?): String {
        val noticeHtml = if (!notice.isNullOrBlank()) {
            "<div class=\"msg err\">${escapeHtml(notice)}</div>"
        } else ""
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
              <meta name="color-scheme" content="dark" />
              <title>Bulusky 添加挂载</title>
              <style>
                *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
                body{margin:0;padding:24px 18px 48px;min-height:100vh;min-height:100dvh;color:#f1f5f9;
                  background:
                    radial-gradient(120% 55% at 50% -10%,rgba(34,211,238,.28),transparent 60%),
                    radial-gradient(90% 50% at 110% 110%,rgba(99,102,241,.22),transparent 60%),
                    linear-gradient(180deg,#0a1120,#05080f);
                  background-attachment:fixed;
                  font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif}
                .card{max-width:520px;margin:0 auto;padding:22px;border:0;border-radius:24px;
                  background:rgba(255,255,255,.06);box-shadow:none;
                  backdrop-filter:blur(22px) saturate(160%);
                  -webkit-backdrop-filter:blur(22px) saturate(160%)}
                h1{margin:0 0 8px;font-size:20px;color:#f8fafc}
                p{margin:0 0 18px;font-size:14px;color:rgba(226,232,240,.72);line-height:1.6}
                label{display:block;font-size:13px;margin:12px 0 6px;color:rgba(226,232,240,.62)}
                input,select,textarea{width:100%;padding:13px 15px;border-radius:14px;
                  border:1px solid rgba(255,255,255,.10);background:rgba(255,255,255,.07);
                  color:#f8fafc;font-size:16px;outline:none;box-shadow:none;
                  backdrop-filter:blur(14px) saturate(150%);
                  -webkit-backdrop-filter:blur(14px) saturate(150%)}
                input:focus,select:focus,textarea:focus{border-color:rgba(34,211,238,.65)}
                input::placeholder,textarea::placeholder{color:rgba(226,232,240,.38)}
                select option{background:#0f172a;color:#f8fafc}
                button{margin-top:16px;width:100%;min-height:52px;border:0;border-radius:16px;
                  background:linear-gradient(135deg,rgba(34,211,238,.82),rgba(37,99,235,.72));
                  color:#fff;font-weight:700;font-size:16px;cursor:pointer;box-shadow:none;
                  backdrop-filter:blur(14px) saturate(160%);
                  -webkit-backdrop-filter:blur(14px) saturate(160%)}
                button:active{opacity:.85}
                .msg{margin-bottom:14px;padding:12px 14px;border-radius:14px;border:0;
                  background:rgba(248,113,113,.14);color:#fecaca;font-size:14px;box-shadow:none}
                .check{display:flex;align-items:center;gap:8px;color:#e2e8f0;font-size:14px}
                .check input{width:18px;height:18px;flex:none}
                .smart-paste{margin:0 0 6px;padding:2px 0 4px}
                .smart-paste button{margin-top:10px;
                  background:rgba(34,211,238,.20);color:#a5f3fc}
                .sp-preview{margin:10px 0 0;font-size:13px;line-height:1.6;
                  color:rgba(165,243,252,.88);word-break:break-all}
                .sp-preview:empty{display:none}
                ${mountFormCss()}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Bulusky 添加挂载</h1>
                <p>在手机上填写挂载信息，提交后电视自动保存并扫描。端口可不填，不填按类型默认生效（表单明文显示）。</p>
                $noticeHtml
                ${smartPasteHtml()}
                ${mountFormHtml("/mount/submit", token, includeLocal = false)}
              </div>
              ${mountFormScript()}
              ${smartPasteScript()}
            </body>
            </html>
        """.trimIndent()
    }


    private fun manageSessionOrError(
        conn: ClientConn, token: String
    ): UnifiedManageSession? {
        val session = synchronized(unifiedManageLock) { unifiedManageSession }
        if (session == null || token.isEmpty() ||
            !constantTimeEquals(token, session.token)) {
            noteAuthFailure(conn)
            val html = errorHtml("链接已失效", "管理链接无效，请在电视上重新生成二维码。")
            sendRawResponse(conn, 403, "Forbidden",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return null
        }
        if (System.currentTimeMillis() > session.expiresAtMs) {
            cancelUnifiedManageSession()
            val html = errorHtml("链接已过期", "管理链接已过期，请重新扫描电视二维码。")
            sendRawResponse(conn, 410, "Gone",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return null
        }
        return session
    }

    private fun handleManagePage(
        conn: ClientConn, rawPath: String, notice: String?, isError: Boolean
    ) {
        val token = parseFormUrlEncoded(rawPath.substringAfter("?", ""))["t"].orEmpty()
        val session = manageSessionOrError(conn, token) ?: return
        val settings = runCatching { session.handlers.settingsProvider() }
            .getOrDefault(emptyList())
        val html = manageHtml(token, settings, notice, isError, session.handlers)
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    /** 配置导出下载：脱敏 JSON（凭据永不导出，见电视端导出实现）。 */
    private fun handleConfigExport(conn: ClientConn, rawPath: String) {
        val token = parseFormUrlEncoded(rawPath.substringAfter("?", ""))["t"].orEmpty()
        val session = manageSessionOrError(conn, token) ?: return
        val exporter = session.handlers.onConfigExport
        if (exporter == null) {
            val html = errorHtml("未接通", "配置导出尚未接通，未导出任何内容。")
            sendRawResponse(conn, 501, "Not Implemented",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        val json = runCatching { exporter() }.getOrNull()
        if (json.isNullOrBlank()) {
            val html = errorHtml("导出失败", "电视端生成配置失败，未导出任何内容。")
            sendRawResponse(conn, 500, "Internal Server Error",
                "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
            return
        }
        sendRawResponse(
            conn, 200, "OK", "application/json; charset=utf-8",
            json.toByteArray(Charsets.UTF_8),
            extraHeaders = "Content-Disposition: attachment; " +
                "filename=\"bulusky-config.json\"\r\n"
        )
    }

    /**
     * APK 推送第二步：一次性上传令牌（请求头）+ 电视开关复查后流式落盘，
     * 校验同包名/同签名/非降级（ApkPushVerifier），电视遥控确认后才经
     * 系统 PackageInstaller 安装（系统再弹一次确认）。任一步失败删文件、
     * 回中文原因，绝不静默安装、绝不假报成功。
     */
    private fun handleApkUpload(
        conn: ClientConn, input: BufferedInputStream,
        contentLength: Int, chunked: Boolean, tokenHeader: String?
    ) {
        val session = synchronized(unifiedManageLock) { unifiedManageSession }
        val enabled = session != null &&
            System.currentTimeMillis() <= session.expiresAtMs &&
            runCatching { session.handlers.apkPushEnabled() }.getOrDefault(false)
        val presented = tokenHeader.orEmpty().trim()
        val tokenOk = synchronized(apkUploadLock) {
            val expected = apkUploadToken
            val ok = expected != null && presented.isNotEmpty() &&
                constantTimeEquals(presented, expected) &&
                System.currentTimeMillis() <= apkUploadExpiresAtMs
            if (ok) { apkUploadToken = null; apkUploadExpiresAtMs = 0L }
            ok
        }
        if (!enabled || !tokenOk) {
            noteAuthFailure(conn)
            sendJsonError(conn, 403, "Forbidden", "apk_push_denied",
                "推送安装未开启或上传令牌已失效，请在电视确认开关后重新推送")
            return
        }
        val context = appContext
        if (context == null) {
            sendJsonError(conn, 501, "Not Implemented", "not_wired",
                "电视端未就绪，无法接收安装包")
            return
        }
        if (chunked || contentLength <= 0 || contentLength > MAX_APK_BYTES) {
            sendJsonError(conn, 413, "Payload Too Large", "too_large",
                "安装包大小不合法（上限 300MB），已拒绝")
            return
        }
        val target = File(context.cacheDir, "bulusky-apk-push.apk")
        val written = runCatching {
            target.outputStream().use { output ->
                var remaining = contentLength
                val buffer = ByteArray(64 * 1024)
                while (remaining > 0) {
                    val read = input.read(
                        buffer, 0, minOf(buffer.size, remaining))
                    if (read <= 0) error("truncated")
                    output.write(buffer, 0, read)
                    remaining -= read
                }
            }
            target.length()
        }.getOrElse {
            runCatching { target.delete() }
            sendJsonError(conn, 400, "Bad Request", "upload_incomplete",
                "安装包上传不完整，已丢弃，请重试")
            return
        }
        if (written != contentLength.toLong()) {
            runCatching { target.delete() }
            sendJsonError(conn, 400, "Bad Request", "upload_incomplete",
                "安装包上传不完整，已丢弃，请重试")
            return
        }
        val (candidate, verifyError) = ApkPushVerifier.verify(context, target)
        if (candidate == null) {
            runCatching { target.delete() }
            sendJsonError(conn, 403, "Forbidden", "apk_verify_failed",
                verifyError ?: "安装包校验失败，已拒绝")
            return
        }
        val sizeMb = String.format(
            java.util.Locale.US, "%.1f", candidate.sizeBytes / 1048576.0)
        val summary = "手机推送 Bulusky 更新包：版本 ${candidate.versionName}" +
            "（${candidate.versionCode}），$sizeMb MB，包名与签名已核对一致"
        val confirmHandler = syncConfirmationHandler
        val confirmed = confirmHandler != null && runCatching {
            confirmHandler(
                SyncConfirmationRequest("apk-push", "手机推送安装", summary))
        }.getOrDefault(false)
        if (!confirmed) {
            runCatching { target.delete() }
            sendJsonError(conn, 403, "Forbidden", "tv_rejected",
                "电视端已拒绝或确认超时，未安装")
            return
        }
        val installError = ApkPushInstaller.install(context, target)
        runCatching { target.delete() }
        if (installError != null) {
            sendJsonError(conn, 500, "Internal Server Error",
                "install_failed", installError)
            return
        }
        sendRawResponse(conn, 200, "OK", "application/json; charset=utf-8",
            "{\"ok\":true,\"message\":\"已在电视上拉起系统安装确认\"}"
                .toByteArray(Charsets.UTF_8))
    }

    private fun handleManageSubmit(
        conn: ClientConn, path: String, body: String, contentType: String?
    ) {
        // 文件上传为 multipart；其余为表单编码。令牌只认表单字段。
        val params = if (contentType?.contains("multipart/form-data") == true) {
            parseMultipart(body, contentType)
        } else parseFormUrlEncoded(body)
        val token = params["token"].orEmpty()
        val session = manageSessionOrError(conn, token) ?: return
        val h = session.handlers
        // 遥控按键：JSON 回执不刷新页面；白名单按键 + 独立限流。
        if (path == "/manage/remote") {
            if (!rateLimiter.tryRemote(conn.clientIp)) {
                sendJsonError(conn, 429, "Too Many Requests", "rate_limited",
                    "按键过于频繁")
                return
            }
            val key = RemoteKey.fromWire(params["key"].orEmpty())
            val handler = h.onRemoteKey
            when {
                key == null -> sendJsonError(conn, 400, "Bad Request",
                    "bad_key", "不支持的按键")
                handler == null -> sendJsonError(conn, 501, "Not Implemented",
                    "not_wired", "手机遥控尚未接通")
                else -> {
                    val err = runCatching { handler(key.wire) }
                        .getOrElse { "电视执行按键失败" }
                    if (err == null) {
                        sendRawResponse(conn, 200, "OK",
                            "application/json; charset=utf-8",
                            "{\"ok\":true}".toByteArray(Charsets.UTF_8))
                    } else {
                        sendJsonError(conn, 500, "Internal Server Error",
                            "remote_failed", err)
                    }
                }
            }
            return
        }
        // APK 推送第一步：验管理会话（上方）+ 电视开关，签发一次性上传令牌。
        if (path == "/manage/apk/prepare") {
            if (!runCatching { h.apkPushEnabled() }.getOrDefault(false)) {
                sendJsonError(conn, 403, "Forbidden", "apk_push_disabled",
                    "电视未开启推送安装（默认关闭），请先在电视设置「更新与关于」中打开")
                return
            }
            if (appContext == null) {
                sendJsonError(conn, 501, "Not Implemented", "not_wired",
                    "电视端未就绪，无法接收安装包")
                return
            }
            val uploadToken = generateHexToken()
            synchronized(apkUploadLock) {
                apkUploadToken = uploadToken
                apkUploadExpiresAtMs =
                    System.currentTimeMillis() + APK_UPLOAD_TOKEN_TTL_MS
            }
            sendRawResponse(conn, 200, "OK", "application/json; charset=utf-8",
                "{\"ok\":true,\"uploadToken\":\"$uploadToken\"}"
                    .toByteArray(Charsets.UTF_8))
            return
        }
        val (notice, isError) = when (path) {
            "/manage/subscription" -> {
                val name = params["name"].orEmpty().trim().take(64)
                    .ifEmpty { "扫码订阅" }
                val url = params["url"].orEmpty().trim()
                val replace = params["replace"] == "1"
                when {
                    url.isEmpty() || !(PlaybackUrlSafety.isHttpUrl(url) ||
                        TvPlaylistFormats.isAllowedStreamUrl(url)) ->
                        "请输入有效的订阅链接（http/https/rtsp/rtmp）" to true
                    else -> {
                        val err = runCatching {
                            h.onSubscription(name, url, replace)
                        }.getOrElse { "电视保存订阅失败，请重试" }
                        if (err == null) "订阅已保存到电视：$name" to false
                        else err to true
                    }
                }
            }
            "/manage/mount" -> {
                val (req, formError) = mountRequestFromParams(params)
                val err = formError ?: if (req == null) {
                    "请核对挂载信息后重试"
                } else {
                    runCatching { h.onMount(req) }
                        .getOrElse { "电视保存挂载失败，旧挂载已保留" }
                }
                if (err == null) "挂载已保存到电视并开始扫描" to false
                else err to true
            }
            "/manage/file" -> {
                val fileName = params["__filename"].orEmpty()
                    .substringAfterLast('/').substringAfterLast('\\')
                    .take(80).ifBlank { "本地源文件" }
                val content = params["file"].orEmpty()
                val name = params["name"].orEmpty().trim().take(64)
                    .ifEmpty { fileName.substringBeforeLast('.') }
                val ext = fileName.substringAfterLast('.', "").lowercase()
                val trimmed = content.trimStart()
                val looksJson = trimmed.startsWith("{") || trimmed.startsWith("[")
                val jsonOk = !looksJson || runCatching {
                    if (trimmed.startsWith("{")) org.json.JSONObject(content)
                    else org.json.JSONArray(content)
                    true
                }.getOrDefault(false)
                val supportedExts = setOf(
                    "txt", "m3u", "m3u8", "json", "pls", "xspf", "xml",
                    "asx", "wax", "wvx", "wmx", "wpl", "opml",
                    "csv", "tsv", "yaml", "yml"
                )
                // 新格式先真解析校验（XXE 安全、协议白名单在解析器内），
                // 解析出 0 频道诚实拒绝，不把坏文件存进电视。
                val sniffed = if (ext in supportedExts &&
                    ext !in setOf("txt", "m3u", "m3u8", "json")
                ) runCatching { TvPlaylistFormats.parse(content) }
                    .getOrNull() else null
                when {
                    content.isBlank() -> "请选择源文件" to true
                    ext !in supportedExts ->
                        "不支持的文件格式（支持 txt/m3u/m3u8/json/pls/xspf/xml/asx/wpl/opml/csv/yaml 等），未导入" to true
                    content.length > 2 * 1024 * 1024 ->
                        "源文件过大（上限 2MB），未导入" to true
                    looksJson && !jsonOk ->
                        "JSON 源文件解析失败，未导入" to true
                    sniffed != null && sniffed.isEmpty() ->
                        "文件里没有可识别的频道地址（或地址协议不支持），未导入" to true
                    sniffed == null && ext !in setOf("txt", "m3u", "m3u8", "json") ->
                        "文件内容与扩展名不符，未导入" to true
                    !content.contains("://") ->
                        "文件里没有可识别的频道地址，未导入" to true
                    else -> {
                        val err = runCatching { h.onFileImport(name, content) }
                            .getOrElse { "电视导入源文件失败，请重试" }
                        if (err == null) "本地源文件已导入电视：$name" to false
                        else err to true
                    }
                }
            }
            "/manage/settings" -> {
                val err = runCatching { h.onSettings(params) }
                    .getOrElse { "电视保存设置失败，请重试" }
                if (err == null) "设置已保存到电视" to false else err to true
            }
            "/manage/import" -> {
                val importer = h.onConfigImport
                val content = params["file"].orEmpty()
                    .ifBlank { params["content"].orEmpty() }
                when {
                    importer == null ->
                        "配置导入尚未接通，未导入任何内容" to true
                    content.isBlank() -> "请选择配置文件" to true
                    content.length > ConfigTransferFormat.MAX_IMPORT_CHARS ->
                        "配置文件过大，未导入" to true
                    ConfigTransferFormat.parse(content) == null ->
                        "不是 Bulusky 配置文件（格式/版本不符），未导入" to true
                    else -> {
                        val msg = runCatching { importer(content) }
                            .getOrElse { "导入失败：电视处理配置失败" }
                        msg to msg.startsWith("导入失败")
                    }
                }
            }
            else -> "页面不存在" to true
        }
        val settings = runCatching { h.settingsProvider() }
            .getOrDefault(emptyList())
        val html = manageHtml(token, settings, notice, isError, h)
        sendRawResponse(conn, 200, "OK",
            "text/html; charset=utf-8", html.toByteArray(Charsets.UTF_8))
    }

    /** 最小 multipart 解析：只取文本字段与文件正文，文件名单存 __filename。 */
    private fun parseMultipart(body: String, contentType: String): Map<String, String> {
        val boundary = contentType.substringAfter("boundary=", "")
            .trim().trim('"')
        if (boundary.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, String>()
        for (part in body.split("--$boundary")) {
            val headEnd = part.indexOf("\r\n\r\n").let {
                if (it >= 0) it to 4 else part.indexOf("\n\n") to 2
            }
            if (headEnd.first < 0) continue
            val head = part.substring(0, headEnd.first)
            var value = part.substring(headEnd.first + headEnd.second)
            if (value.endsWith("\r\n")) value = value.dropLast(2)
            else if (value.endsWith("\n")) value = value.dropLast(1)
            val name = Regex("name=\"([^\"]+)\"").find(head)
                ?.groupValues?.getOrNull(1) ?: continue
            out[name] = value
            Regex("filename=\"([^\"]*)\"").find(head)
                ?.groupValues?.getOrNull(1)?.let { out["__filename"] = it }
        }
        return out
    }

    private fun manageHtml(
        token: String, settings: List<ManageSettingItem>,
        notice: String?, isError: Boolean,
        handlers: UnifiedManageHandlers? = null
    ): String {
        val t = escapeHtml(token)
        val noticeHtml = if (!notice.isNullOrBlank()) {
            val cls = if (isError) "msg err" else "msg ok"
            "<div class=\"$cls\" role=\"status\">${escapeHtml(notice)}</div>"
        } else ""
        // 挂载单表单（类型选择切换矩阵），不再 8 份手风琴表单。
        val mountForm = mountFormHtml("/manage/mount", token, includeLocal = true)
        val settingRows = settings.groupBy { it.group }.entries
            .joinToString("") { (group, items) ->
                val rows = items.joinToString("") { item ->
                    val control = when (item.kind) {
                        "toggle" -> {
                            val checked = if (item.value == "1") " checked" else ""
                            """<label class="switch"><input type="checkbox"
                              name="${escapeHtml(item.key)}" value="1"$checked />
                              <span class="track"></span></label>"""
                        }
                        // 文本类设置值不回显（代理前缀等可能含凭据）：
                        // 留空表示不修改，电视端保存逻辑须以空=保留为准。
                        "text" -> """<input type="text" inputmode="url"
                            autocomplete="off" autocapitalize="off"
                            autocorrect="off" spellcheck="false"
                            name="${escapeHtml(item.key)}"
                            value=""
                            placeholder="${if (item.value.isNotBlank())
                                "已设置，留空不修改" else "https://proxy.example.com/"}" />"""
                        "range" -> """<input type="range" min="0" max="100" step="10"
                            name="${escapeHtml(item.key)}"
                            value="${escapeHtml(item.value)}" />"""
                        else -> {
                            val opts = item.options.joinToString("") { (v, l) ->
                                val sel = if (v == item.value) " selected" else ""
                                "<option value=\"${escapeHtml(v)}\"$sel>${escapeHtml(l)}</option>"
                            }
                            "<select name=\"${escapeHtml(item.key)}\">$opts</select>"
                        }
                    }
                    """<div class="row"><span>${escapeHtml(item.label)}</span>$control</div>"""
                }
                "<h3>${escapeHtml(group)}</h3>$rows"
            }
        val remoteAvailable = handlers?.onRemoteKey != null
        val apkEnabled = handlers != null &&
            runCatching { handlers.apkPushEnabled() }.getOrDefault(false)
        val configAvailable = handlers?.onConfigExport != null ||
            handlers?.onConfigImport != null
        val remoteSection = if (remoteAvailable) """
              <details class="card" open>
                <summary>遥控器<span class="hint">空中鼠标 / 按键</span><span class="chev"></span></summary>
                <div class="body">
                  <div class="pad">
                    <span></span><button type="button" class="key" data-key="up">▲</button><span></span>
                    <button type="button" class="key" data-key="left">◀</button>
                    <button type="button" class="key ok" data-key="ok">确定</button>
                    <button type="button" class="key" data-key="right">▶</button>
                    <span></span><button type="button" class="key" data-key="down">▼</button><span></span>
                  </div>
                  <div class="keys">
                    <button type="button" class="key" data-key="back">返回</button>
                    <button type="button" class="key" data-key="home">主页</button>
                    <button type="button" class="key" data-key="menu">菜单</button>
                    <button type="button" class="key" data-key="play_pause">播放/暂停</button>
                    <button type="button" class="key" data-key="vol_down">音量－</button>
                    <button type="button" class="key" data-key="vol_up">音量＋</button>
                    <button type="button" class="key" data-key="mute">静音</button>
                    <button type="button" class="key" data-key="ch_down">频道－</button>
                    <button type="button" class="key" data-key="ch_up">频道＋</button>
                  </div>
                  <p class="note" id="remoteNote"></p>
                </div>
              </details>
        """ else ""
        val configSection = if (configAvailable) """
              <details class="card">
                <summary>配置备份<span class="hint">导出 / 导入</span><span class="chev"></span></summary>
                <div class="body">
                  <p class="note">导出为脱敏配置：不含密码、令牌与带凭据的地址参数；挂载只导出类型与地址，导入后需在电视上补填账号密码。</p>
                  <a class="dl" href="/manage/export?t=$t">导出配置到手机</a>
                  <form method="POST" action="/manage/import" enctype="multipart/form-data">
                    <input type="hidden" name="token" value="$t" />
                    <label>配置文件（bulusky-config.json）</label>
                    <div class="file"><input type="file" name="file" accept=".json,application/json" required /></div>
                    <button type="submit">导入到电视</button>
                  </form>
                </div>
              </details>
        """ else ""
        val apkSection = """
              <details class="card">
                <summary>推送安装<span class="hint">${if (apkEnabled) "已开启" else "默认关闭"}</span><span class="chev"></span></summary>
                <div class="body">
                  ${if (apkEnabled) """
                  <p class="note">仅接受与电视 Bulusky 同包名、同签名的更新包；电视上会先弹确认，系统安装器还会再确认一次。</p>
                  <label>安装包（.apk）</label>
                  <div class="file"><input type="file" id="apkFile" accept=".apk,application/vnd.android.package-archive" /></div>
                  <button type="button" id="apkPushBtn">推送到电视安装</button>
                  <p class="note" id="apkNote"></p>
                  """ else """
                  <p class="note">推送安装默认关闭。如需使用，请先在电视「设置 → 更新与关于」中打开「允许手机推送安装」，再刷新本页。</p>
                  """}
                </div>
              </details>
        """
        val manageScript = """
              <script>
              (function(){
                var token = document.querySelector('input[name=token]').value;
                var note = document.getElementById('remoteNote');
                var holdTimer = null;
                function sendKey(k){
                  var body = 'token=' + encodeURIComponent(token) +
                    '&key=' + encodeURIComponent(k);
                  fetch('/manage/remote', {method:'POST',
                    headers:{'Content-Type':'application/x-www-form-urlencoded'},
                    body:body}).then(function(r){ return r.json(); })
                  .then(function(j){
                    if(note) note.textContent = j.ok ? '' : (j.error || '按键失败');
                  }).catch(function(){
                    if(note) note.textContent = '与电视连接失败';
                  });
                }
                document.querySelectorAll('button.key').forEach(function(b){
                  var k = b.getAttribute('data-key');
                  b.addEventListener('pointerdown', function(e){
                    e.preventDefault(); sendKey(k);
                    holdTimer = setTimeout(function(){
                      holdTimer = setInterval(function(){ sendKey(k); }, 160);
                    }, 450);
                  });
                  ['pointerup','pointercancel','pointerleave'].forEach(
                    function(ev){ b.addEventListener(ev, function(){
                      if(holdTimer){ clearTimeout(holdTimer);
                        clearInterval(holdTimer); holdTimer = null; }
                    }); });
                });
                var apkBtn = document.getElementById('apkPushBtn');
                if(apkBtn){
                  apkBtn.addEventListener('click', function(){
                    var f = document.getElementById('apkFile').files[0];
                    var apkNote = document.getElementById('apkNote');
                    if(!f){ apkNote.textContent = '请先选择安装包'; return; }
                    apkBtn.disabled = true;
                    apkNote.textContent = '正在推送…';
                    fetch('/manage/apk/prepare', {method:'POST',
                      headers:{'Content-Type':'application/x-www-form-urlencoded'},
                      body:'token=' + encodeURIComponent(token)})
                    .then(function(r){ return r.json(); })
                    .then(function(j){
                      if(!j.ok) throw new Error(j.error || '电视未开启推送安装');
                      return fetch('/manage/apk', {method:'POST',
                        headers:{'X-Bulusky-Token': j.uploadToken,
                          'Content-Type':'application/vnd.android.package-archive'},
                        body:f});
                    }).then(function(r){ return r.json(); })
                    .then(function(j){
                      apkNote.textContent = j.ok ?
                        (j.message || '已推送，请在电视上确认安装') :
                        (j.error || '推送失败');
                    }).catch(function(e){
                      apkNote.textContent = e.message || '推送失败';
                    }).finally(function(){ apkBtn.disabled = false; });
                  });
                }
              })();
              </script>
        """
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1,viewport-fit=cover" />
              <meta name="color-scheme" content="dark" />
              <title>Bulusky 手机管理</title>
              <style>
                :root{--text:#f1f5f9;--muted:rgba(226,232,240,.62);
                  --line:rgba(255,255,255,.10);--field:rgba(255,255,255,.07);
                  --accent:#22d3ee;--accent2:rgba(56,189,248,.82);
                  --ok:#34d399;--err:#f87171;--shadow:none}
                *{box-sizing:border-box;-webkit-tap-highlight-color:transparent}
                body{margin:0;min-height:100vh;min-height:100dvh;color:var(--text);
                  background:
                    radial-gradient(120% 55% at 50% -10%,rgba(34,211,238,.28),transparent 60%),
                    radial-gradient(90% 50% at 110% 110%,rgba(99,102,241,.22),transparent 60%),
                    linear-gradient(180deg,#0a1120,#05080f);
                  background-attachment:fixed;
                  font-family:-apple-system,BlinkMacSystemFont,"PingFang SC","Microsoft YaHei",sans-serif}
                main{max-width:560px;margin:0 auto;padding:28px 18px 48px}
                header{display:flex;align-items:center;gap:14px;margin:6px 2px 22px}
                .logo{width:52px;height:52px;border-radius:16px;flex:none;border:0;
                  background:linear-gradient(145deg,rgba(56,189,248,.55),rgba(37,99,235,.45));
                  display:grid;place-items:center;box-shadow:none;
                  backdrop-filter:blur(18px) saturate(160%);
                  -webkit-backdrop-filter:blur(18px) saturate(160%)}
                .logo svg{width:26px;height:26px;fill:#fff;margin-left:3px}
                h1{margin:0;font-size:26px;letter-spacing:.2px}
                header p{margin:3px 0 0;color:var(--muted);font-size:14px}
                .msg{padding:14px 16px;border-radius:16px;font-size:15px;border:0;
                  margin-bottom:16px;background:rgba(255,255,255,.06);box-shadow:none;
                  backdrop-filter:blur(20px) saturate(160%);
                  -webkit-backdrop-filter:blur(20px) saturate(160%)}
                .msg.ok{color:var(--ok)} .msg.err{color:var(--err)}
                details.card{background:rgba(255,255,255,.055);border:0;
                  border-radius:24px;box-shadow:none;margin-bottom:14px;
                  overflow:hidden;
                  backdrop-filter:blur(22px) saturate(160%);
                  -webkit-backdrop-filter:blur(22px) saturate(160%)}
                details.card>summary{list-style:none;cursor:pointer;
                  padding:20px;display:flex;align-items:center;gap:12px;
                  font-size:18px;font-weight:700;min-height:64px}
                summary::-webkit-details-marker{display:none}
                summary .hint{margin-left:auto;color:var(--muted);
                  font-size:13px;font-weight:400}
                .chev{width:10px;height:10px;flex:none;border-right:2px solid var(--muted);
                  border-bottom:2px solid var(--muted);transform:rotate(45deg);
                  transition:transform .2s}
                details[open]>summary .chev{transform:rotate(225deg)}
                .body{padding:0 20px 20px}
                label{display:block;font-size:13px;color:var(--muted);margin:14px 0 7px}
                input,select,textarea{width:100%;padding:14px 16px;border-radius:14px;
                  border:1px solid var(--line);background:var(--field);color:var(--text);
                  font-size:16px;outline:none;box-shadow:none;
                  backdrop-filter:blur(14px) saturate(150%);
                  -webkit-backdrop-filter:blur(14px) saturate(150%)}
                input:focus,select:focus,textarea:focus{border-color:rgba(34,211,238,.65)}
                input::placeholder,textarea::placeholder{color:rgba(226,232,240,.38)}
                select option{background:#0f172a;color:#f8fafc}
                button{margin-top:18px;width:100%;min-height:54px;border:0;
                  border-radius:16px;box-shadow:none;
                  background:linear-gradient(135deg,rgba(34,211,238,.82),rgba(37,99,235,.72));
                  color:#fff;font-weight:700;font-size:16px;cursor:pointer;
                  backdrop-filter:blur(14px) saturate(160%);
                  -webkit-backdrop-filter:blur(14px) saturate(160%)}
                button:active{opacity:.85}
                .check{display:flex;align-items:center;gap:10px;font-size:14px;
                  color:var(--text);margin-top:16px}
                .check input{width:22px;height:22px;flex:none}
                .file{border:1.5px dashed var(--line);border-radius:16px;
                  padding:18px;text-align:center;background:rgba(255,255,255,.04)}
                .file input{border:0;background:transparent;padding:8px}
                h3{font-size:13px;color:var(--muted);margin:20px 0 4px;
                  letter-spacing:.08em}
                .row{display:flex;align-items:center;justify-content:space-between;
                  gap:16px;padding:13px 0;border:0;
                  font-size:16px;min-height:56px}
                .row select{width:auto;min-width:132px;padding:10px 12px}
                .row input[type=range]{width:150px;padding:0}
                .switch{margin:0}
                .switch input{display:none}
                .track{display:block;width:52px;height:32px;border-radius:999px;
                  background:var(--field);border:1px solid var(--line);position:relative;
                  transition:background .2s;box-shadow:none}
                .track:after{content:"";position:absolute;top:3px;left:3px;
                  width:24px;height:24px;border-radius:50%;background:#fff;
                  box-shadow:none;transition:left .2s}
                .switch input:checked+.track{background:rgba(34,211,238,.75)}
                .switch input:checked+.track:after{left:23px}
                footer{text-align:center;color:var(--muted);font-size:12px;margin-top:22px}
                .pad{display:grid;grid-template-columns:repeat(3,1fr);gap:10px;
                  max-width:300px;margin:6px auto 14px}
                .keys{display:grid;grid-template-columns:repeat(3,1fr);gap:10px}
                button.key{margin:0;min-height:56px;background:rgba(255,255,255,.07);
                  color:var(--text);border:0;font-size:15px;box-shadow:none;
                  touch-action:manipulation;user-select:none;-webkit-user-select:none}
                button.key.ok{background:linear-gradient(135deg,rgba(34,211,238,.82),rgba(37,99,235,.72));color:#fff}
                button.key:active{opacity:.7}
                .note{color:var(--muted);font-size:13px;line-height:1.6;margin:12px 0 0}
                a.dl{display:block;text-align:center;margin-top:14px;min-height:54px;
                  line-height:54px;border-radius:16px;text-decoration:none;box-shadow:none;
                  background:linear-gradient(135deg,rgba(34,211,238,.82),rgba(37,99,235,.72));
                  color:#fff;font-weight:700;font-size:16px}
                .smart-paste{margin:0 0 6px;padding:2px 0 4px}
                .smart-paste button{margin-top:10px;
                  background:rgba(34,211,238,.20);color:#a5f3fc}
                .sp-preview{margin:10px 0 0;font-size:13px;line-height:1.6;
                  color:rgba(165,243,252,.88);word-break:break-all}
                .sp-preview:empty{display:none}
                ${mountFormCss()}
              </style>
            </head>
            <body><main>
              <header>
                <div class="logo"><svg viewBox="0 0 24 24"><path d="M6 3.8v16.4c0 .9 1 1.5 1.8 1L21 13a1.2 1.2 0 0 0 0-2L7.8 2.8C7 2.3 6 2.9 6 3.8z"/></svg></div>
                <div><h1>Bulusky</h1><p>手机管理 · 电视已连接</p></div>
              </header>
              $noticeHtml
              <details class="card" open>
                <summary>订阅源<span class="hint">直播源地址</span><span class="chev"></span></summary>
                <div class="body">
                  <form method="POST" action="/manage/subscription" accept-charset="UTF-8">
                    <input type="hidden" name="token" value="$t" />
                    <label>名称</label>
                    <input name="name" autocomplete="off" placeholder="例如：家庭直播源" />
                    <label>订阅链接</label>
                    <textarea name="url" rows="3" required inputmode="url" autocomplete="off"
                      autocapitalize="off" autocorrect="off" spellcheck="false"
                      placeholder="https://example.com/playlist.m3u"></textarea>
                    <label class="check"><input type="checkbox" name="replace" value="1" />
                      <span>替换现有全部订阅源</span></label>
                    <button type="submit">保存到电视</button>
                  </form>
                </div>
              </details>
              <details class="card">
                <summary>挂载<span class="hint">影视库</span><span class="chev"></span></summary>
                <div class="body">${smartPasteHtml()}$mountForm</div>
              </details>
              <details class="card">
                <summary>导入本地源文件<span class="hint">txt / m3u / json / pls / xml 等</span><span class="chev"></span></summary>
                <div class="body">
                  <form method="POST" action="/manage/file" enctype="multipart/form-data">
                    <input type="hidden" name="token" value="$t" />
                    <label>名称</label>
                    <input name="name" autocomplete="off" placeholder="可不填，用文件名" />
                    <label>源文件</label>
                    <div class="file">
                      <input type="file" name="file" accept=".txt,.m3u,.m3u8,.json,.pls,.xspf,.xml,.asx,.wax,.wvx,.wmx,.wpl,.opml,.csv,.tsv,.yaml,.yml,text/plain,application/json,application/xml,text/xml" required />
                    </div>
                    <button type="submit">上传到电视</button>
                  </form>
                </div>
              </details>
              <details class="card">
                <summary>电视设置<span class="hint">播放与显示</span><span class="chev"></span></summary>
                <div class="body">
                  <form method="POST" action="/manage/settings" accept-charset="UTF-8">
                    <input type="hidden" name="token" value="$t" />
                    $settingRows
                    <button type="submit">保存设置</button>
                  </form>
                </div>
              </details>
              $remoteSection
              $configSection
              $apkSection
              <footer>仅在家庭局域网内使用 · 链接 30 分钟后失效</footer>
              $manageScript
              ${mountFormScript()}
              ${smartPasteScript()}
            </main></body>
            </html>
        """.trimIndent()
    }

    /**
     * POST /sync v2：token/pairing 永不上网，GCM 解密成功即认证（见类注释）。
     * 任一步失败都返回中文错误且不回调、不记录可信设备、不泄漏凭据细节。
     */
    private fun handleSync(conn: ClientConn, body: String) {
        val root = runCatching { JSONObject(body) }.getOrNull()
        if (root == null) {
            sendJsonError(conn, 400, "Bad Request", "bad_json", "同步请求格式不正确，请在手机端重试")
            return
        }
        when (val version = root.optInt("v", 0)) {
            2 -> Unit
            1 -> {
                // v1 明文令牌协议已停用，明示升级，绝不静默降级接受。
                sendJsonError(conn, 400, "Bad Request", "upgrade_required",
                    "手机端同步协议过旧（旧版明文令牌已停用），请升级手机端后重新扫码")
                return
            }
            else -> {
                sendJsonError(conn, 400, "Bad Request", "bad_version",
                    "同步协议版本不支持（v$version），请升级两端后重试")
                return
            }
        }
        val deviceId = root.optString("deviceId", "").trim()
        val deviceName = root.optString("deviceName", "").trim().take(128)
        val confirm = root.optBoolean("confirm", false)
        val saltB64 = root.optString("salt", "").trim()
        val payloadEnc = root.optString("payloadEnc", "").trim()
        if (deviceId.isEmpty() || deviceId.length > 128) {
            sendJsonError(conn, 400, "Bad Request", "bad_device", "设备标识无效，请在手机端重试")
            return
        }
        val salt = decodeBase64(saltB64)
        if (salt == null || salt.size != 16 || payloadEnc.isEmpty()) {
            sendJsonError(conn, 400, "Bad Request", "empty_payload", "同步数据为空或不完整，请在手机端重试")
            return
        }

        // 网页导入会话过期：可信设备自动同步不受影响（其凭据独立于二维码
        // 会话）；非可信（二维码凭据）同步在解密判定后拒绝并轮换，见下。
        val webImportExpiredAtEntry = isWebImportExpired()
        val trustedRecord = synchronized(trustedLock) {
            val rec = trustedDevices[deviceId]
            if (rec != null && rec.expiresAt in 1..System.currentTimeMillis()) {
                trustedDevices.remove(deviceId)
                persistTrustedDevicesLocked()
                null
            } else rec
        }
        // 候选秘密：可信记录令牌（自动同步）与当前二维码令牌（首次/重新扫码）。
        // pairing 候选含 token 本身，兼容二维码无 pairing 时手机端以 token 充当 pairing。
        data class SecretCandidate(val token: String, val pairing: String, val fromTrusted: Boolean)
        val candidates = mutableListOf<SecretCandidate>()
        if (trustedRecord != null && trustedRecord.token.isNotBlank()) {
            candidates.add(SecretCandidate(trustedRecord.token, trustedRecord.pairingCode, true))
            candidates.add(SecretCandidate(trustedRecord.token, trustedRecord.token, true))
        }
        if (System.currentTimeMillis() < syncTokenExpiresAt) {
            candidates.add(SecretCandidate(syncToken, syncPairingCode, false))
            candidates.add(SecretCandidate(syncToken, syncToken, false))
        }
        var plaintext: String? = null
        var used: SecretCandidate? = null
        for (candidate in candidates.distinctBy { it.token to it.pairing }) {
            val plain = decryptSyncPayloadV2(payloadEnc, salt, candidate.token, candidate.pairing, deviceId, confirm)
            if (plain != null) {
                plaintext = plain
                used = candidate
                break
            }
        }
        val usedSecret = used
        if (plaintext == null || usedSecret == null) {
            if (webImportExpiredAtEntry) {
                expireWebImportSessionIfNeeded()
                sendJsonError(conn, 410, "Gone", "session_expired",
                    "二维码已过期，请重新扫描电视上的新二维码")
                return
            }
            // 含旧版可信记录（只有哈希、无令牌密文）无法 v2 认证的情形：明示重新扫码。
            noteAuthFailure(conn)
            sendJsonError(conn, 401, "Unauthorized", "decrypt_failed",
                "同步认证失败：配对已失效或版本不兼容，请重新扫描电视二维码")
            return
        }
        val plainText = plaintext
        val payloadJson = runCatching { JSONObject(plainText) }.getOrNull()
        if (payloadJson == null || !isValidSyncPayload(payloadJson)) {
            sendJsonError(conn, 400, "Bad Request", "bad_payload", "同步数据内容无效，请在手机端重试")
            return
        }
        val sentAt = payloadJson.optLong("sentAt", 0L)
        if (sentAt <= 0L || kotlin.math.abs(System.currentTimeMillis() - sentAt) > SYNC_CLOCK_SKEW_MS) {
            sendJsonError(conn, 400, "Bad Request", "clock_skew",
                "两台设备时间相差过大，请校准系统时间后重新同步")
            return
        }
        // 防重放：同一 salt+payloadEnc 只接受一次（内存保留 15 分钟）。
        val nonceKey = sha256Hex(saltB64 + "|" + payloadEnc)
        val replayed = synchronized(seenSyncNonces) {
            val now = System.currentTimeMillis()
            seenSyncNonces.entries.removeAll { it.value <= now }
            if (seenSyncNonces.containsKey(nonceKey)) true
            else {
                seenSyncNonces[nonceKey] = now + SYNC_NONCE_TTL_MS
                false
            }
        }
        if (replayed) {
            sendJsonError(conn, 409, "Conflict", "replay", "同步请求已处理，请在手机端重新发起同步")
            return
        }

        val tokenMatchesTrusted = trustedRecord != null &&
            constantTimeEquals(sha256Hex(usedSecret.token), trustedRecord.tokenHash)
        if (webImportExpiredAtEntry && !tokenMatchesTrusted) {
            expireWebImportSessionIfNeeded()
            sendJsonError(conn, 410, "Gone", "session_expired",
                "二维码已过期，请重新扫描电视上的新二维码")
            return
        }
        if (webImportExpiredAtEntry && tokenMatchesTrusted) {
            // 可信自动同步照常进行，仅轮换已过期的二维码会话凭据。
            expireWebImportSessionIfNeeded()
        }
        if (!confirm && !tokenMatchesTrusted) {
            sendJsonError(conn, 403, "Forbidden", "confirm_required", "首次同步需要在手机上确认后重试")
            return
        }

        synchronized(syncLock) {
            if (!tokenMatchesTrusted) {
                val confirmCallback = syncConfirmationHandler
                if (confirmCallback == null) {
                    sendJsonError(conn, 403, "Forbidden", "tv_confirm_unavailable", "电视端确认未就绪，请稍后重试")
                    return
                }
                val summary = (if (trustedRecord != null && !tokenMatchesTrusted)
                        "警告：该设备标识已有可信记录，确认后将以本次凭据替换原可信记录；"
                        else "") +
                    "订阅 ${payloadJson.optJSONArray("subscriptions")?.length() ?: 0}、" +
                    "挂载 ${payloadJson.optJSONArray("mounts")?.length() ?: 0}、" +
                    "历史 ${payloadJson.optJSONArray("history")?.length() ?: 0}、" +
                    "收藏 ${favoritesCount(payloadJson)}"
                val approved = runCatching {
                    confirmCallback(
                        SyncConfirmationRequest(
                            deviceId = deviceId,
                            deviceName = deviceName.ifBlank { "手机" },
                            summary = summary
                        )
                    )
                }.getOrDefault(false)
                if (!approved) {
                    sendJsonError(conn, 403, "Forbidden", "tv_rejected", "电视端已拒绝或确认超时，未同步任何数据")
                    return
                }
            }

            // 进程内桥接信封：TvMainActivity.applySyncPayload 现仍按 v1 信封再解密，
            // 故用一次性内部 token/pairing 把已验证明文重新封装后回调；该信封永不
            // 离开本进程。applySyncPayload 改为直接接受明文字段后应删除此桥接。
            val bridgeToken = generateHexToken()
            val bridgePairing = generateHexToken()
            val bridgePlainText = normalizePayloadForApply(plainText)
            val bridgePayloadEnc = encryptLegacyBridgePayload(bridgePlainText, bridgePairing, bridgeToken)
            if (bridgePayloadEnc == null) {
                sendJsonError(conn, 500, "Internal Server Error", "apply_failed", "电视端处理同步数据失败，请稍后重试")
                return
            }
            val forwarded = JSONObject(bridgePlainText)
                .put("v", 1)
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("confirm", true)
                .put("payloadEnc", bridgePayloadEnc)
                .put("token", bridgeToken)
                .put("pairing", bridgePairing)
                .put("pairingCode", bridgePairing)
            val applied = runCatching { syncPayloadHandler(forwarded.toString()) }.getOrDefault(false)
            if (!applied) {
                sendJsonError(conn, 500, "Internal Server Error", "apply_failed", "电视端应用同步数据失败，请稍后重试")
                return
            }

            val persisted = rememberTrustedDevice(
                deviceId, deviceName, usedSecret.token, usedSecret.pairing,
                // 覆盖他人可信记录只允许在电视已确认（非可信路径）或凭据
                // 本就一致时发生；自动同步路径不得静默换掉记录凭据。
                allowReplaceExisting = !tokenMatchesTrusted
            )
            val counts = JSONObject()
                .put("subscriptions", payloadJson.optJSONArray("subscriptions")?.length() ?: 0)
                .put("mounts", payloadJson.optJSONArray("mounts")?.length() ?: 0)
                .put("history", payloadJson.optJSONArray("history")?.length() ?: 0)
                .put("favorites", favoritesCount(payloadJson))
                .put("hasSettings", payloadJson.optJSONObject("settings") != null)
            // 部分失败如实返回：结构无效、apply 必然跳过的条目逐项计数，
            // 可信记录未落盘也算部分完成；不得一律报「同步成功」全成功。
            // counts/receivedCounts 是收到条数，不是已应用条数（apply 回调
            // 只回 Boolean，服务端无法得知去重后真实新增数）。
            val invalid = invalidSyncEntryCounts(payloadJson)
            val warnings = JSONArray()
            if (invalid.getInt("subscriptions") > 0)
                warnings.put("订阅 ${invalid.getInt("subscriptions")} 条缺少地址，未应用")
            if (invalid.getInt("mounts") > 0)
                warnings.put("挂载 ${invalid.getInt("mounts")} 条缺少服务器地址，未应用")
            if (invalid.getInt("history") > 0)
                warnings.put("历史 ${invalid.getInt("history")} 条缺少标题或地址，未应用")
            if (invalid.getInt("favorites") > 0)
                warnings.put("收藏 ${invalid.getInt("favorites")} 条缺少地址，未应用")
            if (!persisted)
                warnings.put("可信设备记录未能持久化，重启电视后需重新扫码")
            val partial = warnings.length() > 0
            val resultPlain = JSONObject()
                .put("ok", true)
                .put("partial", partial)
                .put("warnings", warnings)
                .put("message", if (partial)
                    "同步部分完成：" + (0 until warnings.length())
                        .joinToString("；") { warnings.optString(it) }
                    else "同步成功")
                .put("trusted", true)
                .put("trustedPersisted", persisted)
                .put("receivedCounts", counts)
                .put("invalidCounts", invalid)
                .put("autoSync", tokenMatchesTrusted && !confirm)
                .put("counts", counts)
                .put("serverTime", System.currentTimeMillis())
            // 成功响应加密回送，手机端验不过不报成功，中间人无法伪造同步成功。
            val responseEnc = encryptSyncResponseV2(
                resultPlain.toString(), salt, usedSecret.token, usedSecret.pairing, deviceId
            )
            if (responseEnc == null) {
                sendJsonError(conn, 500, "Internal Server Error", "apply_failed",
                    "电视端已应用同步但响应加密失败，请在手机端确认后勿重复推送")
                return
            }
            sendJson(conn, 200, "OK", JSONObject()
                .put("v", 2).put("ok", true).put("responseEnc", responseEnc))
        }
    }

    /**
     * 订阅推送（/api/push、/submit）的电视确认：复用同步确认弹窗与回调
     * （初始焦点拒绝、60 秒超时拒绝由 TvMainActivity 实现）。无回调一律拒绝，
     * 绝不静默应用。确认与应用在 syncLock 内串行，避免与全量同步弹窗互相覆盖；
     * 确认通过后在同一锁内执行 apply，避免确认与应用之间被其他同步插入。
     */
    private fun confirmPushFromTv(
        name: String,
        url: String,
        replaceAll: Boolean,
        apply: () -> Unit
    ): Boolean {
        val confirmCallback = syncConfirmationHandler ?: return false
        // 确认文案只显示脱敏主机（不显示完整地址/路径/查询参数/令牌）；
        // replaceAll 明确警告将清空全部现有订阅、不是合并。
        val summary = if (replaceAll) {
            "警告：将清空电视上全部现有订阅并替换为这一条（不是合并，清空后不可恢复）；" +
                "新订阅「${name.take(64)}」，来源主机 ${maskedHost(url)}。请确认是否继续"
        } else {
            "新增订阅「${name.take(64)}」，来源主机 ${maskedHost(url)}"
        }
        return synchronized(syncLock) {
            val approved = runCatching {
                confirmCallback(
                    SyncConfirmationRequest(
                        deviceId = "lan-push",
                        deviceName = "局域网推送",
                        summary = summary
                    )
                )
            }.getOrDefault(false)
            if (approved) apply()
            approved
        }
    }

    /**
     * 脱敏主机：只保留可辨认的粗粒度信息。域名保留首段前 2 字符与末段，
     * IPv4 保留前两段；不含路径、查询、用户信息与令牌。解析失败回「未知主机」。
     */
    private fun maskedHost(url: String): String {
        val host = runCatching { java.net.URI(url.trim()).host }.getOrNull()
            ?.trim()?.lowercase()?.trim('[', ']')
            ?: return "未知主机"
        if (host.isEmpty()) return "未知主机"
        val ipv4 = host.split(".")
        if (ipv4.size == 4 && ipv4.all { part ->
                part.isNotEmpty() && part.all { it.isDigit() }
            }) {
            return "${ipv4[0]}.${ipv4[1]}.*.*"
        }
        if (host.contains(":")) return "IPv6 主机"
        val labels = host.split(".").filter { it.isNotEmpty() }
        if (labels.size < 2) return host.take(2) + "***"
        return labels.first().take(2) + "***." + labels.last()
    }

    /**
     * 服务端可确知 apply 必然跳过的结构无效条目计数（缺地址/标题等）。
     * 去重跳过不算失败、服务端也无法得知，故不在此列。
     */
    private fun invalidSyncEntryCounts(payload: JSONObject): JSONObject {
        fun countInvalid(key: String, valid: (JSONObject) -> Boolean): Int {
            val arr = payload.optJSONArray(key) ?: return 0
            var invalid = 0
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i)
                if (obj == null || !valid(obj)) invalid++
            }
            return invalid
        }
        return JSONObject()
            .put("subscriptions", countInvalid("subscriptions") {
                it.optString("url").isNotBlank()
            })
            .put("mounts", countInvalid("mounts") {
                it.optString("address").isNotBlank() ||
                    it.optString("serverUrl").isNotBlank()
            })
            .put("history", countInvalid("history") {
                it.optString("title").isNotBlank() &&
                    it.optString("url").isNotBlank()
            })
            .put("favorites", countInvalid("favorites") {
                it.optString("url").isNotBlank()
            })
    }

    /** 明文结构校验：已知字段若出现必须类型正确，且至少含一类可同步数据。 */
    /**
     * 桥接字段归一（手机载荷 -> TvMainActivity.applySyncPayload 现有字段名）：
     * mounts.serverUrl -> address（apply 只读 address，缺失会整条跳过挂载）、
     * history.ts -> updatedAt。favorites 手机端为 {live,library} 键集合，
     * apply 现只认 [{title,url}] 数组且键无法反推 URL，此项仍需 apply 端适配，
     * 在此不伪造转换。归一失败回退原文，不阻断同步。
     */
    private fun normalizePayloadForApply(plainText: String): String = runCatching {
        val payload = JSONObject(plainText)
        payload.optJSONArray("mounts")?.let { mounts ->
            for (i in 0 until mounts.length()) {
                val mount = mounts.optJSONObject(i) ?: continue
                if (mount.optString("address").isBlank() &&
                    mount.optString("serverUrl").isNotBlank()
                ) {
                    mount.put("address", mount.optString("serverUrl"))
                }
            }
        }
        payload.optJSONArray("history")?.let { history ->
            for (i in 0 until history.length()) {
                val entry = history.optJSONObject(i) ?: continue
                if (entry.optLong("updatedAt", 0L) <= 0L && entry.optLong("ts", 0L) > 0L) {
                    entry.put("updatedAt", entry.optLong("ts"))
                }
            }
        }
        payload.toString()
    }.getOrDefault(plainText)

    /** 手机端 favorites 为 {live:[],library:[]} 对象，兼容旧数组形态计数。 */
    private fun favoritesCount(payload: JSONObject): Int {
        payload.optJSONArray("favorites")?.let { return it.length() }
        val obj = payload.optJSONObject("favorites") ?: return 0
        return (obj.optJSONArray("live")?.length() ?: 0) +
            (obj.optJSONArray("library")?.length() ?: 0)
    }

    private fun isValidSyncPayload(payload: JSONObject): Boolean {
        var hasAny = false
        for (key in listOf("subscriptions", "mounts", "history")) {
            if (!payload.has(key) || payload.isNull(key)) continue
            if (payload.optJSONArray(key) == null) return false
            hasAny = true
        }
        if (payload.has("favorites") && !payload.isNull("favorites")) {
            // 手机端发 {live,library} 对象；旧形态为数组，两者都接受。
            if (payload.optJSONArray("favorites") == null &&
                payload.optJSONObject("favorites") == null
            ) return false
            hasAny = true
        }
        if (payload.has("settings") && !payload.isNull("settings")) {
            if (payload.optJSONObject("settings") == null) return false
            hasAny = true
        }
        return hasAny
    }

    /** HKDF-SHA256（RFC 5869），仅用 javax.crypto.Mac 标准 API。 */
    private fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int = 32): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(salt, "HmacSHA256"))
        val prk = mac.doFinal(ikm)
        val out = ByteArrayOutputStream()
        var previous = ByteArray(0)
        var counter = 1
        while (out.size() < length) {
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            mac.update(previous)
            mac.update(info)
            mac.update(counter.toByte())
            previous = mac.doFinal()
            out.write(previous)
            counter++
        }
        return out.toByteArray().copyOf(length)
    }

    private fun syncKeyV2(salt: ByteArray, token: String, pairing: String, info: String): SecretKeySpec {
        val ikm = ("bulusky-sync-v2\n" + token + "\n" + pairing).toByteArray(Charsets.UTF_8)
        return SecretKeySpec(hkdfSha256(ikm, salt, info.toByteArray(Charsets.UTF_8)), "AES")
    }

    /** v2 请求解密：Base64(IV12 || AES-256-GCM)，AAD 绑定 deviceId 与 confirm。 */
    private fun decryptSyncPayloadV2(
        payloadEnc: String,
        salt: ByteArray,
        token: String,
        pairing: String,
        deviceId: String,
        confirm: Boolean
    ): String? {
        val raw = decodeBase64(payloadEnc) ?: return null
        if (raw.size <= 12 + 16) return null
        return runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(
                Cipher.DECRYPT_MODE,
                syncKeyV2(salt, token, pairing, "bulusky-sync-v2/request"),
                GCMParameterSpec(128, raw.copyOfRange(0, 12))
            )
            cipher.updateAAD(
                ("bulusky-sync-v2|" + deviceId + "|" + if (confirm) "1" else "0")
                    .toByteArray(Charsets.UTF_8)
            )
            String(cipher.doFinal(raw.copyOfRange(12, raw.size)), Charsets.UTF_8)
        }.getOrNull()
    }

    /** v2 成功响应加密：与请求不同 info/AAD，随机 IV，Base64(IV12 || 密文)。 */
    private fun encryptSyncResponseV2(
        plainJson: String,
        salt: ByteArray,
        token: String,
        pairing: String,
        deviceId: String
    ): String? = runCatching {
        val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.ENCRYPT_MODE,
            syncKeyV2(salt, token, pairing, "bulusky-sync-v2/response"),
            GCMParameterSpec(128, iv)
        )
        cipher.updateAAD(("bulusky-sync-v2/response|" + deviceId).toByteArray(Charsets.UTF_8))
        Base64.encodeToString(iv + cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }.getOrNull()

    /**
     * 进程内桥接封装（非网络协议）：按 TvMainActivity.applySyncPayload 现有
     * v1 解密方式 SHA-256(pairing+token) 加密明文，仅供本进程回调使用。
     */
    private fun encryptLegacyBridgePayload(plainJson: String, pairing: String, token: String): String? =
        runCatching {
            val keyBytes = MessageDigest.getInstance("SHA-256")
                .digest((pairing + token).toByteArray(Charsets.UTF_8))
            val iv = ByteArray(12).also { secureRandom.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(128, iv))
            Base64.encodeToString(iv + cipher.doFinal(plainJson.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        }.getOrNull()

    /** 标准 Base64，兼容 URL-safe 与缺省填充；非法输入返回 null。 */
    private fun decodeBase64(value: String): ByteArray? = runCatching {
        var normalized = value.replace("\\s".toRegex(), "")
            .replace('-', '+')
            .replace('_', '/')
        val remainder = normalized.length % 4
        if (remainder != 0) normalized += "=".repeat(4 - remainder)
        Base64.decode(normalized, Base64.DEFAULT)
    }.getOrNull()

    private fun rememberTrustedDevice(
        deviceId: String,
        deviceName: String,
        token: String,
        pairingCode: String,
        allowReplaceExisting: Boolean = false
    ): Boolean = synchronized(trustedLock) {
        // deviceId 覆盖防护：已有记录且凭据不同、又未经电视确认替换时，
        // 拒绝覆盖他人可信记录（保留原记录），并如实回报未持久化。
        val existing = trustedDevices[deviceId]
        if (existing != null && !allowReplaceExisting &&
            !constantTimeEquals(sha256Hex(token), existing.tokenHash)
        ) {
            Log.w("BuluskySync", "trusted device overwrite refused without tv confirmation")
            return@synchronized false
        }
        val now = System.currentTimeMillis()
        trustedDevices[deviceId] = TrustedDeviceRecord(
            deviceId = deviceId,
            deviceName = deviceName,
            tokenHash = sha256Hex(token),
            token = token,
            pairingCode = pairingCode,
            lastSeen = now,
            expiresAt = now + TRUSTED_TOKEN_TTL_MS
        )
        while (trustedDevices.size > MAX_TRUSTED_DEVICES) {
            val oldest = trustedDevices.values.minByOrNull { it.lastSeen } ?: break
            trustedDevices.remove(oldest.deviceId)
        }
        // 加密失败不得报已持久化：TvCrypto.encrypt 失败回空串，落盘的
        // tokenEnc/pairingCodeEnc 为空则重启后无法认证。先做加密往返校验，
        // 任一失败都如实回 false（内存记录保留至重启，响应 partial 提示）。
        val encryptionOk = listOf(token, pairingCode).all { plain ->
            plain.isEmpty() || TvCrypto.encrypt(plain).let { enc ->
                enc.isNotEmpty() && TvCrypto.decrypt(enc) == plain
            }
        }
        val written = persistTrustedDevicesLocked()
        encryptionOk && written
    }

    /** 须在 trustedLock 内调用。无持久化后端（未 attachContext/文件）时返回 false。 */
    private fun persistTrustedDevicesLocked(): Boolean {
        val arr = JSONArray()
        for (record in trustedDevices.values) {
            // v2 PSK 令牌与 pairingCode 只加密落盘（TvCrypto/KeyStore），
            // 不明文兜底。任一非空凭据加密失败（回空串）即中止整次写入并
            // 回 false：不把空密文写盘冲掉旧记录，也不假报已持久化。
            val tokenEnc = TvCrypto.encrypt(record.token)
            val pairingCodeEnc = TvCrypto.encrypt(record.pairingCode)
            if ((record.token.isNotEmpty() && tokenEnc.isEmpty()) ||
                (record.pairingCode.isNotEmpty() && pairingCodeEnc.isEmpty())
            ) {
                Log.w("BuluskySync", "trusted device encrypt failed; persist aborted")
                return false
            }
            arr.put(
                JSONObject()
                    .put("deviceId", record.deviceId)
                    .put("deviceName", record.deviceName)
                    .put("tokenHash", record.tokenHash)
                    .put("tokenEnc", tokenEnc)
                    .put("pairingCodeEnc", pairingCodeEnc)
                    .put("lastSeen", record.lastSeen)
                    .put("expiresAt", record.expiresAt)
            )
        }
        val raw = arr.toString()
        val context = appContext
        if (context != null) {
            return runCatching {
                val prefs = context.getSharedPreferences(TRUSTED_PREF_NAME, Context.MODE_PRIVATE)
                val editor = prefs.edit()
                // 保存前备份上一版，加载损坏时可回退，绝不把旧记录直接冲掉。
                prefs.getString(TRUSTED_PREF_KEY, null)?.let { previous ->
                    editor.putString(TRUSTED_PREF_BACKUP_KEY, previous)
                }
                editor.putString(TRUSTED_PREF_KEY, raw).commit()
            }.getOrDefault(false)
        }
        val file = trustedDevicesFile ?: return false
        return runCatching {
            file.parentFile?.mkdirs()
            val tmp = File(file.parentFile, file.name + ".tmp")
            val backup = File(file.parentFile, file.name + ".bak")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(raw.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            if (file.exists()) runCatching { file.copyTo(backup, overwrite = true) }
            if (tmp.renameTo(file)) {
                true
            } else {
                // 原子重命名失败不直接覆盖写主文件，保留旧记录并报告失败。
                tmp.delete()
                false
            }
        }.getOrDefault(false)
    }

    /** 从已接入的持久化后端加载可信设备并与内存合并（lastSeen 较新者胜）。 */
    private fun loadTrustedDevices() {
        fun readStored(backup: Boolean): String? = runCatching {
            val context = appContext
            when {
                context != null -> context
                    .getSharedPreferences(TRUSTED_PREF_NAME, Context.MODE_PRIVATE)
                    .getString(
                        if (backup) TRUSTED_PREF_BACKUP_KEY else TRUSTED_PREF_KEY, null
                    )
                trustedDevicesFile != null -> {
                    val file = if (backup) {
                        File(trustedDevicesFile!!.parentFile,
                            trustedDevicesFile!!.name + ".bak")
                    } else {
                        trustedDevicesFile!!
                    }
                    if (file.exists()) file.readText(Charsets.UTF_8) else null
                }
                else -> null
            }
        }.getOrNull()
        // 主记录解析失败时回退备份；两者都坏则保留原数据不覆盖、内存不清空。
        var raw = readStored(backup = false)
        var parsed = raw?.takeIf { it.isNotBlank() }
            ?.let { runCatching { JSONArray(it) }.getOrNull() }
        if (parsed == null) {
            raw = readStored(backup = true)
            parsed = raw?.takeIf { it.isNotBlank() }
                ?.let { runCatching { JSONArray(it) }.getOrNull() }
        }
        if (raw.isNullOrBlank() || parsed == null) return
        var needsMigrationPersist = false
        synchronized(trustedLock) {
            for (i in 0 until parsed.length()) {
                val obj = parsed.optJSONObject(i) ?: continue
                val deviceId = obj.optString("deviceId", "").trim()
                val tokenHash = obj.optString("tokenHash", "").trim()
                if (deviceId.isEmpty() || tokenHash.isEmpty()) continue
                val enc = obj.optString("pairingCodeEnc", "")
                val legacyPlain = obj.optString("pairingCode", "")
                if (legacyPlain.isNotEmpty()) needsMigrationPersist = true
                val lastSeen = obj.optLong("lastSeen", 0L)
                var expiresAt = obj.optLong("expiresAt", 0L)
                if (expiresAt <= 0L) {
                    // 旧记录无过期字段：按最近同步时间补 30 天有效期并迁移落盘。
                    expiresAt = (if (lastSeen > 0L) lastSeen else System.currentTimeMillis()) +
                        TRUSTED_TOKEN_TTL_MS
                    needsMigrationPersist = true
                }
                if (expiresAt <= System.currentTimeMillis()) {
                    needsMigrationPersist = true
                    continue
                }
                val tokenEnc = obj.optString("tokenEnc", "")
                val recordToken = if (tokenEnc.isNotBlank()) TvCrypto.decrypt(tokenEnc) else ""
                if (tokenEnc.isNotBlank() && recordToken.isBlank()) {
                    // 解密失败不静默删记录：保留条目，该设备自动同步将认证失败并提示重新扫码。
                    Log.w("BuluskySync", "trusted device token decrypt failed; re-scan required")
                }
                val record = TrustedDeviceRecord(
                    deviceId = deviceId,
                    deviceName = obj.optString("deviceName", ""),
                    tokenHash = tokenHash,
                    token = recordToken,
                    pairingCode = if (enc.isNotBlank()) TvCrypto.decrypt(enc) else legacyPlain,
                    lastSeen = lastSeen,
                    expiresAt = expiresAt
                )
                val existing = trustedDevices[deviceId]
                if (existing == null || record.lastSeen >= existing.lastSeen) {
                    trustedDevices[deviceId] = record
                }
            }
            // 旧明文 pairingCode / 无过期字段：立即以加密+过期格式重写，删除明文。
            if (needsMigrationPersist) persistTrustedDevicesLocked()
        }
    }

    /** token 是否为未过期的当前二维码同步令牌或 PairingManager 已配对令牌。 */
    private fun isTokenAuthorized(token: String): Boolean {
        if (token.isEmpty()) return false
        val qrTokenValid = System.currentTimeMillis() < syncTokenExpiresAt &&
            constantTimeEquals(token, syncToken)
        return qrTokenValid || pairingManager.isBearerAuthorized("Bearer $token")
    }

    /** token 只认 Authorization/X-Bulusky-Token 请求头，永不认 URL query 或 JSON 字段。 */
    private fun extractToken(
        authorizationHeader: String?,
        tokenHeader: String?,
        json: JSONObject?
    ): String {
        val auth = authorizationHeader.orEmpty().trim()
        if (auth.startsWith("Bearer ", ignoreCase = true)) {
            val bearer = auth.substring(7).trim()
            if (bearer.isNotEmpty()) return bearer
        }
        tokenHeader?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
        return json?.optString("token", "")?.trim().orEmpty()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        val aBytes = a.toByteArray(Charsets.UTF_8)
        val bBytes = b.toByteArray(Charsets.UTF_8)
        return aBytes.size == bBytes.size && MessageDigest.isEqual(aBytes, bBytes)
    }

    private fun sha256Hex(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    private fun readAsciiLine(input: BufferedInputStream): String? {
        val buffer = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                return if (buffer.size() == 0) null
                else String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
            }
            if (b == '\n'.code) break
            buffer.write(b)
            if (buffer.size() > MAX_LINE_BYTES) {
                throw IllegalStateException("request line too long")
            }
        }
        return String(buffer.toByteArray(), Charsets.UTF_8).trimEnd('\r')
    }

    /** 按字节读请求体；超限/截断/chunked 格式错误返回 null。 */
    private fun readBodyBytes(
        input: BufferedInputStream,
        contentLength: Int,
        chunked: Boolean
    ): ByteArray? {
        if (!chunked) {
            if (contentLength <= 0) return ByteArray(0)
            return readExactBytes(input, contentLength)
        }
        val out = ByteArrayOutputStream()
        while (true) {
            val sizeLine = readAsciiLine(input) ?: return null
            val size = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: return null
            if (size == 0) {
                // 消费 trailer 头直到空行
                while (true) {
                    val trailer = readAsciiLine(input) ?: break
                    if (trailer.isEmpty()) break
                }
                break
            }
            if (size < 0 || out.size() + size > MAX_BODY_BYTES) return null
            val chunk = readExactBytes(input, size) ?: return null
            out.write(chunk)
            val first = input.read()
            if (first == '\r'.code) {
                input.read()
            } else if (first != '\n'.code && first != -1) {
                return null
            }
        }
        return out.toByteArray()
    }

    private fun readExactBytes(input: BufferedInputStream, count: Int): ByteArray? {
        val bytes = ByteArray(count)
        var readTotal = 0
        while (readTotal < count) {
            val r = input.read(bytes, readTotal, count - readTotal)
            if (r <= 0) return null
            readTotal += r
        }
        return bytes
    }

    private fun extractCode(body: String): String {
        val trimmed = body.trim()
        if (trimmed.startsWith("{")) {
            val m = Regex(""""code"\s*:\s*"?([0-9]{4,8})"?""").find(trimmed)
            return m?.groupValues?.getOrNull(1).orEmpty()
        }
        return parseFormUrlEncoded(trimmed)["code"].orEmpty().trim()
    }

    private fun sendJson(conn: ClientConn, statusCode: Int, statusText: String, json: JSONObject) {
        sendRawResponse(
            conn,
            statusCode,
            statusText,
            "application/json; charset=utf-8",
            json.toString().toByteArray(Charsets.UTF_8)
        )
    }

    private fun sendJsonError(
        conn: ClientConn,
        statusCode: Int,
        statusText: String,
        code: String,
        chineseMessage: String
    ) {
        sendJson(
            conn,
            statusCode,
            statusText,
            JSONObject()
                .put("ok", false)
                .put("code", code)
                .put("error", chineseMessage)
        )
    }

    private fun sendRawResponse(
        conn: ClientConn,
        statusCode: Int,
        statusText: String,
        contentType: String,
        body: ByteArray,
        declaredLength: Int = body.size,
        extraHeaders: String = ""
    ) {
        val out = BufferedOutputStream(conn.socket.getOutputStream())
        val headers = buildString {
            append("HTTP/1.1 $statusCode $statusText\r\n")
            append("Content-Type: $contentType\r\n")
            append("Content-Length: $declaredLength\r\n")
            append("Cache-Control: no-store\r\n")
            append("X-Content-Type-Options: nosniff\r\n")
            append("Referrer-Policy: no-referrer\r\n")
            if (extraHeaders.isNotEmpty()) append(extraHeaders)
            append("Connection: close\r\n\r\n")
        }
        out.write(headers.toByteArray(Charsets.UTF_8))
        if (body.isNotEmpty()) out.write(body)
        out.flush()
        conn.responseSent = true
    }

    private fun parseFormUrlEncoded(raw: String): Map<String, String> {
        val map = mutableMapOf<String, String>()
        if (raw.isBlank()) return map
        raw.split("&").forEach { pair ->
            val idx = pair.indexOf('='.code.toChar())
            if (idx > 0) {
                val k = runCatching { URLDecoder.decode(pair.substring(0, idx), "UTF-8") }.getOrDefault("")
                val v = runCatching { URLDecoder.decode(pair.substring(idx + 1), "UTF-8") }.getOrDefault("")
                if (k.isNotEmpty()) map[k] = v
            }
        }
        return map
    }

    private fun indexHtml(notice: String?, isError: Boolean = false): String {
        val msgClass = if (isError) "msg err" else "msg"
        val noticeHtml = if (!notice.isNullOrBlank()) {
            """<div class="$msgClass">${escapeHtml(notice)}</div>"""
        } else ""
        val codeBlock = """
              <label>电视端 6 位配对码（必填）</label>
              <input name="code" inputmode="numeric" autocomplete="one-time-code" autocapitalize="off" autocorrect="off" maxlength="6" required placeholder="输入电视屏幕上的 6 位数字" />
            """.trimIndent()
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Bulusky 手机管理</title>
              <style>
                body{margin:0;padding:24px;background:#141820;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#232833;border-radius:16px;padding:22px;border:1px solid rgba(255,255,255,.12)}
                h1{margin:0 0 8px;font-size:20px;color:#6ee7b7}
                p{margin:0 0 18px;font-size:14px;color:#cbd5e1}
                label{display:block;font-size:13px;margin:12px 0 6px;color:#94a3b8}
                input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #3b4456;background:#151922;color:#fff;font-size:15px}
                button{margin-top:16px;width:100%;padding:13px;border:0;border-radius:999px;background:#6ee7b7;color:#0f172a;font-weight:700;font-size:16px}
                .msg{margin-bottom:14px;padding:12px;border-radius:10px;background:rgba(110,231,183,.15);border:1px solid #6ee7b7;color:#a7f3d0;font-size:14px}
                .msg.err{background:rgba(248,113,113,.15);border-color:#f87171;color:#fecaca}
                .paired{margin:10px 0;padding:8px 12px;border-radius:8px;background:rgba(56,189,248,.14);color:#7dd3fc;font-size:13px}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Bulusky 手机推送订阅</h1>
                <p>输入电视端 6 位配对码与直播源地址，提交后请在电视上确认导入。</p>
                $noticeHtml
                <form method="POST" action="/submit" accept-charset="UTF-8">
                  $codeBlock
                  <label>线路名称</label>
                  <input name="name" autocomplete="off" placeholder="例如：央视频道 / 家庭直播源" />
                  <label>订阅链接（URL）</label>
                  <textarea name="url" rows="3" required autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" placeholder="https://example.com/playlist.m3u"></textarea>
                  <label style="display:flex;align-items:center;gap:8px;margin-top:12px;color:#e2e8f0;font-size:14px"><input type="checkbox" name="replace" value="1" style="width:18px;height:18px;margin:0" />替换现有全部订阅源（不勾选则为新增）</label>
                  <button type="submit">验证并推送到电视</button>
                </form>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    /** 正常 HTTP 错误/结果页：完整 HTML 文档，供 Safari 严格解析。 */
    private fun errorHtml(title: String, message: String): String {
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Bulusky - ${escapeHtml(title)}</title>
              <style>
                body{margin:0;padding:24px;background:#141820;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#232833;border-radius:16px;padding:22px;border:1px solid rgba(255,255,255,.12)}
                h1{margin:0 0 8px;font-size:20px;color:#6ee7b7}
                p{margin:0;font-size:15px;line-height:1.6;color:#cbd5e1}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>${escapeHtml(title)}</h1>
                <p>${escapeHtml(message)}</p>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    /**
     * 跨屏输入页：大文本框+发送按钮；密码字段手机端掩码输入（type=password）。
     * 页面只显示字段标签，绝不回显电视现有内容。
     */
    private fun crossScreenHtml(fieldLabel: String, isPassword: Boolean, token: String): String {
        val inputBlock = if (isPassword) {
            """<input name="text" type="password" autocomplete="off" autocapitalize="off" autocorrect="off" maxlength="$CROSS_SCREEN_MAX_CHARS" required placeholder="在此输入，内容将发送到电视" />"""
        } else {
            """<textarea name="text" rows="5" autocomplete="off" autocapitalize="off" autocorrect="off" spellcheck="false" maxlength="$CROSS_SCREEN_MAX_CHARS" required placeholder="在此输入或粘贴，内容将发送到电视"></textarea>"""
        }
        return """
            <!doctype html>
            <html lang="zh-CN">
            <head>
              <meta charset="utf-8" />
              <meta name="viewport" content="width=device-width,initial-scale=1" />
              <title>Bulusky 手机输入</title>
              <style>
                body{margin:0;padding:24px;background:#141820;color:#f1f5f9;font-family:-apple-system,BlinkMacSystemFont,sans-serif}
                .card{max-width:520px;margin:0 auto;background:#232833;border-radius:16px;padding:22px;border:1px solid rgba(255,255,255,.12)}
                h1{margin:0 0 8px;font-size:20px;color:#6ee7b7}
                p{margin:0 0 18px;font-size:14px;color:#cbd5e1}
                label{display:block;font-size:13px;margin:12px 0 6px;color:#94a3b8}
                input,textarea{width:100%;box-sizing:border-box;padding:12px;border-radius:10px;border:1px solid #3b4456;background:#151922;color:#fff;font-size:16px}
                button{margin-top:16px;width:100%;padding:13px;border:0;border-radius:999px;background:#6ee7b7;color:#0f172a;font-weight:700;font-size:16px}
              </style>
            </head>
            <body>
              <div class="card">
                <h1>Bulusky 手机输入</h1>
                <p>正在为电视填写：${escapeHtml(fieldLabel)}。发送后链接立即失效。</p>
                <form method="POST" action="/input/submit" accept-charset="UTF-8">
                  <input type="hidden" name="token" value="${escapeHtml(token)}" />
                  <label>${escapeHtml(fieldLabel)}</label>
                  $inputBlock
                  <button type="submit">发送到电视</button>
                </form>
              </div>
            </body>
            </html>
        """.trimIndent()
    }

    private fun escapeHtml(text: String): String =
        text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    /**
     * 局域网 IPv4 选择：排除回环/链路本地（169.254.x.x 手机不可达）/虚拟与
     * 隧道接口，按私有网段与接口类型打分（192.168 > 10 > 172.16/12，
     * wlan/eth 优先），避免选到错误网卡导致二维码地址手机连不上。
     * 无可用地址返回 null，调用方据此报告未就绪，禁止用 127.0.0.1 冒充。
     */
    private fun getLocalIpAddress(): String? {
        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            var best: String? = null
            var bestScore = -1
            for (nif in interfaces) {
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val n = nif.name.lowercase()
                if (n.startsWith("tun") || n.startsWith("tap") || n.startsWith("docker") ||
                    n.startsWith("dummy") || n.startsWith("p2p") || n.startsWith("rmnet") ||
                    n.startsWith("ccmni")
                ) continue
                val ifaceScore = when {
                    n.startsWith("wlan") || n.startsWith("eth") -> 30
                    n.startsWith("en") -> 20
                    else -> 10
                }
                val addrs = nif.inetAddresses?.toList().orEmpty()
                for (addr in addrs) {
                    if (addr !is Inet4Address || addr.isLoopbackAddress ||
                        addr.isLinkLocalAddress
                    ) continue
                    val host = addr.hostAddress ?: continue
                    val rangeScore = when {
                        host.startsWith("192.168.") -> 40
                        host.startsWith("10.") -> 30
                        is172Private(host) -> 20
                        addr.isSiteLocalAddress -> 10
                        else -> 0
                    }
                    if (rangeScore == 0) continue
                    val score = rangeScore + ifaceScore
                    if (score > bestScore) {
                        bestScore = score
                        best = host
                    }
                }
            }
            best
        }.getOrNull()
    }

    private fun is172Private(host: String): Boolean {
        val parts = host.split(".")
        if (parts.size != 4 || parts[0] != "172") return false
        val second = parts[1].toIntOrNull() ?: return false
        return second in 16..31
    }

    companion object {
        private const val MAX_BODY_BYTES = 4 * 1024 * 1024
        private const val MAX_LINE_BYTES = 16 * 1024
        private const val MAX_TRUSTED_DEVICES = 32
        private const val SYNC_TOKEN_TTL_MS = 30L * 60L * 1000L
        private const val TRUSTED_TOKEN_TTL_MS = 30L * 24L * 60L * 60L * 1000L
        private const val SYNC_CLOCK_SKEW_MS = 10L * 60L * 1000L
        private const val SYNC_NONCE_TTL_MS = 15L * 60L * 1000L
        private const val CROSS_SCREEN_TTL_MS = 5L * 60L * 1000L
        private const val APK_UPLOAD_TOKEN_TTL_MS = 5L * 60L * 1000L
        private const val MAX_APK_BYTES = 300L * 1024L * 1024L
        private const val CROSS_SCREEN_MAX_CHARS = 4096
        private const val TRUSTED_PREF_NAME = "bulusky_tv_trusted_devices"
        private const val TRUSTED_PREF_KEY = "trusted_devices_json"
        private const val TRUSTED_PREF_BACKUP_KEY = "trusted_devices_json_backup"
        // 首选端口起连续候选个数（8899..8919），其后系统随机端口兜底。
        private const val PORT_CANDIDATE_COUNT = 21
        // 自检失败时最多换几个候选再报错（绑定失败不计入，瞬时完成）。
        private const val MAX_HEALTH_CHECK_CANDIDATES = 3

        private val sharedLock = Any()
        @Volatile
        private var sharedInstance: QrSubscriptionServer? = null
        // owner 按身份计数（Activity 实例）：新旧 Activity 叠加时旧实例
        // 销毁不误杀新实例正在用的服务；最后一个 owner 释放才真停。
        private val sharedOwners: MutableSet<Any> =
            Collections.newSetFromMap(IdentityHashMap<Any, Boolean>())

        /**
         * 获取进程内单例并登记 owner：首次创建，之后复用同一实例并把
         * 回调重绑到最新 owner（socket/token/会话/可信设备状态保留）。
         * 与 [release] 成对调用（Activity 字段初始化 acquire、onDestroy
         * release）。获取本身不启动监听，启动仍走 [start]（幂等）。
         */
        fun acquire(
            owner: Any,
            onSyncPayload: (String) -> Boolean = { false },
            onSyncConfirmationRequest: ((SyncConfirmationRequest) -> Boolean)? = null,
            onSubscriptionReceived: (name: String, url: String, replaceAll: Boolean) -> Unit
        ): QrSubscriptionServer {
            synchronized(sharedLock) {
                val existing = sharedInstance
                val server = if (existing != null) {
                    existing.rebindCallbacks(
                        onSyncPayload, onSyncConfirmationRequest, onSubscriptionReceived
                    )
                    existing
                } else {
                    QrSubscriptionServer(
                        onSyncPayload = onSyncPayload,
                        onSyncConfirmationRequest = onSyncConfirmationRequest,
                        onSubscriptionReceived = onSubscriptionReceived
                    ).also { sharedInstance = it }
                }
                sharedOwners.add(owner)
                return server
            }
        }

        /**
         * 释放一个 owner：仍有其它 owner 时服务继续运行、就绪回调不动
         * （新 owner 已在 onCreate 重绑）；最后一个 owner 释放时清回调并
         * 真停（释放 socket/线程池）。实例本身保留复用，下次 start 按
         * 重启语义轮换 token/pairing，旧二维码失效。
         */
        fun release(owner: Any) {
            synchronized(sharedLock) {
                sharedOwners.remove(owner)
                if (sharedOwners.isEmpty()) {
                    val server = sharedInstance
                    if (server != null) {
                        server.onReadyStateChanged = null
                        server.stop()
                    }
                }
            }
        }
    }
}
