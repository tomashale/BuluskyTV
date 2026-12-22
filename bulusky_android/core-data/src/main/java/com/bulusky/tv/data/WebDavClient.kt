package com.bulusky.tv.data

import java.net.URI

data class WebDavConfig(
    val name: String = "我的 WebDAV",
    val scheme: String = "http",
    val host: String = "",
    val port: Int = 50005,
    val username: String = "",
    val password: String = "",
    val path: String = "/dav"
) {
    fun buildBaseUrl(): String {
        val cleanPath = if (path.startsWith("/")) path else "/$path"
        val portPart = if (port > 0) ":$port" else ""
        return "${scheme.lowercase()}://${host.trim()}$portPart$cleanPath"
    }

    companion object {
        fun parseSmartPaste(raw: String): WebDavConfig {
            val text = if (raw.contains("://")) raw.trim() else "http://${raw.trim()}"
            val uri = URI(text)
            val scheme = (uri.scheme ?: "http").lowercase()
            val defaultPort = if (scheme == "https") 443 else 80
            val userInfo = uri.userInfo?.split(":", limit = 2)
            return WebDavConfig(
                scheme = scheme,
                host = uri.host ?: "",
                port = if (uri.port > 0) uri.port else defaultPort,
                username = userInfo?.getOrNull(0) ?: "",
                password = userInfo?.getOrNull(1) ?: "",
                path = uri.path.takeUnless { it.isNullOrBlank() } ?: "/dav"
            )
        }
    }
}

data class WebDavEntry(
    val name: String,
    val url: String,
    val isDirectory: Boolean,
    val isVideo: Boolean,
    val sizeBytes: Long = 0L
)
