package com.chatnotebook.app.data.sync

import android.content.Context
import java.security.KeyPair
import java.security.PrivateKey

/** 公钥账户的展示信息；私钥不出现在该结构中。 */
internal data class CloudIdentity(val accountId: String, val publicKey: String)

/** 云端会话令牌；只以 Keystore 包裹的密文保存。 */
internal data class CloudTokens(val accessToken: String, val refreshToken: String)

/**
 * 本机云端身份与令牌存储。
 * 私钥 PKCS#8 与令牌一律经 [SecretBox] 加密后写入私有偏好，偏好中只明文保存公钥与账户标识。
 */
internal class CloudIdentityStore(
    context: Context,
    private val secretBox: SecretBox = KeystoreSecretBox(),
    preferencesName: String = PREFERENCES,
) {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)

    val accountId: String? get() = prefs.getString(KEY_ACCOUNT_ID, null)

    val publicKey: String? get() = prefs.getString(KEY_PUBLIC_KEY, null)

    val hasIdentity: Boolean get() = accountId != null && publicKey != null

    @Synchronized
    fun create(): CloudIdentity {
        check(!hasIdentity) { "本机已存在云端身份，请先清除后再创建" }
        val pair = CloudCrypto.generateKeyPair()
        val publicKey = CloudCrypto.publicKeyEncoded(pair.public)
        val accountId = CloudCrypto.accountId(pair.public)
        persist(accountId, publicKey, pair.private)
        return CloudIdentity(accountId, publicKey)
    }

    /** 导入恢复文件，替换本机身份并清除旧令牌；口令错误或文件被篡改时抛出异常。 */
    @Synchronized
    fun importRecovery(file: RecoveryFile, password: CharArray): CloudIdentity {
        val pair = CloudCrypto.open(file, password)
        val publicKey = CloudCrypto.publicKeyEncoded(pair.public)
        val accountId = CloudCrypto.accountId(pair.public)
        persist(accountId, publicKey, pair.private)
        return CloudIdentity(accountId, publicKey)
    }

    /** 导出恢复文件；caller 负责提示用户离线保管。 */
    fun exportRecovery(password: CharArray): RecoveryFile {
        val accountId = checkNotNull(accountId) { "尚未创建云端身份" }
        val publicKey = checkNotNull(publicKey) { "尚未创建云端身份" }
        return CloudCrypto.seal(privateKey(), CloudCrypto.decodePublicKey(publicKey), password)
    }

    fun sign(message: String): String = CloudCrypto.sign(privateKey(), message)

    /** 局域网 TLS 复用云端身份：同一账户下的设备持有同一个密钥对。 */
    fun keyPair(): KeyPair {
        val publicKey = checkNotNull(publicKey) { "尚未创建云端身份" }
        return KeyPair(CloudCrypto.decodePublicKey(publicKey), privateKey())
    }

    @Synchronized
    fun tokens(): CloudTokens? {
        val accountId = accountId ?: return null
        val access = prefs.getString(KEY_ACCESS_TOKEN, null) ?: return null
        val refresh = prefs.getString(KEY_REFRESH_TOKEN, null) ?: return null
        return runCatching {
            CloudTokens(
                String(secretBox.open(access, tokenAad(accountId, "access")), Charsets.UTF_8),
                String(secretBox.open(refresh, tokenAad(accountId, "refresh")), Charsets.UTF_8),
            )
        }.getOrNull()
    }

    @Synchronized
    fun saveTokens(tokens: CloudTokens) {
        val accountId = checkNotNull(accountId) { "尚未创建云端身份" }
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, secretBox.seal(tokens.accessToken.toByteArray(), tokenAad(accountId, "access")))
            .putString(KEY_REFRESH_TOKEN, secretBox.seal(tokens.refreshToken.toByteArray(), tokenAad(accountId, "refresh")))
            .commit()
    }

    @Synchronized
    fun clearTokens() {
        prefs.edit().remove(KEY_ACCESS_TOKEN).remove(KEY_REFRESH_TOKEN).commit()
    }

    /** 退出并忘记本机身份：私钥、公钥与令牌一起删除。 */
    @Synchronized
    fun clearIdentity() {
        prefs.edit()
            .remove(KEY_ACCOUNT_ID)
            .remove(KEY_PUBLIC_KEY)
            .remove(KEY_PRIVATE_KEY)
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .commit()
    }

    private fun persist(accountId: String, publicKey: String, privateKey: PrivateKey) {
        val sealed = secretBox.seal(
            CloudCrypto.privateKeyEncoded(privateKey).toByteArray(Charsets.UTF_8),
            identityAad(accountId),
        )
        val saved = prefs.edit()
            .putString(KEY_ACCOUNT_ID, accountId)
            .putString(KEY_PUBLIC_KEY, publicKey)
            .putString(KEY_PRIVATE_KEY, sealed)
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .commit()
        check(saved) { "云端身份保存失败" }
    }

    private fun privateKey(): PrivateKey {
        val accountId = checkNotNull(accountId) { "尚未创建云端身份" }
        val sealed = checkNotNull(prefs.getString(KEY_PRIVATE_KEY, null)) { "本机云端身份已损坏" }
        val bytes = secretBox.open(sealed, identityAad(accountId))
        return try {
            CloudCrypto.decodePrivateKey(String(bytes, Charsets.UTF_8))
        } finally {
            bytes.fill(0)
        }
    }

    private companion object {
        const val PREFERENCES = "cloud_sync_identity"
        const val KEY_ACCOUNT_ID = "account_id"
        const val KEY_PUBLIC_KEY = "public_key"
        const val KEY_PRIVATE_KEY = "private_key"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"

        fun identityAad(accountId: String) = "cloud-identity:$accountId"

        fun tokenAad(accountId: String, kind: String) = "cloud-token:$accountId:$kind"
    }
}