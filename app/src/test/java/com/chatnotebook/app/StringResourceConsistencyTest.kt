package com.chatnotebook.app

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element

/** 校验 values、values-zh、values-ja 三套字符串资源的键与格式化占位符保持一致。 */
class StringResourceConsistencyTest {

    private data class Entry(val name: String, val value: String, val translatable: Boolean)

    private fun parse(directory: String): Map<String, Entry> {
        val dir = File("src/main/res/$directory")
        assertTrue("missing directory $directory", dir.isDirectory)
        val files = dir.listFiles { file -> file.isFile && file.name.startsWith("strings") && file.extension == "xml" }
            ?: emptyArray()
        assertTrue("no strings xml in $directory", files.isNotEmpty())
        val result = mutableMapOf<String, Entry>()
        val factory = DocumentBuilderFactory.newInstance()
        for (file in files) {
            val document = factory.newDocumentBuilder().parse(file)
            val nodes = document.getElementsByTagName("string")
            for (index in 0 until nodes.length) {
                val element = nodes.item(index) as Element
                val name = element.getAttribute("name")
                val translatable = element.getAttribute("translatable").ifEmpty { "true" } != "false"
                result[name] = Entry(name, element.textContent, translatable)
            }
        }
        return result
    }

    private fun placeholderKey(value: String): String =
        Regex("%(?:\\d+\\$)?[a-zA-Z%]")
            .findAll(value)
            .map { it.value }
            .sorted()
            .joinToString(",")

    @Test
    fun `all locales expose the same translatable keys`() {
        val base = parse("values").filterValues { it.translatable }.keys
        val chinese = parse("values-zh").filterValues { it.translatable }.keys
        val japanese = parse("values-ja").filterValues { it.translatable }.keys
        assertEquals("values-zh keys differ", base, chinese)
        assertEquals("values-ja keys differ", base, japanese)
    }

    @Test
    fun `format placeholders match across locales`() {
        val base = parse("values").filterValues { it.translatable }
        val chinese = parse("values-zh")
        val japanese = parse("values-ja")
        for ((name, entry) in base) {
            val expected = placeholderKey(entry.value)
            assertEquals("placeholder mismatch for $name (zh)", expected, placeholderKey(chinese.getValue(name).value))
            assertEquals("placeholder mismatch for $name (ja)", expected, placeholderKey(japanese.getValue(name).value))
        }
    }
}