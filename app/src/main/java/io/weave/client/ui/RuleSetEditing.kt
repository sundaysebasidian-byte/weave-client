package io.weave.client.ui

/** The open rule set editor. A null [setId] adds a new set. */
internal data class RuleSetEditing(val setId: String?, val saveFailed: Boolean = false)

/**
 * A download can fail long after the button was pressed. The editor then stays open with what was
 * typed; a result for an editor that was closed or replaced meanwhile changes nothing.
 */
internal fun RuleSetEditing?.afterSave(submitted: RuleSetEditing, saved: Boolean): RuleSetEditing? = when {
    this == null || setId != submitted.setId -> this
    saved -> null
    else -> copy(saveFailed = true)
}
