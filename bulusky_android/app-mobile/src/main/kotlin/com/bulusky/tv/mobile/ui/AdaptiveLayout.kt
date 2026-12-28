package com.bulusky.tv.mobile.ui

/**
 * 形态布局（参数同步、布局按形态优化，不照搬 TV）：
 * - 手机竖屏：单列 + 底部导航
 * - 手机横屏（高度紧凑）：沉浸全屏播放，点按唤出、闲置隐藏
 * - 平板 / 折叠屏展开：双栏（左列表、右详情/播放），海报密度随宽度提升
 * - 折叠屏折叠：回到单列
 * 展开/折叠切换不丢状态靠三点：Manifest configChanges 不重建 Activity、
 * 全部状态在外壳层 hoist、播放器单例只换挂载点不释放。
 */
enum class MobileLayoutMode {
    COMPACT_SINGLE,
    LANDSCAPE_IMMERSIVE,
    EXPANDED_DUAL
}

fun layoutModeFor(widthDp: Int, heightDp: Int): MobileLayoutMode {
    if (widthDp <= 0 || heightDp <= 0) return MobileLayoutMode.COMPACT_SINGLE
    val landscape = widthDp > heightDp
    if (landscape && heightDp < 480) return MobileLayoutMode.LANDSCAPE_IMMERSIVE
    if (widthDp >= 840) return MobileLayoutMode.EXPANDED_DUAL
    if (isWideFoldable(widthDp, heightDp) && widthDp >= 700) return MobileLayoutMode.EXPANDED_DUAL
    if (landscape && widthDp >= 700 && heightDp >= 480) return MobileLayoutMode.EXPANDED_DUAL
    return MobileLayoutMode.COMPACT_SINGLE
}

/** 识别华为阔折叠 / 宽屏展开态（根据当前窗口真实宽高比） */
fun isWideFoldable(widthDp: Int, heightDp: Int): Boolean {
    if (heightDp <= 0) return false
    val ratio = widthDp.toFloat() / heightDp.toFloat()
    return widthDp >= 580 && ratio in 0.8f..1.8f
}

/** 海报墙列数：单列手机 3 列起，展开/平板随宽度加密。 */
fun posterColumnsFor(widthDp: Int, dual: Boolean): Int {
    val usable = if (dual) (widthDp * 0.58f).toInt() else widthDp
    return when {
        usable >= 900 -> 6
        usable >= 700 -> 5
        usable >= 520 -> 4
        else -> 3
    }
}
