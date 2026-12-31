package com.bulusky.tv.tv

import java.nio.charset.Charset

/**
 * 拼音首字母搜索（借鉴 Panda 拼音索引思路，纯本地实现）。
 *
 * 原理：GB2312 一级汉字（3755 个常用字）按拼音排序，编码区间与
 * 声母首字母一一对应，无需内置大词典。二级汉字按部首排序、无拼音
 * 信息，首字母未知时保留原字（不参与字母匹配，原字搜索仍有效）。
 * 英文字母/数字原样保留小写。
 */
object TvPinyin {

    // GB2312 一级汉字编码区间 -> 声母首字母（无 i/u/v 开头音节）
    private val ranges: List<Pair<IntRange, Char>> = listOf(
        0xB0A1..0xB0C4 to 'a',
        0xB0C5..0xB2C0 to 'b',
        0xB2C1..0xB4ED to 'c',
        0xB4EE..0xB6E9 to 'd',
        0xB6EA..0xB7A1 to 'e',
        0xB7A2..0xB8C0 to 'f',
        0xB8C1..0xB9FD to 'g',
        0xB9FE..0xBBF6 to 'h',
        0xBBF7..0xBFA5 to 'j',
        0xBFA6..0xC0AB to 'k',
        0xC0AC..0xC2E7 to 'l',
        0xC2E8..0xC4C2 to 'm',
        0xC4C3..0xC5B5 to 'n',
        0xC5B6..0xC5BD to 'o',
        0xC5BE..0xC6D9 to 'p',
        0xC6DA..0xC8BA to 'q',
        0xC8BB..0xC8F5 to 'r',
        0xC8F6..0xCBFA to 's',
        0xCBFB..0xCDD9 to 't',
        0xCDDA..0xCEF3 to 'w',
        0xCEF4..0xD1B8 to 'x',
        0xD1B9..0xD4D0 to 'y',
        0xD4D1..0xD7F9 to 'z'
    )

    private val gb2312: Charset? = try {
        Charset.forName("GB2312")
    } catch (_: Exception) {
        null
    }

    private val cache = HashMap<String, String>()

    /** 文本的首字母串，如「央视一套」-> "ysyt"；未知字保留原字。 */
    fun initials(text: String): String {
        if (text.isEmpty()) return ""
        synchronized(cache) {
            cache[text]?.let { return it }
        }
        val charset = gb2312 ?: return text.lowercase()
        val sb = StringBuilder(text.length)
        for (ch in text) {
            when {
                ch in 'a'..'z' || ch in '0'..'9' -> sb.append(ch)
                ch in 'A'..'Z' -> sb.append(ch.lowercaseChar())
                ch.code < 0x4E00 -> Unit // 标点/空格跳过
                else -> {
                    val bytes = ch.toString().toByteArray(charset)
                    val initial = if (bytes.size == 2) {
                        val code = ((bytes[0].toInt() and 0xFF) shl 8) or
                            (bytes[1].toInt() and 0xFF)
                        ranges.firstOrNull { code in it.first }?.second
                    } else {
                        null
                    }
                    sb.append(initial ?: ch)
                }
            }
        }
        val result = sb.toString()
        synchronized(cache) {
            if (cache.size > 20000) cache.clear()
            cache[text] = result
        }
        return result
    }

    /**
     * 搜索匹配：原字包含，或查询为纯字母/数字时首字母串包含。
     * 如搜 "ys" 命中「央视」，搜 "cctv" 命中名称含 CCTV 的频道。
     */
    fun matches(text: String, query: String): Boolean {
        val q = query.trim()
        if (q.isEmpty()) return true
        if (text.contains(q, ignoreCase = true)) return true
        val lower = q.lowercase()
        if (!lower.all { it in 'a'..'z' || it in '0'..'9' }) return false
        return initials(text).contains(lower)
    }
}
