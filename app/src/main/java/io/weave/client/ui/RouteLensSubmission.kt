package io.weave.client.ui

import io.weave.client.core.diagnostics.RouteLensResult

internal sealed interface RouteLensSubmission {
    data class Invalid(val message: String) : RouteLensSubmission
    data class Explained(val result: RouteLensResult) : RouteLensSubmission
}

private const val MAX_PORT_DIGITS = 5

/** Trim surrounding paste whitespace without changing the digits or hiding overflow. */
internal fun capRouteLensPortDraft(input: String): String =
    input.trim().take(MAX_PORT_DIGITS + 1)

/** Each click replaces the previous answer or error; invalid drafts never run the evaluator. */
internal fun submitRouteLens(
    domain: String,
    port: String,
    evaluate: (Int) -> RouteLensResult,
): RouteLensSubmission {
    val parsedPort = port.takeIf { it.length in 1..MAX_PORT_DIGITS && it.all { digit -> digit in '0'..'9' } }
        ?.toIntOrNull()
    return when {
        domain.isBlank() -> RouteLensSubmission.Invalid("请输入域名")
        parsedPort == null || parsedPort !in 1..65535 -> RouteLensSubmission.Invalid("端口必须为 1–65535")
        else -> RouteLensSubmission.Explained(evaluate(parsedPort))
    }
}
