package com.hellfire.ass

import com.hellfire.ass.ui.settings.Licences
import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** Keeps the hand-written licence list in step with gradle/libs.versions.toml and the app's runtime dependencies. */
class LicencesTest {
    // Unit tests run in android/app.
    private val toml = File("../gradle/libs.versions.toml").readLines()
    private val build = File("build.gradle.kts").readText()

    private fun section(name: String) = toml.dropWhile { it.trim() != "[$name]" }.drop(1).takeWhile { !it.trim().startsWith("[") }.filter { it.contains("=") }
    private val versions = section("versions").associate { it.substringBefore("=").trim() to it.substringAfter("\"").substringBefore("\"") }
    private class Lib(val module: String, val version: String?)
    private val libs: Map<String, Lib> = section("libraries").associate { line ->
        val alias = line.substringBefore("=").trim().replace('-', '.')
        val module = Regex("""module\s*=\s*"([^"]+)"""").find(line)!!.groupValues[1]
        val version = Regex("""version\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)
            ?: Regex("""version\.ref\s*=\s*"([^"]+)"""").find(line)?.groupValues?.get(1)?.let { versions.getValue(it) }
        alias to Lib(module, version)
    }
    private val runtime: List<Lib> = Regex("""^\s*(?:implementation|api)\((?:platform\()?libs\.([A-Za-z0-9.]+)\)""", RegexOption.MULTILINE).findAll(build)
        .map { libs.getValue(it.groupValues[1]) }.toList()

    @Test fun `the parser sees the app's runtime dependencies`() {
        assertTrue(runtime.size > 25)
        assertTrue(runtime.any { it.module == "com.qualcomm.qti:qnn-runtime" })
        assertTrue(runtime.any { it.module == "org.bouncycastle:bcprov-jdk18on" })
        assertTrue(runtime.none { it.module.contains("junit") || it.module.contains("robolectric") || it.module.endsWith("-compiler") })
    }

    @Test fun `every runtime dependency has a licence entry with its current version`() {
        val covered = Licences.libraries.flatMap { l -> l.modules.map { it to l } }.toMap()
        for (lib in runtime) {
            val entry = covered[lib.module]
            assertNotNull("No licence entry for ${lib.module}", entry)
            if (lib.version != null) assertEquals("Licence entry version for ${lib.module}", lib.version, entry!!.version)
        }
    }

    @Test fun `no entry names a dependency the app no longer uses`() {
        val used = runtime.map { it.module }.toSet()
        for (entry in Licences.libraries) for (m in entry.modules) assertTrue("$m is listed but not a runtime dependency", m in used)
    }

    @Test fun `every licence text asset exists and the required ones are present`() {
        val assets = File("src/main/assets")
        for (entry in Licences.libraries + Licences.others) for (t in entry.texts) assertTrue("Missing asset $t", File(assets, t).length() > 500)
        val byName = (Licences.libraries + Licences.others).associateBy { it.name }
        val qnn = Licences.libraries.single { it.modules == listOf("com.qualcomm.qti:qnn-runtime") }
        assertEquals("2.53.0", qnn.version)
        assertTrue(qnn.texts.any { it.endsWith("NOTICE.txt") } && qnn.texts.any { it.contains("AI-Stack-License") })
        assertTrue(File(assets, qnn.texts.first { it.contains("AI-Stack-License") }).readText().contains("AI Stack License"))
        assertTrue(Licences.libraries.any { "com.google.ai.edge.litert:litert-npu-runtime-qualcomm" in it.modules && it.licence.startsWith("Apache") })
        assertTrue(Licences.libraries.any { "org.bouncycastle:bcprov-jdk18on" in it.modules && it.texts.isNotEmpty() })
        assertTrue(byName.keys.any { it.startsWith("Gemma") })
    }
}
