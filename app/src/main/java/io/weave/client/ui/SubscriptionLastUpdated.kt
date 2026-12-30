package io.weave.client.ui

import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Saved source revision timestamp, not a fresh network probe or an expiry prediction. */
internal fun subscriptionLastUpdatedText(timestamp: Long?, nowMillis: Long, languageTag: String, zone: TimeZone): String? {
    val at = timestamp?.takeIf { it > 0 && it <= nowMillis } ?: return null
    return DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT, Locale.forLanguageTag(languageTag))
        .apply { timeZone = zone }.format(Date(at))
}
