package com.bulusky.tv.core

object ChannelFilterUtils {
    private val adultKeywords = listOf("adult", "18+", "xxx", "成人", "福利")

    fun isAdultCategory(category: String): Boolean {
        val lower = category.lowercase()
        return adultKeywords.any { lower.contains(it) }
    }

    fun <T> filterVisible(
        items: List<T>,
        adultVisible: Boolean,
        categorySelector: (T) -> String
    ): List<T> {
        if (adultVisible) return items
        return items.filterNot { isAdultCategory(categorySelector(it)) }
    }
}
