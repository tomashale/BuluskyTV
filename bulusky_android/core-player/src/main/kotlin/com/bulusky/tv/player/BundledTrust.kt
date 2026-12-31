package com.bulusky.tv.player

import android.content.Context
import java.io.ByteArrayInputStream
import java.security.KeyStore
import java.security.cert.CertificateException
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

/**
 * 自带 CA 信任（借鉴 Panda 自带 cacerts 思路，自己实现）。
 *
 * 老电视系统根证书过期/缺失时 https 握手失败。应用自带 Mozilla 根
 * 证书包（assets/bulusky/cacerts.pem，文本 PEM），与系统信任合并：
 * 先系统、后自带，任一通过即通过；两者都拒绝则拒绝。绝不 trust-all，
 * 主机名校验保持默认。用户显式关闭验签的线路仍走原有逻辑，不受影响。
 */
object BundledTrust {

    @Volatile
    private var cachedFactory: SSLSocketFactory? = null

    @Volatile
    private var cachedManager: X509TrustManager? = null

    private fun systemTrustManager(): X509TrustManager? = try {
        val tmf = TrustManagerFactory.getInstance(
            TrustManagerFactory.getDefaultAlgorithm()
        )
        tmf.init(null as KeyStore?)
        tmf.trustManagers.filterIsInstance<X509TrustManager>().firstOrNull()
    } catch (_: Exception) {
        null
    }

    private fun bundledTrustManager(context: Context): X509TrustManager? =
        try {
            val pem = context.assets.open("bulusky/cacerts.pem")
                .use { it.readBytes() }
            val factory = CertificateFactory.getInstance("X.509")
            val certs = factory.generateCertificates(
                ByteArrayInputStream(pem)
            )
            val store = KeyStore.getInstance(KeyStore.getDefaultType())
            store.load(null, null)
            certs.forEachIndexed { index, cert ->
                store.setCertificateEntry("bundled-$index", cert)
            }
            val tmf = TrustManagerFactory.getInstance(
                TrustManagerFactory.getDefaultAlgorithm()
            )
            tmf.init(store)
            tmf.trustManagers.filterIsInstance<X509TrustManager>()
                .firstOrNull()
        } catch (_: Exception) {
            null
        }

    /** 合并信任管理器；自带包加载失败时退回纯系统（不降级为全信任）。 */
    fun trustManager(context: Context): X509TrustManager? {
        cachedManager?.let { return it }
        val system = systemTrustManager()
        val bundled = bundledTrustManager(context.applicationContext)
        val merged = when {
            system == null -> bundled
            bundled == null -> system
            else -> object : X509TrustManager {
                override fun checkClientTrusted(
                    chain: Array<out X509Certificate>?, authType: String?
                ) {
                    try {
                        system.checkClientTrusted(chain, authType)
                    } catch (_: CertificateException) {
                        bundled.checkClientTrusted(chain, authType)
                    }
                }

                override fun checkServerTrusted(
                    chain: Array<out X509Certificate>?, authType: String?
                ) {
                    try {
                        system.checkServerTrusted(chain, authType)
                    } catch (_: CertificateException) {
                        bundled.checkServerTrusted(chain, authType)
                    }
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> =
                    system.acceptedIssuers + bundled.acceptedIssuers
            }
        }
        cachedManager = merged
        return merged
    }

    fun socketFactory(context: Context): SSLSocketFactory? {
        cachedFactory?.let { return it }
        val manager = trustManager(context) ?: return null
        return try {
            val sslContext = SSLContext.getInstance("TLS")
            sslContext.init(null, arrayOf(manager), null)
            sslContext.socketFactory.also { cachedFactory = it }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 给所有 HttpsURLConnection（订阅/挂载/刮削拉取）装合并信任。
     * 只换 socket factory，主机名校验器不动。
     */
    fun installAsDefault(context: Context) {
        socketFactory(context)?.let {
            HttpsURLConnection.setDefaultSSLSocketFactory(it)
        }
    }
}
