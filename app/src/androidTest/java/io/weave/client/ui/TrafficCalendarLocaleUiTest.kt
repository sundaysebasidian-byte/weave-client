package io.weave.client.ui

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.ui.theme.WeaveTheme
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.util.Locale
import org.junit.Rule
import org.junit.Test

class TrafficCalendarLocaleUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun trafficWeekLayoutFollowsAppResourcesNotSystemLanguage() {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        fun config(locale: Locale) = Configuration(app.resources.configuration).apply { setLocale(locale) }
        val system = config(Locale.US)
        val russian = Locale.forLanguageTag("ru-RU")
        val englishResources = app.createConfigurationContext(system).resources
        val russianResources = app.createConfigurationContext(config(russian)).resources
        val resources = mutableStateOf(englishResources)
        val day = LocalDate.of(2026, 3, 1).toEpochDay()
        val totals = mapOf(day to TrafficCount(down = 100))
        compose.setContent {
            CompositionLocalProvider(LocalConfiguration provides system, LocalResources provides resources.value) {
                WeaveTheme { TrafficCalendar(totals, emptyList()) }
            }
        }
        val header = compose.onNodeWithTag("traffic-week-start")
        header.assertTextEquals(DayOfWeek.SUNDAY.getDisplayName(TextStyle.NARROW_STANDALONE, Locale.US))
        compose.runOnIdle { resources.value = russianResources }
        header.assertTextEquals(DayOfWeek.MONDAY.getDisplayName(TextStyle.NARROW_STANDALONE, russian))
    }
}
