package com.chatnotebook.app.data.sync

import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager
import okhttp3.OkHttpClient

/**
 * 云端服务器改为 IP 直连后使用自签证书，无法通过系统 CA 校验，
 * 因此改为固定证书公钥指纹（SPKI SHA-256）；主机名校验仍交给 OkHttp 默认实现（证书含 IP SAN）。
 */
internal class PinnedServerTrust(private val pin: String) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)

    private fun verify(chain: Array<out X509Certificate>) {
        val leaf = chain.firstOrNull() ?: throw CertificateException("云端证书缺失")
        if (leaf.fingerprint() != pin) throw CertificateException("云端证书指纹不匹配")
    }
}

/** 让 OkHttp 只信任固定指纹的云端自签证书。 */
internal fun OkHttpClient.Builder.trustCloudServer(pin: String): OkHttpClient.Builder {
    val trust = PinnedServerTrust(pin)
    val context = SSLContext.getInstance("TLS")
    context.init(null, arrayOf<TrustManager>(trust), null)
    return sslSocketFactory(context.socketFactory, trust)
}