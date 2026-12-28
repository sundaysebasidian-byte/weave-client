package io.weave.client.ui

/** The open rule set editor. A null [setId] adds a new set. */
internal data class RuleSetEditing(
    val setId: String?, val saveFailed: Boolean = false,
    internal val session: Any = Any(), internal val submission: Any? = null,
) {
    fun beginSave() = copy(saveFailed = false, submission = Any())
}

/**
 * A download can fail long after the button was pressed. The editor then stays open with what was
 * typed; a result for an editor that was closed or replaced meanwhile changes nothing.
 */
internal fun RuleSetEditing?.afterSave(submitted: RuleSetEditing, saved: Boolean): RuleSetEditing? = when {
    this == null || setId != submitted.setId || session !== submitted.session ||
        submitted.submission == null || submission !== submitted.submission -> this
    saved -> null
    else -> copy(saveFailed = true, submission = null)
}
