package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RuleSetEditingTest {
    private val adding = RuleSetEditing(null)
    private val editing = RuleSetEditing("a")

    @Test
    fun `a failed download keeps the editor open and marks the failure`() {
        val add = adding.beginSave()
        val edit = editing.beginSave()
        assertEquals(adding.copy(saveFailed = true), add.afterSave(add, saved = false))
        assertEquals(editing.copy(saveFailed = true), edit.afterSave(edit, saved = false))
    }

    @Test
    fun `a saved set closes its editor, also after an earlier failure`() {
        val add = adding.beginSave()
        val retry = editing.copy(saveFailed = true).beginSave()
        assertNull(add.afterSave(add, saved = true))
        assertNull(retry.afterSave(retry, saved = true))
    }

    @Test
    fun `a late result leaves another or closed editor alone`() {
        val submitted = editing.beginSave()
        val other = RuleSetEditing("b")
        for (saved in listOf(true, false)) {
            assertNull((null as RuleSetEditing?).afterSave(submitted, saved))
            assertEquals(other, other.afterSave(submitted, saved))
            val reopened = RuleSetEditing("a")
            assertEquals(reopened, reopened.afterSave(submitted, saved))
        }
    }

    @Test fun lateDuplicateDoesNotFinishASecondSubmissionOrReopenedAdd() {
        val first = adding.beginSave()
        val failed = first.afterSave(first, false)!!
        assertEquals(failed, failed.afterSave(first, true))
        val retry = failed.beginSave()
        assertEquals(retry, retry.afterSave(first, true))
        assertEquals(retry, retry.afterSave(first, false))
        val reopened = RuleSetEditing(null)
        assertEquals(reopened, reopened.afterSave(first, true))
        assertNull(retry.afterSave(retry,true))
    }
}
