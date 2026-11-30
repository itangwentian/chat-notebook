package com.chatnotebook.app.data.sync

import java.net.Socket
import java.security.KeyPair
import java.security.Principal
import java.security.PrivateKey
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import javax.net.ssl.X509KeyManager
import javax.net.ssl.X509TrustManager
import okhttp3.tls.HeldCertificate

private const val KEY_ALIAS = "chat-notebook-lan-identity"

internal class LanIdentity(private val key: PrivateKey, private val certificate: X509Certificate) {
    val fingerprint = certificate.fingerprint()

    fun secure(socket: Socket, client: Boolean, expectedFingerprint: String?): SSLSocket {
        require(!client || expectedFingerprint != null) { "客户端必须固定对端指纹" }
        val context = SSLContext.getInstance("TLS")
        context.init(arrayOf(keys()), arrayOf(PeerTrust(expectedFingerprint)), null)
        val secure = context.socketFactory.createSocket(
            socket, socket.inetAddress.hostAddress, socket.port, true,
        ) as SSLSocket
        try {
            secure.useClientMode = client
            if (!client) secure.needClientAuth = true
            secure.enabledProtocols = secure.supportedProtocols.filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            secure.startHandshake()
            return secure
        } catch (error: Exception) {
            runCatching { secure.close() }
            throw error
        }
    }

    private fun keys() = object : X509KeyManager {
        override fun getClientAliases(keyType: String?, issuers: Array<out Principal>?) = aliases(keyType)
        override fun getServerAliases(keyType: String?, issuers: Array<out Principal>?) = aliases(keyType)
        override fun chooseClientAlias(keyTypes: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) =
            KEY_ALIAS.takeIf { keyTypes.orEmpty().any(::supports) }
        override fun chooseServerAlias(keyType: String?, issuers: Array<out Principal>?, socket: Socket?) =
            KEY_ALIAS.takeIf { supports(keyType) }
        override fun getCertificateChain(alias: String?) = arrayOf(certificate)
        override fun getPrivateKey(alias: String?) = key
        private fun aliases(keyType: String?) = if (supports(keyType)) arrayOf(KEY_ALIAS) else null
        private fun supports(type: String?) = type == "EC" || type?.startsWith("EC_") == true
    }

    companion object {
        /**
         * 用云端身份密钥对生成自签证书：同账号设备证书公钥相同，指纹恒等于 accountId。
         * 因此指纹不再用于区分设备，设备区分交给 Hello 帧中的 deviceId。
         */
        fun fromCloud(pair: KeyPair, accountId: String): LanIdentity {
            val now = System.currentTimeMillis()
            val certificate = HeldCertificate.Builder()
                .keyPair(pair)
                .validityInterval(now - 86_400_000L, now + 10L * 365 * 24 * 3600 * 1000)
                .build()
            val identity = LanIdentity(pair.private, certificate.certificate)
            check(identity.fingerprint == accountId) { "局域网证书与云端账户不一致" }
            return identity
        }
    }
}

internal fun X509Certificate.fingerprint(): String = sha256(publicKey.encoded)

/** 仅接受自签证书，并把公钥指纹固定到期望值（同账号设备）。 */
internal class PeerTrust(private val expected: String?) : X509TrustManager {
    override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    override fun checkClientTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)
    override fun checkServerTrusted(chain: Array<out X509Certificate>, authType: String) = verify(chain)

    private fun verify(chain: Array<out X509Certificate>) {
        val certificate = chain.singleOrNull() ?: throw CertificateException("设备证书无效")
        // The device key, rather than the validity dates of its self-signed wrapper, identifies the peer.
        try {
            certificate.verify(certificate.publicKey)
        } catch (error: Exception) {
            throw CertificateException("设备证书签名无效", error)
        }
        if (expected != null && expected != certificate.fingerprint()) {
            throw CertificateException("对端设备不属于同一账户")
        }
    }
}
