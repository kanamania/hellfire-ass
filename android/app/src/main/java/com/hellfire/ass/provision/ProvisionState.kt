package com.hellfire.ass.provision

enum class StepStatus { PENDING, RUNNING, OK, SKIPPED, FAILED }
data class StepState(val name: String, val status: StepStatus = StepStatus.PENDING, val message: String = "")

data class ProvisionState(
    val steps: List<StepState> = ProvisionFlow.allSteps.map { StepState(it) },
    val log: List<String> = emptyList(),
    val warnings: List<String> = emptyList(),
    val finished: Boolean = false,
    val error: String? = null,
) {
    fun step(name: String, status: StepStatus, message: String = "") =
        copy(steps = steps.map { if (it.name == name) StepState(name, status, message) else it })
    /** Applies one `HF-STEP <name> <ok|skip|fail> <message>` line; other lines are ignored. */
    fun applyHfStep(line: String): ProvisionState {
        val parts = line.trim().split(' ', limit = 4)
        if (parts.size < 3 || parts[0] != "HF-STEP" || steps.none { it.name == parts[1] }) return this
        val status = when (parts[2]) { "ok" -> StepStatus.OK; "skip" -> StepStatus.SKIPPED; "fail" -> StepStatus.FAILED; else -> return this }
        return step(parts[1], status, parts.getOrElse(3) { "" })
    }
}

/** Hides secrets from the on-screen log: exact values the app knows, and anything that looks like KEY=value for a secret key. */
class Redactor {
    private val known = mutableSetOf<String>()
    private val assignment = Regex("(?i)\\b([A-Z0-9_]*(TOKEN|SECRET|KEY|PASSWORD|HASH|PASS)[A-Z0-9_]*)=\\S+")
    fun hide(value: String?) { if (value != null && value.length >= 4) known += value }
    fun apply(line: String): String {
        var out = line
        known.forEach { out = out.replace(it, "***") }
        return assignment.replace(out) { "${it.groupValues[1]}=***" }
    }
}
