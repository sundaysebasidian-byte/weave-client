package io.weave.client.core.diagnostics

/** Adjacent retained observations only, not a count of every physical handover or downtime. */
internal data class ObservedLinkChangeCount(val validated: Int = 0, val unvalidated: Int = 0, val unknown: Int = 0) {
    val total get() = validated + unvalidated + unknown
    fun plus(validation: LinkTimeline.Validation) = when (validation) {
        LinkTimeline.Validation.YES -> copy(validated = validated + 1)
        LinkTimeline.Validation.NO -> copy(unvalidated = unvalidated + 1)
        LinkTimeline.Validation.UNKNOWN -> copy(unknown = unknown + 1)
    }
}
internal data class ObservedLinkChanges(val wifiToMobile: ObservedLinkChangeCount = ObservedLinkChangeCount(),
    val mobileToWifi: ObservedLinkChangeCount = ObservedLinkChangeCount())

internal fun linkObservedChanges(rows: List<LinkTimeline.Entry>): ObservedLinkChanges {
    var forward = ObservedLinkChangeCount()
    var reverse = ObservedLinkChangeCount()
    var previous: LinkTimeline.Entry? = null
    for (row in rows) {
        val old = previous
        if (old != null && row.minute >= old.minute) {
            if (old.transport == LinkTimeline.Transport.WIFI && row.transport == LinkTimeline.Transport.CELLULAR)
                forward = forward.plus(row.validation)
            else if (old.transport == LinkTimeline.Transport.CELLULAR && row.transport == LinkTimeline.Transport.WIFI)
                reverse = reverse.plus(row.validation)
        }
        // Do not pass through OTHER, VPN_ONLY, MULTIPLE or NO_DEFAULT.
        previous = row
    }
    return ObservedLinkChanges(forward, reverse)
}
