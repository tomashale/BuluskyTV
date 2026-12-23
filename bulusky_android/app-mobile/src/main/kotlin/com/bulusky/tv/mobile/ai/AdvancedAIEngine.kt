package com.bulusky.tv.mobile.ai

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
    val model: String = "gpt-4o-mini"
) {
    fun save(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled", enabled)
            .putString("baseUrl", baseUrl)
            .putString("apiKey", apiKey)
            .putString("model", model)
            .apply()
    }

    companion object {
        private const val PREFS = "bulusky_ai_byok"
        fun load(context: Context): BuluskyAIConfig {
            val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            return BuluskyAIConfig(
                enabled = sp.getBoolean("enabled", false),
                baseUrl = sp.getString("baseUrl", "https://api.openai.com/v1") ?: "https://api.openai.com/v1",
                apiKey = sp.getString("apiKey", "") ?: "",
                model = sp.getString("model", "gpt-4o-mini") ?: "gpt-4o-mini"
            )
        }
    }
}

object BuluskyAdvancedAIClient {
    fun chat(
        context: Context,
        prompt: String,
        system: String = "你是 Bulusky TV 影音助手，请简短精准回答。"
    ): String? {
        val cfg = BuluskyAIConfig.load(context)
        if (!cfg.enabled || cfg.apiKey.isBlank()) return null

        val endpoint = cfg.baseUrl.trimEnd('/') + "/chat/completions"
        val conn = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 10_000
            readTimeout = 20_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Authorization", "Bearer ${cfg.apiKey}")
        }

        return try {
            val payload = JSONObject().apply {
                put("model", cfg.model)
                put("temperature", 0.2)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", system))
                    put(JSONObject().put("role", "user").put("content", prompt))
                })
            }
            conn.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            JSONObject(body)
                .optJSONArray("choices")
                ?.optJSONObject(0)
                ?.optJSONObject("message")
                ?.optString("content")
        } catch (_: Throwable) {
            null
        } finally {
            conn.disconnect()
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
