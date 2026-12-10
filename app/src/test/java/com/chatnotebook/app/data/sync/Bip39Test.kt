package com.chatnotebook.app.data.sync

import com.chatnotebook.app.data.AndroidAppStrings
import java.security.MessageDigest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26])
class Bip39Test {
    private val words: List<String> by lazy {
        RuntimeEnvironment.getApplication().assets
            .open("bip39/english.txt")
            .bufferedReader(Charsets.UTF_8)
            .use { reader -> reader.readLines().map { it.trim() }.filter { it.isNotEmpty() } }
    }
    private val bip39 by lazy {
        Bip39.fromWords(words, AndroidAppStrings(RuntimeEnvironment.getApplication()))
    }

    @Test fun wordlistMatchesOfficialEnglishList() {
        assertEquals(2048, words.size)
        assertEquals(words.size, words.toSet().size)
        assertTrue(words.all { it == it.lowercase() && it.isNotBlank() })
        assertEquals("abandon", words.first())
        assertEquals("zoo", words.last())
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(words.joinToString("\n", postfix = "\n").toByteArray())
            .joinToString("") { "%02x".format(it) }
        assertEquals("2f5eed53a4727b4bf8880d8f3f199efc90e58503646d9ff8eff3a2ed3b24dbda", digest)
    }

    @Test fun knownVectorsEncodeAndDecode() {
        val zero = ByteArray(16)
        assertEquals(
            listOf("abandon", "abandon", "abandon", "abandon", "abandon", "abandon",
                "abandon", "abandon", "abandon", "abandon", "abandon", "about"),
            bip39.encode(zero),
        )
        assertEquals(zero.toList(), bip39.decodeOrThrow(bip39.encode(zero).joinToString(" ")).toList())

        val sevenF = ByteArray(16) { 0x7F }
        assertEquals(
            listOf("legal", "winner", "thank", "year", "wave", "sausage",
                "worth", "useful", "legal", "winner", "thank", "yellow"),
            bip39.encode(sevenF),
        )
        assertEquals(sevenF.toList(), bip39.decodeOrThrow(bip39.encode(sevenF).joinToString(" ")).toList())

        val ff = ByteArray(16) { 0xFF.toByte() }
        assertEquals(
            listOf("zoo", "zoo", "zoo", "zoo", "zoo", "zoo",
                "zoo", "zoo", "zoo", "zoo", "zoo", "wrong"),
            bip39.encode(ff),
        )
    }

    @Test fun acceptsCaseAndWhitespace() {
        val phrase = bip39.encode(ByteArray(16) { 3.toByte() }).joinToString("\n").uppercase()
        assertTrue(bip39.validate("  $phrase  ").valid)
    }

    @Test fun rejectsWrongWordCountChecksumAndUnknownWord() {
        val valid = bip39.encode(ByteArray(16) { 5.toByte() })
        val insufficient = bip39.validate(valid.take(11).joinToString(" "))
        assertFalse(insufficient.valid)
        assertTrue(insufficient.error.orEmpty().contains("12"))

        val unknown = bip39.validate((valid.dropLast(1) + "notaword").joinToString(" "))
        assertFalse(unknown.valid)

        val fixed = bip39.validate(
            "abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon abandon",
        )
        assertFalse(fixed.valid)
        assertTrue(fixed.error.orEmpty().contains("校验位"))
    }

    @Test fun decodeRejectsInvalidPhrase() {
        assertThrows(IllegalArgumentException::class.java) {
            bip39.decodeOrThrow("abandon abandon abandon")
        }
    }
}
