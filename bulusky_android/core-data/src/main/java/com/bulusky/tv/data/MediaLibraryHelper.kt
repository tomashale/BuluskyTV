package com.bulusky.tv.data

import java.net.URLEncoder

enum class LibrarySortMode {
    NAME_ASC, NAME_DESC, YEAR_DESC, RATING_DESC, RECENT_DESC, EPISODE_ASC
}

data class LibraryItem(
    val id: String,
    val title: String,
    val streamUrl: String,
    val posterUrl: String? = null,
    val year: Int? = null,
    val rating: Double = 0.0,
    val season: Int = 1,
    val episode: Int = 1,
    val lastWatchedTs: Long = 0L
)

object MediaLibraryHelper {
    fun buildTmdbSearchUrl(query: String, apiKey: String, language: String = "zh-CN"): String {
        val q = URLEncoder.encode(query, "UTF-8")
        val k = URLEncoder.encode(apiKey, "UTF-8")
        return "https://api.themoviedb.org/3/search/multi?api_key=$k&language=$language&query=$q"
    }

    fun filterAndSort(
        items: List<LibraryItem>,
        query: String = "",
        sortMode: LibrarySortMode = LibrarySortMode.NAME_ASC
    ): List<LibraryItem> {
        val q = query.trim().lowercase()
        val filtered = if (q.isEmpty()) items else items.filter { it.title.lowercase().contains(q) }
        return when (sortMode) {
            LibrarySortMode.NAME_ASC -> filtered.sortedBy { it.title.lowercase() }
            LibrarySortMode.NAME_DESC -> filtered.sortedByDescending { it.title.lowercase() }
            LibrarySortMode.YEAR_DESC -> filtered.sortedByDescending { it.year ?: 0 }
            LibrarySortMode.RATING_DESC -> filtered.sortedByDescending { it.rating }
            LibrarySortMode.RECENT_DESC -> filtered.sortedByDescending { it.lastWatchedTs }
            LibrarySortMode.EPISODE_ASC -> filtered.sortedWith(compareBy({ it.season }, { it.episode }))
        }
    }
}
