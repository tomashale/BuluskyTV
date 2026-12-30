package com.bulusky.tv.mobile.ai

import android.content.Context
import com.bulusky.tv.mobile.MobileCrypto
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * AI 预设定版五预设（v21）：豆包/DeepSeek/ChatGPT/Gemini/Muse，
 * 均为 OpenAI 兼容 chat/completions，用户自填 Key 加密存本机。
 * 豆包（火山方舟）模型填推理接入点 ID 或模型名，预设不写死；
 * Claude 走 Anthropic 官方 OpenAI 兼容端点；Gemini 走官方兼容端点。
 * 旧预设（OpenAI/Ollama 本机/自定义）已存配置迁移不丢：见 load()。
 */
data class BuluskyAIPreset(
    val name: String,
    val baseUrl: String,
    val model: String,
    val needsKey: Boolean = true,
    val hint: String = ""
)

object BuluskyAIPresets {
    val all: List<BuluskyAIPreset> = listOf(
        BuluskyAIPreset(
            "豆包", "https://ark.cn-beijing.volces.com/api/v3", "",
            hint = "模型填火山方舟推理接入点 ID 或豆包模型名"
        ),
        BuluskyAIPreset(
            "DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"
        ),
        BuluskyAIPreset(
            "ChatGPT", "https://api.openai.com/v1", "gpt-4o-mini"
        ),
        BuluskyAIPreset(
            "Gemini",
            "https://generativelanguage.googleapis.com/v1beta/openai",
            "gemini-2.5-flash"
        ),
        BuluskyAIPreset(
            "Muse", "https://api.anthropic.com/v1", "claude-sonnet-4-5"
        )
    )

    /** 旧预设名迁移：OpenAI 改名 ChatGPT；其余旧名原样保留不丢配置。 */
    fun migratePresetName(stored: String): String = when (stored) {
        "OpenAI" -> "ChatGPT"
        else -> stored
    }

    fun isCurrentPreset(name: String): Boolean =
        all.any { it.name == name }
}

/**
 * 高级 AI 引擎配置：API Key 只以 Android KeyStore AES-GCM 密文存本机，
 * 旧版明文 apiKey 读取时迁移、下次保存清除明文键。
 */
data class BuluskyAIConfig(
    val enabled: Boolean = false,
    val preset: String = "ChatGPT",
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini"
) {
    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled)
            .putString("preset", preset)
            .putString("baseUrl", baseUrl)
            .putString("apiKeyEnc", MobileCrypto.encrypt(apiKey))
            .remove("apiKey") // 清除旧版明文 Key
            .putString("model", model)
            .apply()
    }

    companion object {
        private const val PREFS = "bulusky_ai_byok"
        fun load(context: Context): BuluskyAIConfig {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val encKey = MobileCrypto.decrypt(sp.getString("apiKeyEnc", "") ?: "")
            val legacyKey = sp.getString("apiKey", "") ?: ""
            return BuluskyAIConfig(
                enabled = sp.getBoolean("enabled", false),
                preset = BuluskyAIPresets.migratePresetName(
                    sp.getString("preset", "ChatGPT") ?: "ChatGPT"
                ),
                baseUrl = sp.getString("baseUrl", "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
                apiKey = encKey.ifBlank { legacyKey },
                model = sp.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
            )
        }
    }
}

object BuluskyAdvancedAIClient {

    /** 本机 Ollama 等免 Key 端点判定。 */
    private fun keyOptional(cfg: BuluskyAIConfig): Boolean {
        val url = cfg.baseUrl.lowercase()
        return url.contains("127.0.0.1") || url.contains("localhost") || url.contains(":11434")
    }

    /**
     * 真调用 chat/completions（须在 IO 线程）。返回 (回答, 错误说明)：
     * 成功时错误为空串；失败时回答为 null 且错误为可直接展示的中文原因。
     */
    fun chatResult(
        context: Context,
        prompt: String,
        system: String = "你是 Bulusky 影音助手，请简短精准回答。"
    ): Pair<String?, String> {
        val cfg = BuluskyAIConfig.load(context)
        if (!cfg.enabled) return null to "AI 未启用，请先在设置中开启"
        if (cfg.baseUrl.isBlank() || cfg.model.isBlank()) return null to "请先填写接口地址与模型名称"
        if (cfg.apiKey.isBlank() && !keyOptional(cfg)) return null to "请先填写 API Key"

        val endpoint = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (cfg.apiKey.isNotBlank()) {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            val payload = JSONObject().apply {
                put("model", cfg.model)
                put("temperature", 0.2)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", prompt))
                })
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val hint = when (code) {
                    401, 403 -> "API Key 无效或无权限"
                    404 -> "接口地址或模型不存在，请检查预设"
                    429 -> "请求过于频繁或额度不足"
                    else -> "服务响应异常"
                }
                return null to "$hint（HTTP $code）"
            }
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val content = JSONObject(body)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
                ?.takeIf { it.isNotBlank() }
            if (content == null) null to "AI 返回内容为空，请换个问法重试" else content to ""
        } catch (_: Exception) {
            null to "连接 AI 服务失败，请检查网络与接口地址"
        } finally {
            conn?.disconnect()
        }
    }

    fun chat(
        context: Context,
        prompt: String,
        system: String = "你是 Bulusky 影音助手，请简短精准回答。"
    ): String? = chatResult(context, prompt, system).first
}

/**
 * 3. 按需下载离线模型包管理器（不增加基础 APK 体积）
 */
data class BuluskyOfflineModelItem(
    val id: String,
    val name: String,
    val description: String,
    val sizeLabel: String,
    val downloadUrl: String,
    val fileName: String
)

object BuluskyOfflineModelManager {
    val catalog: List<BuluskyOfflineModelItem> = listOf(
        BuluskyOfflineModelItem(
            id = "whisper-tiny-q5",
            name = "离线字幕包（轻量版）",
            description = "Whisper Tiny 量化模型，适合老设备与电视盒子",
            sizeLabel = "~31 MB",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-tiny-q5_1.bin",
            fileName = "ggml-tiny-q5_1.bin"
        ),
        BuluskyOfflineModelItem(
            id = "whisper-base-q5",
            name = "离线字幕包（均衡版）",
            description = "Whisper Base 量化模型，识别准确率更高",
            sizeLabel = "~57 MB",
            downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin",
            fileName = "ggml-base-q5_1.bin"
        )
    )

    fun modelsDir(context: Context): File = File(context.filesDir, "bulusky_ai_models").apply { mkdirs() }

    fun localFile(context: Context, item: BuluskyOfflineModelItem): File = File(modelsDir(context), item.fileName)

    fun isDownloaded(context: Context, item: BuluskyOfflineModelItem): Boolean = localFile(context, item).exists()

    fun delete(context: Context, item: BuluskyOfflineModelItem): Boolean = localFile(context, item).delete()

    fun download(context: Context, item: BuluskyOfflineModelItem, onProgress: (Int) -> Unit = {}): File? {
        val dest = localFile(context, item)
        val tmp = File(dest.parentFile, dest.name + ".part")
        return try {
            val conn = (URL(item.downloadUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
            }
            val total = conn.contentLengthLong
            var read = 0L
            conn.inputStream.use { input ->
                tmp.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        read += n
                        if (total > 0) onProgress(((read * 100) / total).toInt().coerceIn(0, 100))
                    }
                }
            }
            if (dest.exists()) dest.delete()
            tmp.renameTo(dest)
            dest
        } catch (_: Throwable) {
            if (tmp.exists()) tmp.delete()
            null
        }
    }
}
