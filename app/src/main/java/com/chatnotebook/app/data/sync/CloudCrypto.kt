package com.chatnotebook.app.data.sync

import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/** P-256 身份、签名消息与口令加密恢复文件；服务端不解析恢复文件。 */
internal object CloudCrypto {
    const val KDF = "PBKDF2-SHA256"
    const val DEFAULT_ITERATIONS = 600_000
    const val MIN_PASSWORD_LENGTH = 12
    private const val MAX_ITERATIONS = 5_000_000
    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128

    private val random = SecureRandom()
    private val base64 = Base64.getUrlEncoder().withoutPadding()
    private val base64Decoder = Base64.getUrlDecoder()

    fun generateKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()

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

    fun seal(
        privateKey: PrivateKey,
        publicKey: PublicKey,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
    ): RecoveryFile {
        require(password.size >= MIN_PASSWORD_LENGTH) { "恢复口令至少 $MIN_PASSWORD_LENGTH 个字符" }
        val accountId = accountId(publicKey)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val key = derive(password, salt, iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(accountId.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(privateKey.encoded)
        return RecoveryFile(
            accountId = accountId,
            publicKey = publicKeyEncoded(publicKey),
            kdf = KDF,
            iterations = iterations,
            salt = base64.encodeToString(salt),
            nonce = base64.encodeToString(nonce),
            ciphertext = base64.encodeToString(ciphertext),
        )
    }

    fun open(file: RecoveryFile, password: CharArray): KeyPair {
        require(file.v == 1) { "恢复文件版本不兼容" }
        require(file.kdf == KDF) { "恢复文件密钥派生方式不兼容" }
        require(file.iterations in 1..MAX_ITERATIONS) { "恢复文件迭代次数无效" }
        val publicKey = decodePublicKey(file.publicKey)
        require(accountId(publicKey) == file.accountId) { "恢复文件的账户标识与公钥不匹配" }
        val key = derive(password, base64Decoder.decode(file.salt), file.iterations)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, base64Decoder.decode(file.nonce)))
        cipher.updateAAD(file.accountId.toByteArray(Charsets.UTF_8))
        val encodedPrivate = cipher.doFinal(base64Decoder.decode(file.ciphertext))
        val privateKey = KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(encodedPrivate))
        require(verifyMatch(privateKey, publicKey)) { "恢复文件的私钥与公钥不匹配" }
        return KeyPair(publicKey, privateKey)
    }

    fun encodeJson(file: RecoveryFile): String = syncJson.encodeToString(RecoveryFile.serializer(), file)

    fun encodeQr(file: RecoveryFile): String = base64.encodeToString(encodeJson(file).toByteArray())

    /** 接受恢复文件原文或二维码内容。 */
    fun decodeRecovery(text: String): RecoveryFile {
        val trimmed = text.trim()
        if (trimmed.startsWith("{")) {
            return try {
                syncJson.decodeFromString(RecoveryFile.serializer(), trimmed)
            } catch (error: SerializationException) {
                throw IllegalArgumentException("恢复文件内容无效", error)
            }
        }
        return decodeQr(trimmed)
    }

    fun decodeQr(text: String): RecoveryFile {
        return try {
            val json = String(base64Decoder.decode(text.trim()), Charsets.UTF_8)
            syncJson.decodeFromString(RecoveryFile.serializer(), json)
        } catch (error: SerializationException) {
            throw IllegalArgumentException("二维码内容不是恢复文件", error)
        } catch (error: IllegalArgumentException) {
            throw IllegalArgumentException("二维码内容不是恢复文件", error)
        }
    }

    private fun verifyMatch(privateKey: PrivateKey, publicKey: PublicKey): Boolean {
        val probe = java.util.UUID.randomUUID().toString()
        return verify(publicKey, probe, sign(privateKey, probe))
    }

    private fun derive(password: CharArray, salt: ByteArray, iterations: Int): SecretKeySpec =
        SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(password, salt, iterations, 256))
            .let { SecretKeySpec(it.encoded, "AES") }
}

@Serializable
internal data class RecoveryFile(
    val v: Int = 1,
    val accountId: String,
    val publicKey: String,
    val kdf: String = CloudCrypto.KDF,
    val iterations: Int = CloudCrypto.DEFAULT_ITERATIONS,
    val salt: String,
    val nonce: String,
    val ciphertext: String,
)