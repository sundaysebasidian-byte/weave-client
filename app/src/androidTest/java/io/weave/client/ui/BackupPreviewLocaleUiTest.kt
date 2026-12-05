package io.weave.client.ui

import android.content.res.Configuration
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.WeaveLanguage
import io.weave.client.transfer.BackupPreview
import io.weave.client.ui.theme.WeaveTheme
import java.text.DateFormat
import java.util.Date
import java.util.Locale
import org.junit.Rule
import org.junit.Test

class BackupPreviewLocaleUiTest {
    @get:Rule val compose = createComposeRule()

    @Test fun summaryCountsUseTheActiveVerifiedCatalog() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val copy = context.assets.open("weave-locales/es-MX.jsonl").use { ReleasedAppCopy.load("es-MX", it) }
        val locale = Locale.forLanguageTag("es-MX")
        val resources = context.createConfigurationContext(Configuration(context.resources.configuration).apply {
            setLocale(locale)
        }).resources
        val preview = BackupPreview(1_700_000_000_000L, subscriptions = 1, routes = 2, localRules = 3,
            ruleSets = 4, groups = 5, policyPacks = 6)
        compose.setContent {
            CompositionLocalProvider(LocalWeaveLanguage provides WeaveLanguage.ENGLISH, LocalReleasedAppCopy provides copy,
                LocalResources provides resources) {
                WeaveTheme {
                    BackupScreen(BackupState(preview = preview), onExport = { _, _ -> error("Unexpected export") },
                        onRead = { _, _ -> error("Unexpected import") },
                        onConfirmRestore = { error("Unexpected restore") }, onDismiss = {})
                }
            }
        }
        val date = DateFormat.getDateTimeInstance(DateFormat.DEFAULT, DateFormat.DEFAULT, locale)
            .format(Date(preview.createdAtMillis))
        compose.onNodeWithText(date).assertExists()
        listOf(
            "Suscripciones: 1",
            "Reglas por aplicación: 2",
            "Reglas locales: 3",
            "Conjuntos de reglas: 4",
            "Grupos: 5",
            "Paquetes de políticas: 6",
        ).forEach { compose.onNodeWithText(it).assertExists() }
    }
}
