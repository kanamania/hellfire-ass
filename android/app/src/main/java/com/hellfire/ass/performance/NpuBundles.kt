package com.hellfire.ass.performance

/**
 * Which Snapdragon chips have which Hexagon HTP version (from the LiteRT Qualcomm `supported_soc.csv`), and when a bundle compiled for one chip is
 * tried on another. A bundle is compiled for one chip; Google documents "download the model for your SoC", so a bundle of a different chip is
 * never more than a compatibility attempt. Chips not listed here are unknown: [choose] treats an SM chip newer than SM8850 as a newer phone and
 * every other unknown chip as unsupported.
 */
object NpuBundles {
    enum class Fit { EXACT, COMPATIBILITY_ATTEMPT }

    data class Choice(val bundleSoc: String, val fit: Fit)

    /** Hexagon HTP version per chip. SM8845P shares SM8845's QNN SoC id (97), so it is treated as SM8845. No chip is known for HTP v85, which qnn-runtime 2.50.0 does not contain anyway. */
    private val hexagonVersion = mapOf(
        "SM8350" to 68, "SM8450" to 69, "SM8475" to 69, "SM8550" to 73, "SM8650" to 75, "SM8750" to 79,
        "SM8845" to 81, "SM8850" to 81,
    )

    /** HTP versions whose libraries (libQnnHtpV*Stub/Skel) the app ships: v79 for the owner's SM8750 and v81, the newest in qnn-runtime 2.50.0 (the QAIRT bundles are compiled with). */
    private val shippedHexagon = setOf(79, 81)

    private const val NEWEST_KNOWN = "SM8850"

    /** A bundle of a different chip that is worth trying on this one, with a known upstream failure (google-ai-edge/LiteRT issue 7516). */
    private val knownFailingAttempt = mapOf("SM8845" to "SM8850")

    private val chip = Regex("""SM\d{4}P?""")

    /** The chip named in a bundle file name such as `Gemma3-1B-IT_q4_ekv1280_sm8750.litertlm`, or null. */
    fun socFromFileName(name: String?): String? =
        name?.let { Regex("""(?<![A-Za-z0-9])sm\d{4}(?![A-Za-z0-9])""", RegexOption.IGNORE_CASE).find(it) }?.value?.uppercase()

    /** Upper case, trimmed, with SM8845P folded into SM8845; null when it is not an SM-series chip name. */
    private fun normalize(soc: String?): String? =
        soc?.trim()?.uppercase()?.takeIf { chip.matches(it) }?.let { if (it == "SM8845P") "SM8845" else it }

    private fun number(soc: String) = soc.drop(2).take(4).toInt()

    /** The Hexagon HTP version of a known chip, or null. */
    fun hexagon(deviceSoc: String?): Int? = normalize(deviceSoc)?.let { hexagonVersion[it] }

    /** The bundle to prefer on this phone: the phone's own chip when its HTP libraries are shipped; for an unknown chip newer than SM8850 the SM8850 bundle as an attempt. */
    fun choose(deviceSoc: String?): Choice? {
        val device = normalize(deviceSoc) ?: return null
        val version = hexagonVersion[device]
        return when {
            version != null -> if (version in shippedHexagon) Choice(device, Fit.EXACT) else null
            number(device) > number(NEWEST_KNOWN) -> Choice(NEWEST_KNOWN, Fit.COMPATIBILITY_ATTEMPT)
            else -> null
        }
    }

    /** False for an SM chip whose HTP libraries are not shipped (a known older chip, or an unknown one not newer than SM8850); anything else defers to [choose]. */
    fun htpLibrariesShipped(deviceSoc: String?): Boolean {
        val device = normalize(deviceSoc) ?: return true
        return hexagonVersion[device]?.let { it in shippedHexagon } ?: (number(device) > number(NEWEST_KNOWN))
    }

    /** How [bundleSoc] relates to this phone, or null when it must not be tried. */
    fun fit(bundleSoc: String, deviceSoc: String?): Fit? {
        val choice = choose(deviceSoc) ?: return null
        val bundle = bundleSoc.trim().uppercase()
        return when {
            bundle == choice.bundleSoc -> choice.fit
            knownFailingAttempt[normalize(deviceSoc)] == bundle -> Fit.COMPATIBILITY_ATTEMPT
            else -> null
        }
    }

    /** True when trying [bundleSoc] on this phone is known to fail upstream, so the screen says so. */
    fun hasKnownUpstreamFailure(bundleSoc: String, deviceSoc: String?): Boolean =
        knownFailingAttempt[normalize(deviceSoc)] == bundleSoc.trim().uppercase()
}
