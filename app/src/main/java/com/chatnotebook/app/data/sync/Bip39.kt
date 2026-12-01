package com.chatnotebook.app.data.sync

import android.content.Context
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
internal class Bip39 private constructor(private val words: List<String>) {
    private val indexByWord: Map<String, Int> = words.withIndex().associate { it.value to it.index }

    fun generate(): Pair<List<String>, ByteArray> {
        val entropy = ByteArray(ENTROPY_BYTES).also { SecureRandom().nextBytes(it) }
        return encode(entropy) to entropy
    }

    fun encode(entropy: ByteArray): List<String> {
        require(entropy.size == ENTROPY_BYTES) { "熵长度必须为 16 字节" }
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
            return MnemonicValidation(parts.size, "需要 $WORD_COUNT 个助记词，当前 ${parts.size} 个")
        }
        var value = BigInteger.ZERO
        for ((position, word) in parts.withIndex()) {
            val index = indexByWord[word]
                ?: return MnemonicValidation(parts.size, "第 ${position + 1} 个单词不在 BIP39 英文词表中")
            value = value.shiftLeft(11).or(BigInteger.valueOf(index.toLong()))
        }
        val entropy = entropyOf(value)
        val expected = (MessageDigest.getInstance("SHA-256").digest(entropy)[0].toInt() shr 4) and 0xF
        val actual = value.and(BigInteger.valueOf(0xF)).toInt()
        entropy.fill(0)
        return if (actual == expected) {
            MnemonicValidation(parts.size, null)
        } else {
            MnemonicValidation(parts.size, "助记词校验位不正确，请检查单词与顺序")
        }
    }

    fun decodeOrThrow(input: String): ByteArray {
        val validation = validate(input)
        require(validation.valid) { validation.error ?: "助记词不正确" }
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
            cached ?: Bip39(readWords(context)).also { cached = it }
        }

        fun fromWords(words: List<String>): Bip39 {
            require(words.size == WORDLIST_SIZE) { "BIP39 词表必须包含 $WORDLIST_SIZE 个单词" }
            return Bip39(words)
        }

        private fun readWords(context: Context): List<String> =
            context.assets.open(ASSET).bufferedReader(Charsets.UTF_8).use { reader ->
                reader.readLines().map { it.trim() }.filter { it.isNotEmpty() }
            }
    }
}
