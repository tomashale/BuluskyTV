package com.bulusky.tv.mobile.ui

/** 识别华为阔折叠 / 宽屏展开态（根据当前窗口真实宽高比） */
fun isWideFoldable(widthDp: Int, heightDp: Int): Boolean {
    if (heightDp <= 0) return false
    val ratio = widthDp.toFloat() / heightDp.toFloat()
    return widthDp >= 580 && ratio in 0.8f..1.8f
}
