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

    @Test fun `render follows a changed time zone even when timestamp and language stay fixed`() {
        val utcMidnight = 1_800_057_600_000L  // 2027-01-16T00:00:00Z
        val zones = listOf("GMT-08:00", "GMT+08:00").map(java.util.TimeZone::getTimeZone)
        val renders = zones.map { zone ->
            val expected = DateFormat.getDateInstance(DateFormat.MEDIUM, Locale.ENGLISH).apply { timeZone = zone }
            val text = subscriptionExpiryText(
                utcMidnight, SubscriptionExpiryStatus.ACTIVE, WeaveLanguage.ENGLISH, zone = zone,
            )
            assertEquals(expected.format(Date(utcMidnight)) + " " + localizeWeaveText("到期", WeaveLanguage.ENGLISH), text)
            text
        }
        org.junit.Assert.assertNotEquals(renders.first(), renders.last())
    }

    private fun dateIn(locale: Locale) = DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(instant))
}
