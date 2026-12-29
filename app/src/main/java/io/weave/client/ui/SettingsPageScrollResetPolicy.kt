package io.weave.client.ui

/**
 * The explicit category selection already reset the vertical list. A later pager
 * settlement must not overwrite a new vertical scroll. A direct pager gesture
 * or a different page chosen after that navigation has finished still resets.
 *
 * All events are serialized on the owning Settings composition's UI dispatcher.
 */
internal class SettingsPageScrollResetPolicy {
    private var nextOwner = 0L
    private var pendingPage: Int? = null
    private var suppressIntermediate = false

    fun requested(page: Int, alreadySettled: Boolean): Long {
        pendingPage = page
        suppressIntermediate = !alreadySettled
        return ++nextOwner
    }

    fun finished(owner: Long, settledPage: Int) {
        if (owner != nextOwner || pendingPage == null) return
        // There may still be an unconsumed settlement for the completed/canceled
        // navigation. Do not suppress a different page selected later.
        pendingPage = settledPage
        suppressIntermediate = false
    }

    fun userNavigationStarted() {
        pendingPage = null
        suppressIntermediate = false
    }

    fun shouldResetOnSettled(page: Int, currentSettledPage: Int): Boolean {
        // A queued emission may precede a newer request/settlement.
        if (page != currentSettledPage) return false
        val requestedPage = pendingPage ?: return true
        if (page == requestedPage) {
            userNavigationStarted()
            return false
        }
        if (suppressIntermediate) return false
        userNavigationStarted()
        return true
    }
}
