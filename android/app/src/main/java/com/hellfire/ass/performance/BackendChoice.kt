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
    private const val BUNDLE_SOC = "installed_bundle_soc"
    private const val NPU_LOADING = "npu_loading"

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
            "NPU" -> if (npuUsable && "NPU" !in failed) listOf("NPU", "CPU") else listOf("CPU")
            else -> listOf(choice, "CPU")
        }
        return wanted.distinct()
    }

    /** Why NPU cannot be tried. [english] feeds diagnostics; the settings screen shows a translated string per case. */
    enum class NpuBlocker(val english: String) {
        NO_DISPATCH_LIBRARY("This build has no Qualcomm LiteRT dispatch library (libLiteRtDispatch_Qualcomm), so the LiteRT-LM runtime cannot reach the NPU."),
        NO_QNN_RUNTIME("The Qualcomm QNN HTP libraries (libQnnHtp and a Hexagon skel) are missing from this install."),
        NO_HTP_FOR_CHIP("The HTP libraries for this chip are not included in this build (only Hexagon HTP v79 and v81 chips: Snapdragon 8 Elite / SM8750, 8 Gen 5 / SM8845 and 8 Elite Gen 5 / SM8850)."),
        NOT_NPU_BUNDLE("The installed model is not an NPU-compiled bundle (no Snapdragon chip in its file name)."),
        SOC_MISMATCH("The installed NPU bundle targets a different chip than this phone reports."),
    }

    /** Null when NPU can be tried. A bundle of another chip that [NpuBundles.fit] allows passes here as a compatibility attempt; loading may still fail. */
    fun npuBlocker(dispatchLibraryPresent: Boolean, qnnRuntimePresent: Boolean, bundleSoc: String?, deviceSoc: String?): NpuBlocker? = when {
        !dispatchLibraryPresent -> NpuBlocker.NO_DISPATCH_LIBRARY
        !qnnRuntimePresent -> NpuBlocker.NO_QNN_RUNTIME
        !NpuBundles.htpLibrariesShipped(deviceSoc) -> NpuBlocker.NO_HTP_FOR_CHIP
        bundleSoc == null -> NpuBlocker.NOT_NPU_BUNDLE
        NpuBundles.fit(bundleSoc, deviceSoc) == null -> NpuBlocker.SOC_MISMATCH
        else -> null
    }

    fun deviceSoc(): String? = if (Build.VERSION.SDK_INT >= 31) Build.SOC_MODEL.takeIf { it.isNotBlank() && it != Build.UNKNOWN } else null

    /** The chip named by the installed model's file name when it was imported; null for ordinary CPU/GPU models. */
    fun installedBundleSoc(context: Context): String? = context.getSharedPreferences(PREFS, 0).getString(BUNDLE_SOC, null)

    fun setInstalledBundleSoc(context: Context, soc: String?) {
        context.getSharedPreferences(PREFS, 0).edit().apply { if (soc == null) remove(BUNDLE_SOC) else putString(BUNDLE_SOC, soc) }.apply()
    }

    /** Whether the installed bundle is an exact match or a compatibility attempt on this phone; null when no NPU bundle fits. */
    fun bundleFit(context: Context): NpuBundles.Fit? = installedBundleSoc(context)?.let { NpuBundles.fit(it, deviceSoc()) }

    private fun nativeLibraries(context: Context): List<String> =
        context.applicationInfo.nativeLibraryDir?.let { File(it).listFiles() }.orEmpty().map { it.name }

    fun blocker(context: Context): NpuBlocker? {
        val libraries = nativeLibraries(context)
        return npuBlocker("libLiteRtDispatch_Qualcomm.so" in libraries,
            "libQnnHtp.so" in libraries && libraries.any { it.startsWith("libQnnHtpV") && it.endsWith("Skel.so") }, installedBundleSoc(context), deviceSoc())
    }

    /**
     * A bad NPU bundle should fail with an exception, but a native crash would kill the process. The marker is written before the load and removed
     * after it, so a marker left behind means the process died during the load. [settleInterruptedNpuLoad] turns that into a recorded failure.
     */
    fun markNpuLoading(context: Context, fileKey: String) { context.getSharedPreferences(PREFS, 0).edit().putString(NPU_LOADING, fileKey).commit() }

    fun clearNpuLoading(context: Context) { context.getSharedPreferences(PREFS, 0).edit().remove(NPU_LOADING).commit() }

    fun settleInterruptedNpuLoad(context: Context, fileKey: String) {
        val prefs = context.getSharedPreferences(PREFS, 0)
        val marked = prefs.getString(NPU_LOADING, null) ?: return
        val edit = prefs.edit().remove(NPU_LOADING)
        if (marked == fileKey) edit.putString("backend_failed_NPU", "$fileKey|interrupted").putString("backend_last_fallback", "NPU load ended the app process")
        edit.commit()
    }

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
        edit.remove(NPU_LOADING).remove("backend_last_fallback").apply()
    }

    fun lastFallback(context: Context): String = context.getSharedPreferences(PREFS, 0).getString("backend_last_fallback", "").orEmpty()
}
