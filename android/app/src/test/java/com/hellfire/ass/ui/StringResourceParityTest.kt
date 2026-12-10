package com.hellfire.ass.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Every English string has a Swahili one with the same format placeholders, so a translation cannot crash at runtime. */
class StringResourceParityTest {
    private val res = File("src/main/res")
    private val entry = Regex("""<string name="([^"]+)"[^>]*>(.*?)</string>""", RegexOption.DOT_MATCHES_ALL)
    private val placeholder = Regex("""%\d+\$[sd]""")

    private fun load(dir: String) = res.resolve(dir).listFiles { f -> f.name.endsWith(".xml") }.orEmpty()
        .flatMap { f -> entry.findAll(f.readText()).map { it.groupValues[1] to it.groupValues[2] }.toList() }.toMap()

    @Test fun swahiliPolishStringsMatchEnglishPlaceholders() {
        val en = load("values")
        val sw = load("values-sw")
        val polish = res.resolve("values/ui_polish_strings.xml").readText()
        val keys = entry.findAll(polish).map { it.groupValues[1] }.toList()
        assertTrue(keys.size > 500)
        for (key in keys) {
            assertTrue("missing sw: $key", key in sw)
            assertEquals(key, placeholder.findAll(en.getValue(key)).map { it.value }.toSet(), placeholder.findAll(sw.getValue(key)).map { it.value }.toSet())
        }
    }
}
