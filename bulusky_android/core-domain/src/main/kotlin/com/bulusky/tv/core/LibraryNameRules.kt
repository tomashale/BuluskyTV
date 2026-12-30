package com.bulusky.tv.core

/**
* 影视库命名规则（手机/TV 同口径，v21）：
* 推广垃圾过滤、纯数字集名补真实标题、集数自然排序。
*
* 推广过滤保守原则：宁可漏过滤、不可误删正片。只命中
* 「引流渠道词 + 动作词」组合或无歧义强短语，单独出现
* 「推广/广告/免费/资源」等普通词一律不滤（正片名可能含）。
*/
object LibraryNameRules {

// 引流渠道词：指向站外私域（公众号/群/微信/QQ/电报等）。
private val channelWords = listOf(
"公众号", "微信号", "微信群", "qq群", "QQ群", "加群", "进群",
"扫码", "电报群", "telegram", "t.me", "加微信", "加qq", "加QQ"
)

// 动作词：与渠道词组合才构成推广引流。
private val actionWords = listOf(
"获取", "关注", "加入", "领取", "免费", "更多", "资源",
"下载", "观看", "更新", "全集", "高清", "无删减", "领取"
)

// 无歧义强短语：单独命中即过滤（正片名不可能这样写）。
private val strongPhrases = listOf(
"公众号推广", "关注公众号", "扫码关注", "扫码进群", "进群获取",
"加群获取", "扫码获取", "关注微信公众号", "微信公众号搜索",
"更多资源请关注", "资源获取请", "请关注公众号", "扫码领取",
"加微信获取", "进群领取", "公众号回复", "回复关键词"
)

/**
* 是否推广垃圾文件名（入参为去扩展名的基名或标题）。
* 规则：去空白/分隔符后，强短语命中，或渠道词与动作词同时命中。
* 例：「公众号推广-进群获取更多资源」命中；「推广员的一天」
* 「免费的午餐」「资源争夺战」不命中（无渠道词）。
*/
fun isPromoJunkName(raw: String): Boolean {
val s = raw.replace(Regex("[\\s._\\-\\[\\]()（）]+"), "")
if (s.isBlank()) return false
if (strongPhrases.any { s.contains(it, ignoreCase = true)}) return true
val hasChannel = channelWords.any { s.contains(it, ignoreCase = true)}
if (!hasChannel) return false
return actionWords.any { s.contains(it, ignoreCase = true)}
}

/** 纯数字/集号形态标题（01、EP3、第5集、S01、Season 2），不能当片名。 */
fun isNumericEpisodeTitle(raw: String): Boolean {
val s = raw.trim()
if (s.isBlank()) return true
return s.matches(Regex("^\\d{1,4}$")) ||
s.matches(Regex("^(EP?|第)?\\s*\\d{1,4}[集话期]?$", RegexOption.IGNORE_CASE)) ||
s.matches(Regex("^S\\d{1,2}(E\\d{1,4})?$", RegexOption.IGNORE_CASE)) ||
isSeasonDirName(s)
}

/** 季目录名：Season 1 / S01 / 第2季 / Specials 等，剧名在其父目录。 */
fun isSeasonDirName(raw: String): Boolean {
val s = raw.trim()
return s.matches(Regex("^season\\s*\\d{1,2}$", RegexOption.IGNORE_CASE)) ||
s.matches(Regex("^S\\d{1,2}$", RegexOption.IGNORE_CASE)) ||
s.matches(Regex("^第\\d{1,2}季$")) ||
s.equals("specials", true) || s.equals("特别篇", true)
}

// 通用分类目录：不是片名，补名时跳过（其下才是片名目录）。
private val genericDirs = setOf(
"电影", "电视剧", "剧集", "连续剧", "动漫", "动画", "综艺",
"纪录片", "演唱会", "影视", "影视库", "视频", "影片", "下载",
"完结", "更新中", "国产剧", "美剧", "韩剧", "日剧", "港剧",
"movies", "movie", "tv", "tvshows", "shows", "video", "videos",
"media", "library", "downloads", "dav", "webdav"
)

fun isGenericDirName(raw: String): Boolean =
raw.trim().lowercase() in genericDirs ||
raw.trim() in genericDirs

/**
* 从路径分段派生真实剧名/片名：自末段向前跳过季目录、
* 纯数字段与通用分类目录，取第一个有意义段；全跳过则返回空。
* 例：[电视剧, 庆余年, Season 1] -> 庆余年；[电影, 流浪地球2] -> 流浪地球2。
*/
fun seriesTitleFromSegments(segments: List<String>): String {
for (seg in segments.asReversed()) {
val s = seg.trim()
if (s.isBlank()) continue
if (isSeasonDirName(s) || isGenericDirName(s)) continue
if (s.all { it.isDigit()}) continue
return s
}
return ""
}

/**
* 自然排序比较：数字段按数值比（1,2,10 而非 1,10,2），
* 非数字段忽略大小写；数值相等时位数少者优先（1 < 01），
* 最后以原文兜底保证稳定全序。
*/
fun naturalCompare(a: String, b: String): Int {
var i = 0
var j = 0
while (i < a.length && j < b.length) {
val ca = a[i]
val cb = b[j]
if (ca.isDigit() && cb.isDigit()) {
var iEnd = i
while (iEnd < a.length && a[iEnd].isDigit()) iEnd++
var jEnd = j
while (jEnd < b.length && b[jEnd].isDigit()) jEnd++
val numA = a.substring(i, iEnd).trimStart('0')
val numB = b.substring(j, jEnd).trimStart('0')
if (numA.length!= numB.length) {
return numA.length - numB.length
}
val byValue = numA.compareTo(numB)
if (byValue!= 0) return byValue
// 数值相等：位数（前导零）差异留到最后兜底，先比后续段。
i = iEnd
j = jEnd
} else {
val byChar = ca.lowercaseChar().compareTo(cb.lowercaseChar())
if (byChar!= 0) return byChar
i++
j++
}
}
val byRemain = (a.length - i) - (b.length - j)
if (byRemain!= 0) return byRemain
return a.compareTo(b)
}

/** 自然排序比较器（文件名/集名排序共用）。 */
val naturalComparator: Comparator<String> =
Comparator { a, b -> naturalCompare(a, b)}
}
