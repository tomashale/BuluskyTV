package com.bulusky.tv.tv.ai

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 2. 高级 AI 引擎配置（自带 Key / 自定义 Base URL，兼容 OpenAI / Gemini / DeepSeek / Ollama）
 */
data class BuluskyAIConfig(
    val enabled: Boolean = false,
    val baseUrl: String = "https://api.openai.com/v1",
    val apiKey: String = "",
    val model: String = "gpt-4o-mini",
    val preset: String = "ChatGPT"
) {
    fun save(context: Context) {
        // Key 只加密存本机（KeyStore AES-GCM），明文旧字段一并清除
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled)
            .putString("baseUrl", baseUrl)
            .putString("apiKeyEnc", com.bulusky.tv.tv.TvCrypto.encrypt(apiKey))
            .remove("apiKey")
            .putString("model", model)
            .putString("preset", preset)
            .apply()
    }

    companion object {
        private const val PREFS = "bulusky_ai_byok"
        fun load(context: Context): BuluskyAIConfig {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            var apiKey = com.bulusky.tv.tv.TvCrypto.decrypt(sp.getString("apiKeyEnc", "") ?: "")
            val legacyPlain = sp.getString("apiKey", "") ?: ""
            if (legacyPlain.isNotBlank()) {
                // 旧明文 Key 迁移：加密落盘后立即删除明文键，Key 永不回显/明文保存。
                if (apiKey.isBlank()) apiKey = legacyPlain
                sp.edit()
                    .putString("apiKeyEnc", com.bulusky.tv.tv.TvCrypto.encrypt(apiKey))
                    .remove("apiKey")
                    .apply()
            }
            return BuluskyAIConfig(
                enabled = sp.getBoolean("enabled", false),
                baseUrl = sp.getString("baseUrl", "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
                apiKey = apiKey,
                model = sp.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini",
                preset = sp.getString("preset", "ChatGPT") ?: "ChatGPT"
            )
        }
    }
}

/** AI 服务预设（OpenAI 兼容接口）：名称 -> (Base URL, 默认模型)。 */
object BuluskyAiPresets {
    val presets: List<Triple<String, String, String>> = listOf(
        Triple("豆包", "https://ark.cn-beijing.volces.com/api/v3", "doubao-seed-1-6-250615"),
        Triple("DeepSeek", "https://api.deepseek.com/v1", "deepseek-chat"),
        Triple("ChatGPT", "https://api.openai.com/v1", "gpt-4o-mini"),
        Triple("Gemini", "https://generativelanguage.googleapis.com/v1beta/openai", "gemini-2.5-flash"),
        Triple("Muse", "https://api.anthropic.com/v1", "claude-sonnet-4-5")
    )

    fun applyPreset(cfg: BuluskyAIConfig, presetName: String): BuluskyAIConfig {
        val hit = presets.firstOrNull { it.first == presetName } ?: return cfg
        return cfg.copy(preset = hit.first, baseUrl = hit.second, model = hit.third)
    }
}

/** AI 调用结果：成功带文本，失败带可展示的中文错误（不含 Key/请求头）。 */
data class BuluskyAiChatResult(val text: String?, val error: String?) {
    val isSuccess: Boolean get() = !text.isNullOrBlank()
}

object BuluskyAdvancedAIClient {
    /** 兼容旧签名；新入口请用 chatResult 以便把错误真显示给用户。阻塞调用，须在后台线程。 */
    fun chat(
        context: Context,
        prompt: String,
        system: String = "你是 Bulusky 影音助手，请简短精准回答。"
    ): String? = chatResult(context, prompt, system).text

    fun chatResult(
        context: Context,
        prompt: String,
        system: String = "你是 Bulusky 影音助手，请简短精准回答。"
    ): BuluskyAiChatResult {
        val cfg = BuluskyAIConfig.load(context)
        if (!cfg.enabled) return BuluskyAiChatResult(null, "AI 未开启：请先在设置里开启 AI 并保存 Key")
        if (cfg.apiKey.isBlank()) return BuluskyAiChatResult(null, "尚未保存 AI Key：请在设置里填入所选预设的 Key")
        if (prompt.isBlank()) return BuluskyAiChatResult(null, "没有可发送给 AI 的内容")
        // Muse 预设走 Anthropic 原生 Messages 协议；其余预设走 OpenAI 兼容协议
        // （Gemini 预设的 baseUrl 已是其 OpenAI 兼容端点）。
        val isClaude = cfg.preset.equals("Muse", ignoreCase = true) ||
            cfg.baseUrl.contains("anthropic.com", ignoreCase = true)
        val endpoint = cfg.baseUrl.trimEnd('/') + if (isClaude) "/messages" else "/chat/completions"
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = 10_000
                readTimeout = 30_000
                doOutput = true
                setRequestProperty("Content-Type", "application/json")
                if (isClaude) {
                    setRequestProperty("x-api-key", cfg.apiKey)
                    setRequestProperty("anthropic-version", "2023-06-01")
                } else {
                    setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
                }
            }
            val payload = if (isClaude) {
                JSONObject().apply {
                    put("model", cfg.model)
                    put("max_tokens", 1024)
                    put("system", system)
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "user").put("content", prompt))
                    })
                }
            } else {
                JSONObject().apply {
                    put("model", cfg.model)
                    put("temperature", 0.2)
                    put("messages", JSONArray().apply {
                        put(JSONObject().put("role", "system").put("content", system))
                        put(JSONObject().put("role", "user").put("content", prompt))
                    })
                }
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            if (code !in 200..299) {
                val errBody = runCatching {
                    conn.errorStream?.bufferedReader()?.use { it.readText() }
                }.getOrNull().orEmpty()
                val detail = runCatching {
                    val obj = JSONObject(errBody)
                    obj.optJSONObject("error")?.optString("message")
                        ?.ifBlank { null } ?: obj.optString("message").ifBlank { null }
                }.getOrNull()
                val hint = when (code) {
                    401, 403 -> "Key 无效或无权限，请检查设置里的 Key 与预设是否对应"
                    404 -> "模型或接口地址不存在，请检查预设/模型"
                    429 -> "请求过于频繁或额度不足，请稍后再试"
                    else -> "服务返回异常，请稍后再试"
                }
                return BuluskyAiChatResult(
                    null,
                    "AI 请求失败（HTTP $code）：$hint" + (detail?.let { "（${it.take(120)}）" } ?: "")
                )
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val text = if (isClaude) {
                val arr = JSONObject(body).optJSONArray("content")
                buildString {
                    if (arr != null) for (i in 0 until arr.length()) {
                        val part = arr.optJSONObject(i) ?: continue
                        if (part.optString("type") == "text") append(part.optString("text"))
                    }
                }.ifBlank { null }
            } else {
                JSONObject(body)
                    .optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.ifBlank { null }
            }
            if (text.isNullOrBlank()) BuluskyAiChatResult(null, "AI 返回了空内容，请重试")
            else BuluskyAiChatResult(text.trim(), null)
        } catch (e: Throwable) {
            BuluskyAiChatResult(null, "AI 请求失败：${e.javaClass.simpleName}，请检查网络后重试")
        } finally {
            conn?.disconnect()
        }
    }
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
