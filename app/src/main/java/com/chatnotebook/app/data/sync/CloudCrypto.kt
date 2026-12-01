package com.chatnotebook.app.data.sync

import java.security.KeyFactory
import java.security.KeyPair
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/** P-256 身份、签名与助记词派生。 */
internal object CloudCrypto {
    private val base64 = Base64.getUrlEncoder().withoutPadding()
    private val base64Decoder = Base64.getUrlDecoder()

    /** 12 个英文 BIP39 助记词对应的熵长度。 */
    const val ENTROPY_BYTES = 16

    fun randomEntropy(): ByteArray = ByteArray(ENTROPY_BYTES).also { SecureRandom().nextBytes(it) }

    /** 助记词熵直接作为 P-256 私钥标量，恢复时得到同一个密钥对。 */
    fun keyPairFromEntropy(entropy: ByteArray): KeyPair {
        require(entropy.size == ENTROPY_BYTES) { "助记词熵长度不正确" }
        return Secp256r1.keyPair(entropy)
    }

    fun publicKeyEncoded(publicKey: PublicKey): String = base64.encodeToString(publicKey.encoded)

    fun accountId(publicKey: PublicKey): String =
        MessageDigest.getInstance("SHA-256").digest(publicKey.encoded).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    fun sign(privateKey: PrivateKey, message: String): String {
        val signature = Signature.getInstance("SHA256withECDSA")
        signature.initSign(privateKey)
        signature.update(message.toByteArray(Charsets.UTF_8))
        return base64.encodeToString(signature.sign())
    }

    fun verify(publicKey: PublicKey, message: String, signature: String): Boolean = runCatching {
        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(publicKey)
        verifier.update(message.toByteArray(Charsets.UTF_8))
        verifier.verify(base64Decoder.decode(signature))
    }.getOrDefault(false)

    fun decodePublicKey(encoded: String): PublicKey =
        KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(base64Decoder.decode(encoded)))

    fun privateKeyEncoded(privateKey: PrivateKey): String = base64.encodeToString(privateKey.encoded)

    fun decodePrivateKey(encoded: String): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(base64Decoder.decode(encoded)))
}
