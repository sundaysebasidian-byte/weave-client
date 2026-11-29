package io.weave.client.ui

import io.weave.client.domain.WeaveLanguage
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class SubscriptionExpiryDisplayTest {
    private val instant = 1_800_000_000_000L
    private val spanish = Locale.forLanguageTag("es-MX")

    @Test fun `explicit display locale controls both date format and expiry copy`() {
        val copy = StagedComposeLocale("es-MX", mapOf("即将到期" to "Vence pronto"))
        assertEquals(
            "${dateIn(spanish)} Vence pronto",
            subscriptionExpiryText(instant, SubscriptionExpiryStatus.EXPIRING_SOON, WeaveLanguage.ENGLISH, staged = copy),
        )
    }

    @Test fun `built-in locale remains the fallback with each expiry state`() {
        val language = WeaveLanguage.JAPANESE
        val date = dateIn(Locale.JAPANESE)
        val states = mapOf(
            SubscriptionExpiryStatus.ACTIVE to "到期",
            SubscriptionExpiryStatus.EXPIRING_SOON to "即将到期",
            SubscriptionExpiryStatus.EXPIRED to "已到期",
        )
        for ((expiry, source) in states) assertEquals(
            "$date ${localizeWeaveText(source, language)}",
            subscriptionExpiryText(instant, expiry, language),
        )
    }

    private fun dateIn(locale: Locale) = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(instant))
}
