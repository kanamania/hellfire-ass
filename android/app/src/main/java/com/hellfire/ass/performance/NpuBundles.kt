package com.hellfire.ass.performance

/**
 * Snapdragon flagship chips that have a published NPU-compiled LiteRT-LM bundle, oldest to newest.
 * A bundle is compiled for one chip (one Hexagon HTP architecture). Google documents "download the model for your SoC" and does not say
 * an older chip's bundle runs on a newer chip, so a bundle of an older chip on a newer phone is only a compatibility attempt.
 */
object NpuBundles {
    enum class Fit { EXACT, COMPATIBILITY_ATTEMPT }

    data class Choice(val bundleSoc: String, val fit: Fit)

    val flagships = listOf("SM8550", "SM8650", "SM8750", "SM8850")

    private val soc = Regex("""SM(\d{4})""", RegexOption.IGNORE_CASE)

    /** The chip named in a bundle file name such as `Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm`, or null. */
    fun socFromFileName(name: String?): String? =
        name?.let { Regex("""(?<![A-Za-z0-9])sm\d{4}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE).find(it) }?.value?.uppercase()

    /** Exact match first. A Snapdragon SM-series chip newer than every known flagship is offered the newest previous bundle. Anything else gets none. */
    fun choose(deviceSoc: String?): Choice? {
        val device = deviceSoc?.trim()?.uppercase()?.takeIf { soc.matches(it) } ?: return null
        if (device in flagships) return Choice(device, Fit.EXACT)
        val newer = device.drop(2).toInt() > flagships.last().drop(2).toInt()
        return if (newer) Choice(flagships.last(), Fit.COMPATIBILITY_ATTEMPT) else null
    }

    /** False for a Snapdragon SM chip older than the first one whose Hexagon HTP libraries the app ships (SM8850, v81); anything else defers to [choose]. */
    fun htpLibrariesShipped(deviceSoc: String?): Boolean {
        val device = deviceSoc?.trim()?.uppercase()?.takeIf { soc.matches(it) } ?: return true
        return device.drop(2).toInt() >= flagships.last().drop(2).toInt()
    }

    /** How [bundleSoc] relates to this phone, or null when it must not be tried. */
    fun fit(bundleSoc: String, deviceSoc: String?): Fit? =
        choose(deviceSoc)?.takeIf { it.bundleSoc.equals(bundleSoc.trim(), ignoreCase = true) }?.fit
}
