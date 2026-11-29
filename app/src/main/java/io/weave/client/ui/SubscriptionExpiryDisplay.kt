package io.weave.client.ui

import io.weave.client.domain.WeaveLanguage
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Render date punctuation and the adjacent status in the same active app language. */
internal fun subscriptionExpiryText(
    timestamp: Long,
    expiry: SubscriptionExpiryStatus,
    language: WeaveLanguage,
    staged: StagedComposeLocale? = null,
    released: ReleasedAppCopy? = null,
    zone: TimeZone = TimeZone.getDefault(),
): String {
    val label = when (expiry) {
        SubscriptionExpiryStatus.EXPIRED -> "已到期"
        SubscriptionExpiryStatus.EXPIRING_SOON -> "即将到期"
        else -> "到期"
    }
    val locale = Locale.forLanguageTag(staged?.languageTag ?: released?.renderer?.languageTag ?: language.localeTag)
    val date = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).apply { timeZone = zone }.format(Date(timestamp))
    return "$date ${resolveAppOwnedCopy(label, language, staged, released)}"
}
