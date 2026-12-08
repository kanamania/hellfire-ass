package com.hellfire.ass.performance

import android.content.Context
import android.os.Build
import java.io.File

/** What the owner chose for the language model backend, and why NPU is or is not offered. No prompt text is stored here. */
object BackendChoice {
    const val AUTO = "AUTO"
    val options = listOf(AUTO, "CPU", "GPU", "NPU")
    private const val PREFS = "performance"
    private const val CHOICE = "backend_choice"

    fun choice(context: Context): String =
        context.getSharedPreferences(PREFS, 0).getString(CHOICE, AUTO).takeIf { it in options } ?: AUTO

    fun setChoice(context: Context, value: String) {
        require(value in options)
        context.getSharedPreferences(PREFS, 0).edit().putString(CHOICE, value).apply()
    }

    /** Backends to try in order. CPU is always last, so a failed accelerator never leaves the owner without an answer. */
    fun attempts(choice: String, npuUsable: Boolean, failed: Set<String> = emptySet()): List<String> {
        val wanted = when (choice) {
            AUTO -> listOf("NPU", "GPU", "CPU").filter { it != "NPU" || npuUsable }.filter { it == "CPU" || it !in failed }
            "NPU" -> if (npuUsable) listOf("NPU", "CPU") else listOf("CPU")
            else -> listOf(choice, "CPU")
        }
        return wanted.distinct()
    }

    /** Why NPU cannot be tried. [english] feeds diagnostics; the settings screen shows a translated string per case. */
    enum class NpuBlocker(val english: String) {
        NO_DISPATCH_LIBRARY("This build ships no Qualcomm NPU dispatch library, so the LiteRT-LM runtime cannot reach the NPU."),
        NOT_NPU_BUNDLE("The installed model is not an NPU-compiled bundle."),
        SOC_MISMATCH("The installed NPU bundle targets a different chip than this phone reports."),
    }

    /** Null when NPU can be tried. */
    fun npuBlocker(dispatchLibraryPresent: Boolean, bundleSoc: String?, deviceSoc: String?): NpuBlocker? = when {
        !dispatchLibraryPresent -> NpuBlocker.NO_DISPATCH_LIBRARY
        bundleSoc == null -> NpuBlocker.NOT_NPU_BUNDLE
        !socMatches(bundleSoc, deviceSoc) -> NpuBlocker.SOC_MISMATCH
        else -> null
    }

    fun socMatches(bundleSoc: String, deviceSoc: String?): Boolean =
        !deviceSoc.isNullOrBlank() && bundleSoc.trim().equals(deviceSoc.trim(), ignoreCase = true)

    fun deviceSoc(): String? = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN } else null

    /** No catalog bundle is NPU-compiled for a phone chip yet, so no installed model declares an SoC. */
    fun installedBundleSoc(): String? = null

    private fun dispatchLibraryPresent(context: Context): Boolean =
        context.applicationInfo.nativeLibraryDir?.let { File(it).listFiles() }.orEmpty().any { it.name.startsWith("libLiteRtDispatch") }

    fun blocker(context: Context): NpuBlocker? = npuBlocker(dispatchLibraryPresent(context), installedBundleSoc(), deviceSoc())

    /** Reasons recorded when a backend failed to load or run on this model file. Backend names and exception types only. */
    fun recordFailure(context: Context, backend: String, fileKey: String, error: Throwable) {
        context.getSharedPreferences(PREFS, 0).edit()
            .putString("backend_failed_$backend", "$fileKey|${error.javaClass.simpleName}")
            .putString("backend_last_fallback", "$backend failed (${error.javaClass.simpleName})")
            .apply()
    }

    fun failedFor(context: Context, fileKey: String): Set<String> {
        val prefs = context.getSharedPreferences(PREFS, 0)
        return options.filter { prefs.getString("backend_failed_$it", "").orEmpty().startsWith("$fileKey|") }.toSet()
    }

    /** Choosing a backend again, or importing a new model, gives every backend another try. */
    fun clearFailures(context: Context) {
        val edit = context.getSharedPreferences(PREFS, 0).edit()
        options.forEach { edit.remove("backend_failed_$it") }
        edit.remove("backend_last_fallback").apply()
    }

    fun lastFallback(context: Context): String = context.getSharedPreferences(PREFS, 0).getString("backend_last_fallback", "").orEmpty()
}
