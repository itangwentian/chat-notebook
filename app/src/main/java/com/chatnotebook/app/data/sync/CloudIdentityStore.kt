package com.chatnotebook.app.data.sync

import android.content.Context
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.AppStrings
import java.security.KeyPair
import java.security.PrivateKey

/** 公钥账户的展示信息；私钥不出现在该结构中。 */
internal data class CloudIdentity(val accountId: String, val publicKey: String)

/** 新建身份的结果：身份本身与只应展示一次的 12 个助记词。 */
internal data class CreatedCloudIdentity(val identity: CloudIdentity, val words: List<String>)

/** 云端会话令牌；只以 Keystore 包裹的密文保存。 */
internal data class CloudTokens(val accessToken: String, val refreshToken: String)

/**
 * 本机云端身份与令牌存储。
 * 私钥 PKCS#8、助记词熵与令牌一律经 [SecretBox] 加密后写入私有偏好，偏好中只明文保存公钥与账户标识。
 */
internal class CloudIdentityStore(
    context: Context,
    private val secretBox: SecretBox = KeystoreSecretBox(),
    preferencesName: String = PREFERENCES,
) {
    private val prefs = context.getSharedPreferences(preferencesName, Context.MODE_PRIVATE)
    private val strings: AppStrings = AndroidAppStrings(context.applicationContext)
    private val bip39 = Bip39.from(context)

    val accountId: String? get() = prefs.getString(KEY_ACCOUNT_ID, null)

    val publicKey: String? get() = prefs.getString(KEY_PUBLIC_KEY, null)

    val hasIdentity: Boolean get() = accountId != null && publicKey != null

    /** 当前身份是否由助记词创建；升级前的旧身份没有加密的助记词熵。 */
    val hasMnemonic: Boolean get() = prefs.contains(KEY_MNEMONIC)

    @Synchronized
    fun create(): CreatedCloudIdentity {
        check(!hasIdentity) { strings.get(R.string.cloud_identity_exists) }
        val entropy = CloudCrypto.randomEntropy()
        try {
            val pair = CloudCrypto.keyPairFromEntropy(entropy)
            val publicKey = CloudCrypto.publicKeyEncoded(pair.public)
            val accountId = CloudCrypto.accountId(pair.public)
            persist(accountId, publicKey, pair.private, entropy)
            return CreatedCloudIdentity(CloudIdentity(accountId, publicKey), bip39.encode(entropy))
        } finally {
            entropy.fill(0)
        }
    }

    /** 校验并导入 12 个助记词，替换本机身份并清除旧令牌；无效助记词不会写入任何密钥材料。 */
    @Synchronized
    fun importMnemonic(input: String): CloudIdentity {
        val entropy = bip39.decodeOrThrow(input)
        try {
            val pair = CloudCrypto.keyPairFromEntropy(entropy)
            val publicKey = CloudCrypto.publicKeyEncoded(pair.public)
            val accountId = CloudCrypto.accountId(pair.public)
            persist(accountId, publicKey, pair.private, entropy)
            return CloudIdentity(accountId, publicKey)
        } finally {
            entropy.fill(0)
        }
    }

    fun inspectMnemonic(input: String): MnemonicValidation = bip39.validate(input)

    /** 再次查看当前身份的助记词；旧身份或数据损坏时返回 null。 */
    fun viewMnemonic(): List<String>? {
        val accountId = accountId ?: return null
        val sealed = prefs.getString(KEY_MNEMONIC, null) ?: return null
        return runCatching {
            val entropy = secretBox.open(sealed, mnemonicAad(accountId))
            try {
                bip39.encode(entropy)
            } finally {
                entropy.fill(0)
            }
        }.getOrNull()
    }

    fun sign(message: String): String = CloudCrypto.sign(privateKey(), message)

    /** 局域网 TLS 复用云端身份：同一账户下的设备持有同一个密钥对。 */
    fun keyPair(): KeyPair {
        val publicKey = checkNotNull(publicKey) { strings.get(R.string.cloud_identity_missing) }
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
        val accountId = checkNotNull(accountId) { strings.get(R.string.cloud_identity_missing) }
        prefs.edit()
            .putString(KEY_ACCESS_TOKEN, secretBox.seal(tokens.accessToken.toByteArray(), tokenAad(accountId, "access")))
            .putString(KEY_REFRESH_TOKEN, secretBox.seal(tokens.refreshToken.toByteArray(), tokenAad(accountId, "refresh")))
            .commit()
    }

    @Synchronized
    fun clearTokens() {
        prefs.edit().remove(KEY_ACCESS_TOKEN).remove(KEY_REFRESH_TOKEN).commit()
    }

    /** 退出并忘记本机身份：私钥、助记词、公钥与令牌一起删除。 */
    @Synchronized
    fun clearIdentity() {
        prefs.edit()
            .remove(KEY_ACCOUNT_ID)
            .remove(KEY_PUBLIC_KEY)
            .remove(KEY_PRIVATE_KEY)
            .remove(KEY_MNEMONIC)
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .commit()
    }

    private fun persist(accountId: String, publicKey: String, privateKey: PrivateKey, entropy: ByteArray) {
        val sealed = secretBox.seal(
            CloudCrypto.privateKeyEncoded(privateKey).toByteArray(Charsets.UTF_8),
            identityAad(accountId),
        )
        val mnemonic = secretBox.seal(entropy, mnemonicAad(accountId))
        val saved = prefs.edit()
            .putString(KEY_ACCOUNT_ID, accountId)
            .putString(KEY_PUBLIC_KEY, publicKey)
            .putString(KEY_PRIVATE_KEY, sealed)
            .putString(KEY_MNEMONIC, mnemonic)
            .remove(KEY_ACCESS_TOKEN)
            .remove(KEY_REFRESH_TOKEN)
            .commit()
        check(saved) { strings.get(R.string.cloud_identity_save_failed) }
    }

    private fun privateKey(): PrivateKey {
        val accountId = checkNotNull(accountId) { strings.get(R.string.cloud_identity_missing) }
        val sealed = checkNotNull(prefs.getString(KEY_PRIVATE_KEY, null)) {
            strings.get(R.string.cloud_identity_corrupted)
        }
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
        const val KEY_MNEMONIC = "mnemonic_entropy"
        const val KEY_ACCESS_TOKEN = "access_token"
        const val KEY_REFRESH_TOKEN = "refresh_token"

        fun identityAad(accountId: String) = "cloud-identity:$accountId"

        fun mnemonicAad(accountId: String) = "cloud-identity-mnemonic:$accountId"

        fun tokenAad(accountId: String, kind: String) = "cloud-token:$accountId:$kind"
    }
}
