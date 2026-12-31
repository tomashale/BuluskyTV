package com.bulusky.tv.player

import android.content.Context
import androidx.media3.exoplayer.DefaultRenderersFactory

/**
 * 渲染器/解码偏好管线（FFmpeg 兜底预备，模块化可移除）。
 *
 * 现状如实：本工程未打包任何 FFmpeg 扩展渲染器（无
 * media3 decoder-ffmpeg 依赖、无 .so），[FFMPEG_EXTENSION]
 * 只是偏好占位——扩展缺席时 [extensionRendererMode] 回落
 * AUTO 口径并由 [isFfmpegExtensionPresent] 如实回报不可用，
 * 绝不假装有 FFmpeg 解码。接入自建 LGPL 构建的步骤与
 * 许可门禁见 core-player/FFMPEG_FALLBACK.md。
 *
 * 注意：上游 Media3 FFmpeg 扩展只提供音频解码
 * （FfmpegAudioRenderer），不提供视频解码；视频软解兜底
 * 仍是平台 c2.android/omx.google 编解码器排序。
 */
enum class RendererPreference(val prefValue: String) {
    /** 现行口径：软解优先时 PREFER，否则 ON（扩展在场才参与）。 */
    AUTO("auto"),

    /** 只用平台硬解：扩展渲染器关闭，硬解选择器排序。 */
    HARDWARE("hardware"),

    /** 平台软解优先：扩展 PREFER + 软解编解码器排前。 */
    SOFTWARE_PLATFORM("software_platform"),

    /** FFmpeg 扩展优先（仅音频）：扩展缺席时回落 AUTO。 */
    FFMPEG_EXTENSION("ffmpeg_extension");

    companion object {
        fun fromPref(raw: String?): RendererPreference =
            values().firstOrNull { it.prefValue == raw } ?: AUTO
    }
}

object RendererPreferenceStore {
    // 与既有解码模式同一 prefs 文件，新增键不影响旧安装：
    // 缺键即 AUTO，与接入本管线前行为一致。
    private const val PREFS_NAME = "bulusky_decode"
    private const val KEY_RENDERER = "pref_renderer"

    fun get(context: Context): RendererPreference =
        RendererPreference.fromPref(
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .getString(KEY_RENDERER, null)
        )

    fun set(context: Context, preference: RendererPreference) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putString(KEY_RENDERER, preference.prefValue).apply()
    }

    @Volatile
    private var ffmpegPresentCache: Boolean? = null

    /**
     * FFmpeg 扩展是否真在 classpath（反射探测，不硬依赖）：
     * DefaultRenderersFactory 同样以反射加载扩展渲染器，
     * 本探测与它的实际加载口径一致。
     */
    fun isFfmpegExtensionPresent(): Boolean {
        ffmpegPresentCache?.let { return it }
        val present = runCatching {
            Class.forName(
                "androidx.media3.decoder.ffmpeg.FfmpegAudioRenderer"
            )
            true
        }.getOrDefault(false)
        ffmpegPresentCache = present
        return present
    }

    /** 偏好当前是否真可用（FFmpeg 偏好需扩展在场，其余恒可用）。 */
    fun isAvailable(preference: RendererPreference): Boolean =
        preference != RendererPreference.FFMPEG_EXTENSION ||
            isFfmpegExtensionPresent()

    /**
     * 偏好 → DefaultRenderersFactory 扩展模式。
     * AUTO 保持现行口径；FFmpeg 偏好但扩展缺席时回落 AUTO，
     * 不把缺席的解码器报成已启用。
     */
    fun extensionRendererMode(
        preference: RendererPreference,
        softPreferred: Boolean
    ): Int = when (preference) {
        RendererPreference.HARDWARE ->
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_OFF
        RendererPreference.SOFTWARE_PLATFORM ->
            DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
        RendererPreference.FFMPEG_EXTENSION ->
            if (isFfmpegExtensionPresent()) {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            } else if (softPreferred) {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            } else {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            }
        RendererPreference.AUTO ->
            if (softPreferred) {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER
            } else {
                DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON
            }
    }

    /** 平台软解编解码器是否排前（与既有 softPreferred 口径叠加）。 */
    fun preferPlatformSoftwareCodecs(
        preference: RendererPreference,
        softPreferred: Boolean
    ): Boolean =
        softPreferred ||
            preference == RendererPreference.SOFTWARE_PLATFORM
}
