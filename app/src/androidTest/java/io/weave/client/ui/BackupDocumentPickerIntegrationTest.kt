package io.weave.client.ui

import android.app.Activity
import android.app.Application
import android.content.ContentResolver
import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.compose.ui.test.onNodeWithTag
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.core.app.ActivityOptionsCompat
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.BuildConfig
import io.weave.client.domain.WeaveLanguage
import io.weave.client.fixtures.BackupDocumentFixtureProvider
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.transfer.BackupCodec
import io.weave.client.ui.theme.WeaveTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestRule
import org.junit.runners.model.Statement

/** Real BackupScreen and AppViewModel; only the system picker result is supplied by a fixture. */
class BackupDocumentPickerIntegrationTest {
    @get:Rule(order = 0)
    val approvedDevice = TestRule { body, _ -> object : Statement() {
        override fun evaluate() {
            requireDedicatedAcceptanceDevice()
            val store = SubscriptionSecretStore(application)
            check(store.list().isEmpty()) { "Use a fresh acceptance subscription profile" }
            val payload = "proxies: [{name: Keep fixture, type: socks5, server: localhost, port: 1080}]"
            val original = store.save("Keep fixture", "local://file", payload, SubscriptionPayloadParser().parse(payload))
            try { body.evaluate() } finally { store.delete(original.id) }
        }
    } }

    @get:Rule(order = 1) val compose = createAndroidComposeRule<ComponentActivity>()
    private val password = "ordinary backup fixture"
    private val document = BackupDocumentFixtureProvider.document
    private lateinit var application: Application
    private lateinit var profile: StartupProfile
    private lateinit var resolver: ContentResolver
    private lateinit var models: ViewModelStore
    private lateinit var model: AppViewModel
    private var returnedPassword: CharArray? = null
    private var pickerRequest: Int? = null
    private var pickerCalls = 0
    private val owner = object : ActivityResultRegistryOwner {
        override val activityResultRegistry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(requestCode: Int, contract: ActivityResultContract<I, O>,
                input: I, options: ActivityOptionsCompat?) {
                val request = contract.createIntent(application, input)
                assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.action)
                // OpenDocument supplies MIME input as an extra and does not add CATEGORY_OPENABLE.
                assertEquals("*/*", request.type)
                assertEquals(listOf("*/*"), request.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)?.toList())
                assertNull(pickerRequest)
                pickerRequest = requestCode
                pickerCalls++
            }
        }
    }

    private fun requireDedicatedAcceptanceDevice() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        // Host must already have independently approved this exact serial for this lane.
        val serial = InstrumentationRegistry.getArguments().getString("weaveDedicatedBackupSerial").orEmpty()
        assumeTrue("No explicitly approved backup test device", serial.isNotBlank())
        assumeTrue("Separate debug acceptance APK required", BuildConfig.DEBUG &&
            instrumentation.targetContext.packageName == BackupDocumentFixtureProvider.ACCEPTANCE)
        fun shell(readOnlyCommand: String) = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand(readOnlyCommand)
        ).bufferedReader().use { it.readText().trim() }
        check(serial == shell("getprop ro.serialno")) { "Wrong Android device" }
        check(shell("settings get global airplane_mode_on") == "1") { "Use the disconnected fixture device" }
        check(shell("ip route").lineSequence().none { it.startsWith("default ") })
        check(shell("ip -6 route").lineSequence().none { it.startsWith("default ") })
        application = instrumentation.targetContext.applicationContext as Application
        resolver = application.contentResolver
        profile = StartupProfile.read(application)
    }

    private fun fixtureCall(method: String, extras: Bundle? = null) =
        checkNotNull(resolver.call(document, method, null, extras))

    private fun prepare(bytes: ByteArray, holdOpen: Boolean = false) {
        fixtureCall("prepare", Bundle().apply {
            putByteArray("bytes", bytes)
            putBoolean("holdOpen", holdOpen)
        })
    }

    private fun mount() {
        models = ViewModelStore()
        val storeOwner = object : ViewModelStoreOwner {
            override val viewModelStore: ViewModelStore get() = models
        }
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                check(modelClass == AppViewModel::class.java)
                return AppViewModel(application, profile) as T
            }
        }
        compose.runOnIdle { model = ViewModelProvider(storeOwner, factory)[AppViewModel::class.java] }
        compose.setContent {
            CompositionLocalProvider(
                LocalActivityResultRegistryOwner provides owner,
                LocalWeaveLanguage provides WeaveLanguage.SIMPLIFIED_CHINESE,
            ) {
                WeaveTheme {
                    BackupScreen(
                        state = model.backupState.collectAsState().value,
                        onExport = { _, _ -> error("The fixture does not export") },
                        onRead = { selected, key ->
                            assertEquals(document, selected)
                            returnedPassword = key
                            model.readBackup(selected, key)
                        },
                        onConfirmRestore = { error("These cases only preview; no fixture restore") },
                        onDismiss = { model.discardBackupState() },
                    )
                }
            }
        }
    }

    private fun select() {
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(password)
        compose.onNodeWithTag("backup-way-RESTORE").performScrollTo().performClick()
        compose.onNodeWithText("读取备份").performScrollTo().performClick()
        compose.runOnIdle {
            val request = checkNotNull(pickerRequest)
            pickerRequest = null
            owner.activityResultRegistry.dispatchResult(request, Activity.RESULT_OK, Intent().setData(document))
            assertTrue(model.backupState.value.running)
        }
    }

    private fun completeFixtureBackup(): ByteArray = BackupCodec.encrypt(
        mapOf(
            "manifest.json" to """{"format":"weave-backup","version":1,"createdAt":1}""",
            "subscriptions.json" to "[]",
            "custom-groups.json" to "[]",
            "local-rules.json" to "[]",
            "rule-sets.json" to "[]",
            "routes.json" to "[]",
            "settings.json" to """{"routingMode":"DIRECT","customDns":"","defaultTarget":null}""",
        ),
        password.toCharArray(), iterations = 100_000,
    )

    @Test fun retiringTheOwnerDuringRealProviderOpenDoesNotReadOrPublish() {
        mount()
        val before = SubscriptionSecretStore(application).exportAllForBackup()
        val job = checkNotNull(model.viewModelScope.coroutineContext[Job])
        prepare(ByteArray(196_613) { (it % 251).toByte() }, holdOpen = true)
        try {
            select()
            compose.waitUntil(8_000) { fixtureCall("status").getInt("opened") == 1 }
            assertTrue(model.backupState.value.running)
            assertNull(model.backupState.value.preview)
            compose.runOnIdle { models.clear() } // actual ViewModelStore ownership cancellation
            assertTrue(job.isCancelled)
            fixtureCall("release")
            runBlocking { withTimeout(8_000) { job.join() } }
            compose.waitUntil(8_000) { fixtureCall("status").getInt("closed") == 1 }
            assertEquals(0, fixtureCall("status").getInt("read"))
            assertTrue(checkNotNull(returnedPassword).all { it == '\u0000' })
            assertNull(model.backupState.value.preview)
            assertNull(model.backupState.value.message)
            assertEquals(before, SubscriptionSecretStore(application).exportAllForBackup())
        } finally {
            fixtureCall("retire")
            compose.runOnIdle { models.clear() }
        }
    }

    @Test fun truncatedResultLeavesRecordsUntouchedAndASecondPickerSelectionPreviews() {
        mount()
        val before = SubscriptionSecretStore(application).exportAllForBackup()
        val complete = completeFixtureBackup()
        try {
            prepare(complete.copyOf(complete.size - 12))
            select()
            compose.waitUntil(12_000) { !model.backupState.value.running }
            assertNotNull(model.backupState.value.error)
            assertNull(model.backupState.value.preview)
            assertEquals(before, SubscriptionSecretStore(application).exportAllForBackup())
            compose.waitUntil(8_000) { fixtureCall("status").getInt("closed") == 1 }
            assertTrue(fixtureCall("status").getInt("read") > 0)
            assertTrue(checkNotNull(returnedPassword).all { it == '\u0000' })
            fixtureCall("retire")

            prepare(complete)
            select()
            compose.waitUntil(12_000) { !model.backupState.value.running }
            val preview = checkNotNull(model.backupState.value.preview)
            assertEquals(1L, preview.createdAtMillis)
            assertEquals(0, preview.subscriptions)
            assertEquals(0, preview.routes)
            assertNull(model.backupState.value.error)
            compose.onNodeWithText("备份内容").performScrollTo().assertExists()
            compose.waitUntil(8_000) { fixtureCall("status").getInt("closed") == 1 }
            assertTrue(fixtureCall("status").getInt("read") > 0)
            assertEquals(2, pickerCalls)
            assertEquals(before, SubscriptionSecretStore(application).exportAllForBackup())
        } finally {
            fixtureCall("retire")
            compose.runOnIdle { models.clear() }
        }
    }
}
