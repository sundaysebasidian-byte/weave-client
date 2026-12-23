package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleSetEditingTest {
    private val adding = RuleSetEditing(null)
    private val editing = RuleSetEditing("a")

    @Test
    fun `a failed download keeps the editor open and marks the failure`() {
        assertEquals(RuleSetEditing(null, saveFailed = true), adding.afterSave(adding, saved = false))
        assertEquals(RuleSetEditing("a", saveFailed = true), editing.afterSave(editing, saved = false))
    }

    @Test
    fun `a saved set closes its editor, also after an earlier failure`() {
        assertNull(adding.afterSave(adding, saved = true))
        assertNull(editing.copy(saveFailed = true).afterSave(editing, saved = true))
    }

    @Test
    fun `a late result leaves another or closed editor alone`() {
        for (saved in listOf(true, false)) {
            assertNull((null as RuleSetEditing?).afterSave(editing, saved))
            assertEquals(RuleSetEditing("b"), RuleSetEditing("b").afterSave(editing, saved))
        }
    }
}
