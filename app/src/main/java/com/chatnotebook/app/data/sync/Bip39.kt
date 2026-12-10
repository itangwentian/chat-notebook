package com.chatnotebook.app.data.sync

import android.content.Context
import com.chatnotebook.app.R
import com.chatnotebook.app.data.AndroidAppStrings
import com.chatnotebook.app.data.AppStrings
import java.math.BigInteger
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale

/** 助记词输入校验结果；[error] 为空表示可以用 [Bip39.decodeOrThrow] 恢复。 */
internal data class MnemonicValidation(val wordCount: Int, val error: String?) {
    val valid: Boolean get() = error == null
}

/**
 * 英文 BIP39 助记词：16 字节熵编码为 12 个词，解码时验证词表与校验位。
 * 熵直接作为 P-256 私钥标量使用，助记词只属于本应用，不与 BIP32/BIP44 钱包通用。
 */
internal class Bip39 private constructor(
    private val words: List<String>,
    private val strings: AppStrings,
) {
    private val indexByWord: Map<String, Int> = words.withIndex().associate { it.value to it.index }

    fun generate(): Pair<List<String>, ByteArray> {
        val entropy = ByteArray(ENTROPY_BYTES).also { SecureRandom().nextBytes(it) }
        return encode(entropy) to entropy
    }

    fun encode(entropy: ByteArray): List<String> {
        require(entropy.size == ENTROPY_BYTES) { strings.get(R.string.mnemonic_entropy_invalid) }
        val checksum = (MessageDigest.getInstance("SHA-256").digest(entropy)[0].toInt() shr 4) and 0xF
        var bits = BigInteger(1, entropy).shiftLeft(4).or(BigInteger.valueOf(checksum.toLong()))
        val result = ArrayList<String>(WORD_COUNT)
        repeat(WORD_COUNT) {
            result += words[bits.and(WORD_MASK).toInt()]
            bits = bits.shiftRight(11)
        }
        result.reverse()
        return result
    }

    fun validate(input: String): MnemonicValidation {
        val parts = split(input)
        if (parts.size != WORD_COUNT) {
            return MnemonicValidation(
                parts.size,
                strings.get(R.string.mnemonic_word_count, WORD_COUNT, parts.size),
            )
        }
        var value = BigInteger.ZERO
        for ((position, word) in parts.withIndex()) {
            val index = indexByWord[word]
                ?: return MnemonicValidation(
                    parts.size,
                    strings.get(R.string.mnemonic_word_unknown, position + 1),
                )
            value = value.shiftLeft(11).or(BigInteger.valueOf(index.toLong()))
        }
        val entropy = entropyOf(value)
        val expected = (MessageDigest.getInstance("SHA-256").digest(entropy)[0].toInt() shr 4) and 0xF
        val actual = value.and(BigInteger.valueOf(0xF)).toInt()
        entropy.fill(0)
        return if (actual == expected) {
            MnemonicValidation(parts.size, null)
        } else {
            MnemonicValidation(parts.size, strings.get(R.string.mnemonic_checksum_invalid))
        }
    }

    fun decodeOrThrow(input: String): ByteArray {
        val validation = validate(input)
        require(validation.valid) { validation.error ?: strings.get(R.string.mnemonic_incorrect) }
        val parts = split(input)
        var value = BigInteger.ZERO
        for (word in parts) {
            value = value.shiftLeft(11).or(BigInteger.valueOf(indexByWord.getValue(word).toLong()))
        }
        return entropyOf(value)
    }

    private fun split(input: String): List<String> =
        input.trim().lowercase(Locale.ROOT).split(WHITESPACE).filter { it.isNotEmpty() }

    /** 132 位中的高 128 位；[BigInteger.toByteArray] 可能带符号字节或不足 16 字节，统一补齐。 */
    private fun entropyOf(value: BigInteger): ByteArray {
        val raw = value.shiftRight(4).toByteArray()
        val source = if (raw.size > ENTROPY_BYTES) raw.copyOfRange(raw.size - ENTROPY_BYTES, raw.size) else raw
        return ByteArray(ENTROPY_BYTES).also { source.copyInto(it, ENTROPY_BYTES - source.size) }
    }

    companion object {
        private const val ENTROPY_BYTES = 16
        private const val WORD_COUNT = 12
        private const val WORDLIST_SIZE = 2048
        private const val ASSET = "bip39/english.txt"
        private val WORD_MASK = BigInteger.valueOf(0x7FF)
        private val WHITESPACE = Regex("\\s+")

        @Volatile
        private var cached: Bip39? = null

        fun from(context: Context): Bip39 = cached ?: synchronized(this) {
            cached ?: Bip39(readWords(context), AndroidAppStrings(context.applicationContext))
                .also { cached = it }
        }

        fun fromWords(words: List<String>, strings: AppStrings): Bip39 {
            require(words.size == WORDLIST_SIZE) {
                strings.get(R.string.mnemonic_wordlist_invalid, WORDLIST_SIZE)
            }
            return Bip39(words, strings)
        }

        private fun readWords(context: Context): List<String> =
            context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
