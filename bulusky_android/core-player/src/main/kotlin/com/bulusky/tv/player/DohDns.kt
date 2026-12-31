package com.bulusky.tv.player

import android.content.Context
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.InetAddress
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 高级兼容 DNS：用户选定 DoH 服务商时，播放流量（OkHttp）经
 * DNS-over-HTTPS JSON 接口解析；系统档或解析失败/空结果一律
 * 回退系统 DNS，绝不因 DoH 故障断播。端点写死 https，
 * 应答只接受 IP 字面量，TTL 缓存封顶 300 秒。
 * 订阅/更新拉取走 HttpURLConnection，不经此处（如实残留）。
 */
class CompatDns(context: Context) : Dns {
    private val appContext = context.applicationContext
    private val bootstrap = OkHttpClient.Builder()
        .connectTimeout(3, TimeUnit.SECONDS)
        .readTimeout(3, TimeUnit.SECONDS)
        .build()
    private val cache = ConcurrentHashMap<String, Pair<Long, List<InetAddress>>>()

    private fun endpoint(mode: String): String? = when (mode) {
        "aliyun" -> "https://dns.alidns.com/resolve"
        "google" -> "https://dns.google/resolve"
        "cloudflare" -> "https://cloudflare-dns.com/dns-query"
        else -> null
    }

    override fun lookup(hostname: String): List<InetAddress> {
        val mode = appContext
            .getSharedPreferences("bulusky_compat", Context.MODE_PRIVATE)
            .getString("pref_dns_mode", "system") ?: "system"
        val base = endpoint(mode) ?: return Dns.SYSTEM.lookup(hostname)
        // DoH 端点自身主机与 IP 字面量走系统，避免自引用。
        if (hostname in setOf(
                "dns.alidns.com", "dns.google", "cloudflare-dns.com"
            ) || hostname.firstOrNull()?.isDigit() == true
        ) return Dns.SYSTEM.lookup(hostname)
        val key = "$mode|$hostname"
        cache[key]?.let { (expiry, addrs) ->
            if (expiry > System.currentTimeMillis()) return addrs
        }
        val resolved = runCatching { queryDoh(base, hostname) }
            .getOrDefault(emptyList())
        if (resolved.isEmpty()) return Dns.SYSTEM.lookup(hostname)
        cache[key] = (System.currentTimeMillis() + 120_000L) to resolved
        return resolved
    }

    private fun queryDoh(base: String, hostname: String): List<InetAddress> {
        val out = mutableListOf<InetAddress>()
        for (type in listOf("A", "AAAA")) {
            val url = base + "?name=" +
                URLEncoder.encode(hostname, "UTF-8") + "&type=" + type
            val request = Request.Builder().url(url)
                .header("Accept", "application/dns-json").build()
            bootstrap.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use
                val body = response.body?.string() ?: return@use
                val answers = JSONObject(body).optJSONArray("Answer")
                    ?: return@use
                for (i in 0 until answers.length()) {
                    val item = answers.optJSONObject(i) ?: continue
                    val t = item.optInt("type")
                    if (t != 1 && t != 28) continue
                    val data = item.optString("data").trim()
                    if (data.matches(
                            Regex("^[0-9a-fA-F:.]+$")
                        ) && (data.contains('.') || data.contains(':'))
                    ) {
                        runCatching { InetAddress.getByName(data) }
                            .getOrNull()?.let { out.add(it) }
                    }
                }
            }
            if (out.isNotEmpty() && type == "A") {
                // 已有 IPv4 即可起播，不等 AAAA 拖慢首帧。
                break
            }
        }
        return out.distinct()
    }
}
