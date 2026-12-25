package io.weave.client

import android.app.Activity
import android.app.ActivityManager
import android.app.NotificationManager
import android.Manifest
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.core.app.NotificationManagerCompat
import android.annotation.SuppressLint
import android.content.Context
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.VpnDisclosureStore
import io.weave.client.data.ProfileStorage
import io.weave.client.data.QuickStartStore
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.StartupCheck
import io.weave.client.domain.WeaveLanguage
import io.weave.client.subscription.ExternalImport
import io.weave.client.subscription.ExternalImportParser
import io.weave.client.ui.AppViewModel
import io.weave.client.ui.StartupProfile
import io.weave.client.ui.preloadTranslations
import io.weave.client.ui.ExternalRequest
import io.weave.client.ui.WeaveApp
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.ui.LocalReleasedAppCopy
import io.weave.client.ui.LocalPackagedLanguagePicker
import io.weave.client.ui.PackagedLanguagePicker
import io.weave.client.ui.PackagedLanguageTap
import io.weave.client.ui.PackagedLanguageTapResult
import io.weave.client.ui.SystemPackagedLanguagePicker
import io.weave.client.ui.PackagedAppLocale
import io.weave.client.ui.PackagedLocaleChoice
import io.weave.client.ui.ProfileRecoveryScreen
import io.weave.client.ui.theme.WeaveTheme
import io.weave.client.ui.syncLaunchPalette
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@SuppressLint("InvalidFragmentVersionForActivityResult")
class MainActivity : ComponentActivity() {
    internal lateinit var deviceLock: DeviceLock
        private set
    private var sensitiveContent = false
    private var reminderApp by mutableStateOf<io.weave.client.apps.InstalledApp?>(null)
    private var notificationsEnabled by mutableStateOf(true)
    private val notificationPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshNotificationStatus()
    }
    private lateinit var vpnDisclosureStore: VpnDisclosureStore
    private var vpnDisclosureAccepted by mutableStateOf(false)
    private data class ReadyProfile(
        val model: AppViewModel,
        val locale: PackagedAppLocale?,
    )

    private var readyProfile by mutableStateOf<ReadyProfile?>(null)
    private val readyModel get() = readyProfile?.model
    internal val launcherExits get() = readyModel?.launcherExits
    private var startupFailed by mutableStateOf(false)
    private var startupRecoveryLocale by mutableStateOf<PackagedAppLocale?>(null)
    private var startupJob: Job? = null
    private var animateFirstHome by mutableStateOf(false)
    private var selectionJob: Job? = null
    private var pendingRequest: ExternalRequest? = null
    private var coreAttached = false
    private var started = false
    private val vpnServiceStarts = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            attachCoreIfReady(connecting = true)
        }
    }
    private var vpnPermissionAttempt = VpnPermissionAttempt.IDLE
    private var grantedConnectionJob: Job? = null
    private var permissionRequestJob: Job? = null

    private val vpnPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val owned = vpnPermissionAttempt == VpnPermissionAttempt.WAITING
        vpnPermissionAttempt = vpnPermissionAttempt.resolve(result.resultCode == Activity.RESULT_OK)
        if (owned && vpnPermissionAttempt == VpnPermissionAttempt.GRANTED) {
            startGrantedConnectionWhenReady()
        } else if (owned && VpnRuntimeState.snapshot.value.state in setOf(ConnectionState.DISCONNECTED, ConnectionState.ERROR)) {
            VpnRuntimeState.update(ConnectionState.ERROR, "VPN 权限未授予")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deviceLock = DeviceLock(this)
        refreshSecureFlag()
        val firstHome = savedInstanceState == null && intent?.action == Intent.ACTION_MAIN
        animateFirstHome = firstHome
        if (savedInstanceState == null) {
            handleIntent(intent)
        } else {
            // Preserve pending shares during an in-process recreation without writing them to disk.
            @Suppress("DEPRECATION")
            pendingRequest = lastCustomNonConfigurationInstance as? ExternalRequest
                ?: startupShortcutRequest(savedInstanceState.getString("startup_shortcut"))
            forgetImportIntent(intent)
        }
        loadProfile()
        val launchStore = QuickStartStore(this)
        lifecycle.addObserver(io.weave.client.core.diagnostics.ForegroundLinkHistory.from(this))
        vpnPermissionAttempt = VpnPermissionAttempt.restore(savedInstanceState?.getString("vpn_permission_attempt"))
        vpnDisclosureStore = VpnDisclosureStore(this)
        vpnDisclosureAccepted = vpnDisclosureStore.isAccepted()
        enableEdgeToEdge()
        lifecycleScope.launch {
            if (firstHome) awaitInitialHome()
            installContent(launchStore)
        }
    }

    // Keep the system splash for a short local read instead of composing two transient
    // loading screens. A locked profile or slow store must still show the normal loading UI.
    private suspend fun awaitInitialHome() {
        val decor = window.decorView
        val hold = ViewTreeObserver.OnPreDrawListener { false }
        decor.viewTreeObserver.addOnPreDrawListener(hold)
        try {
            withTimeoutOrNull(INITIAL_HOME_BUDGET_MS) {
                startupJob?.join()
                readyModel?.dashboard?.first { it.startupCheck != StartupCheck.PENDING }
            }
        } finally {
            decor.viewTreeObserver.removeOnPreDrawListener(hold)
        }
    }

    private fun installContent(launchStore: QuickStartStore) {
        val launchPalette = launchStore.launchPalette()
        val unlocked: @Composable () -> Unit = content@{
            val ready = readyProfile
            if (ready == null) {
                val observed = LocalConfiguration.current.locales
                val recoveryLanguage = remember(observed) {
                    WeaveLocales.builtInSystemLanguage((0 until observed.size()).mapNotNull { observed[it] })
                }
                val recoveryLocale = startupRecoveryLocale
                val recoveryResources = remember(recoveryLanguage, recoveryLocale) {
                    (recoveryLocale?.wrap(this) ?: WeaveLocales.wrap(this, recoveryLanguage)).resources
                }
                val recoveryDirection = if (recoveryResources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                    LayoutDirection.Rtl
                } else {
                    LayoutDirection.Ltr
                }
                CompositionLocalProvider(
                    LocalWeaveLanguage provides recoveryLanguage,
                    LocalReleasedAppCopy provides recoveryLocale?.copy,
                    LocalResources provides recoveryResources,
                    LocalLayoutDirection provides recoveryDirection,
                ) {
                    WeaveTheme(palette = launchPalette) {
                        ProfileRecoveryScreen(startupFailed, ::loadProfile, ::openSystemVpnSettings, ::finish)
                    }
                }
                return@content
            }
            val model = ready.model
            // Observe only the palette at the activity root so non-appearance settings edits
            // (DNS, IPv6, auto-update, etc.) never recompose WeaveTheme across the entire tree.
            val weavePalette by model.weavePalette.collectAsStateWithLifecycle()
            LaunchedEffect(weavePalette) {
                this@MainActivity.syncLaunchPalette(launchStore, weavePalette)
            }
            val language by model.language.collectAsStateWithLifecycle()
            // A packaged locale and its direction are published together only after verification.
            // The original fallback context stays in use for every missing or unsupported package.
            val resourceContext = remember(language, ready.locale) {
                ready.locale?.wrap(this) ?: WeaveLocales.wrap(this, language)
            }
            val direction = if (resourceContext.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL) {
                LayoutDirection.Rtl
            } else {
                LayoutDirection.Ltr
            }
            val languagePicker = remember(ready.locale) {
                PackagedLanguagePicker(
                    active = ready.locale,
                    loadChoices = { loadPackagedLanguageChoices(ready.locale) },
                    loadChoice = { choice -> readPackagedLanguageChoice(choice, ready.locale) },
                    loadSystemChoice = { withContext(Dispatchers.IO) { PackagedAppLocale.readSystemChoice(this@MainActivity) } },
                    applyTap = ::applyPackagedLanguageTap,
                    reconcile = ::reconcilePackagedLanguageTap,
                )
            }
            CompositionLocalProvider(
                LocalWeaveLanguage provides language,
                LocalReleasedAppCopy provides ready.locale?.copy,
                LocalPackagedLanguagePicker provides languagePicker,
                LocalResources provides resourceContext.resources,
                LocalLayoutDirection provides direction,
            ) {
                WeaveTheme(palette = weavePalette) {
                    WeaveApp(
                        viewModel = model,
                        animateOnLaunch = animateFirstHome,
                        notificationsEnabled = notificationsEnabled,
                        reminderApp = reminderApp, onReminderHandled = { reminderApp = null },
                        onRequestNotifications = ::requestNotifications,
                        onRequestConnection = ::requestVpnPermission,
                        onRequestDisconnection = ::disconnectVpn,
                        onOpenVpnSettings = ::openSystemVpnSettings,
                        vpnDisclosureAccepted = vpnDisclosureAccepted,
                        onAcceptVpnDisclosure = {
                            vpnDisclosureStore.acceptCurrent()
                            vpnDisclosureAccepted = true
                        },
                        onSensitiveSurfaceChanged = ::setSensitiveSurface,
                    )
                }
            }
        }
        setContent {
            io.weave.client.ui.LockableContent(deviceLock.locked, lockScreen = {
                val ready = readyProfile
                androidx.compose.runtime.SideEffect { findViewById<View>(android.R.id.content).alpha = 1f }
                val language = ready?.model?.language?.collectAsStateWithLifecycle()?.value ?: WeaveLanguage.fromSystem()
                val resources = remember(language, ready?.locale) {
                    (ready?.locale?.wrap(this) ?: WeaveLocales.wrap(this, language)).resources
                }
                CompositionLocalProvider(LocalResources provides resources,
                    LocalLayoutDirection provides if (resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                        LayoutDirection.Rtl else LayoutDirection.Ltr) {
                    WeaveTheme(palette = launchPalette) { io.weave.client.ui.UnlockScreen(deviceLock) }
                }
            }, content = unlocked)
        }
    }

    private fun loadProfile() {
        if (startupJob?.isActive == true || readyModel != null) return
        startupFailed = false
        startupJob = lifecycleScope.launch {
            val ready = try {
                val (releasedLocale, initialProfile) = withContext(Dispatchers.IO) {
                    ProfileStorage.access(this@MainActivity) { WeaveLocales.syncFromSystem(this@MainActivity) }
                    PackagedAppLocale.observe(this@MainActivity) to StartupProfile.read(application)
                }
                val factory = viewModelFactory { initializer { AppViewModel(application, initialProfile) } }
                val model = ViewModelProvider(this@MainActivity, factory)[AppViewModel::class.java]
                model.syncObservedLanguage(initialProfile.settings.explicitLanguage)
                // The first screen needs the whole table; build it while the start check runs.
                launch(Dispatchers.Default) { preloadTranslations(model.language.value) }
                ReadyProfile(model, releasedLocale)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Never expose parser messages (which may contain profile content), nor turn
                // a failed read into a fresh/default profile. Retry leaves the journal intact.
                android.util.Log.e("WeaveStartup", "Profile startup failed: ${error.javaClass.simpleName}")
                // Observe only the OS and packaged assets, never reenter the failed profile.
                startupRecoveryLocale = withContext(Dispatchers.IO) {
                    PackagedAppLocale.observeWithoutProfile(this@MainActivity)
                }
                animateFirstHome = false
                startupFailed = true
                return@launch
            }
            readyProfile = ready
            attachCoreIfReady()
            pendingRequest?.let(ready.model::offerExternalRequest)
            pendingRequest = null
            startGrantedConnectionWhenReady()
        }
    }

    private suspend fun loadPackagedLanguageChoices(active: PackagedAppLocale?): List<PackagedLocaleChoice> =
        withContext(Dispatchers.IO) { PackagedAppLocale.availableChoices(this@MainActivity, active) }

    private suspend fun readPackagedLanguageChoice(
        choice: PackagedLocaleChoice,
        active: PackagedAppLocale?,
    ): PackagedAppLocale? = if (active?.tag == choice.tag && !active.followsSystem) active else withContext(Dispatchers.IO) {
        PackagedAppLocale.readChoice(this@MainActivity, choice)
    }

    private fun canHandleLanguageTap(): Boolean =
        readyProfile != null && !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun applyPackagedLanguageTap(choice: PackagedLanguageTap): PackagedLanguageTapResult {
        if (!canHandleLanguageTap()) return PackagedLanguageTapResult.NOT_APPLIED
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
            return applyLegacyPackagedLanguageTap(choice)
        }
        val result = SystemPackagedLanguagePicker.apply(this, choice)
        if (result != PackagedLanguageTapResult.APPLIED) return result
        return if (publishConfirmedLanguageTap(choice)) PackagedLanguageTapResult.APPLIED
        else PackagedLanguageTapResult.UNCONFIRMED
    }

    private fun applyLegacyPackagedLanguageTap(choice: PackagedLanguageTap): PackagedLanguageTapResult {
        val ready = readyProfile ?: return PackagedLanguageTapResult.NOT_APPLIED
        return when (choice) {
            is PackagedLanguageTap.Regional -> {
                if (!RuntimeSettingsStore(application).setReleaseAppCopyLanguage(choice.tag)) {
                    PackagedLanguageTapResult.NOT_APPLIED
                } else {
                    readyProfile = ready.copy(locale = choice.locale)
                    PackagedLanguageTapResult.APPLIED
                }
            }
            is PackagedLanguageTap.Legacy -> {
                // Persist before mutating visible state: on API < 33 there is no system per-app
                // locale to reconcile, so UNCONFIRMED would trap the picker permanently.
                val persisted = try {
                    ready.model.persistConfirmedLanguage(choice.language)
                    true
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (!persisted) return PackagedLanguageTapResult.NOT_APPLIED
                readyProfile = ready.copy(locale = choice.followedLocale)
                PackagedLanguageTapResult.APPLIED
            }
        }
    }

    private suspend fun reconcilePackagedLanguageTap(choice: PackagedLanguageTap): Boolean {
        val confirmed = withContext(Dispatchers.IO) { SystemPackagedLanguagePicker.confirms(this@MainActivity, choice) }
        currentCoroutineContext().ensureActive()
        return confirmed && canHandleLanguageTap() && publishConfirmedLanguageTap(choice)
    }

    private fun publishConfirmedLanguageTap(choice: PackagedLanguageTap): Boolean {
        val ready = readyProfile ?: return false
        when (choice) {
            is PackagedLanguageTap.Regional -> readyProfile = ready.copy(locale = choice.locale)
            is PackagedLanguageTap.Legacy -> {
                // Android already confirmed this choice. Do not keep rendering a stale
                // packaged locale if the later legacy-store write is interrupted.
                readyProfile = ready.copy(locale = choice.followedLocale)
                try {
                    ready.model.recordConfirmedLanguage(choice.language)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    return false
                }
            }
        }
        return true
    }

    @Suppress("OVERRIDE_DEPRECATION")
    override fun onRetainCustomNonConfigurationInstance(): Any? = pendingRequest

    override fun onSaveInstanceState(outState: Bundle) {
        pendingRequest?.startupShortcutAction()?.let { outState.putString("startup_shortcut", it) }
        outState.putString("vpn_permission_attempt", vpnPermissionAttempt.name)
        super.onSaveInstanceState(outState)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        animateFirstHome = false
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            io.weave.client.core.vpn.TrimBudget.isPressure(level)
        ) io.weave.client.ui.releaseRouteIcons()
    }

    override fun onResume() {
        super.onResume()
        refreshNotificationStatus()
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                io.weave.client.apps.NewAppReminders.checkOnOpen(this@MainActivity)
            } catch (_: Exception) {
                android.util.Log.w("Weave", "New app check unavailable")
            }
        }
        startGrantedConnectionWhenReady()
    }

    private fun connectionNotificationChannelBlocked(): Boolean =
        getSystemService(NotificationManager::class.java)
            .getNotificationChannel(WeaveVpnService.CONNECTION_NOTIFICATION_CHANNEL_ID)
            ?.importance == NotificationManager.IMPORTANCE_NONE

    private fun refreshNotificationStatus() {
        notificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled() &&
            !connectionNotificationChannelBlocked()
    }

    private fun requestNotifications() {
        val requested = getSharedPreferences("notification_consent_v1", Context.MODE_PRIVATE)
        val required = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
        val granted = !required || ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        val action = notificationPermissionAction(
            runtimePermissionRequired = required,
            runtimePermissionGranted = granted,
            appNotificationsEnabled = NotificationManagerCompat.from(this).areNotificationsEnabled(),
            connectionChannelBlocked = connectionNotificationChannelBlocked(),
            requestedBefore = requested.getBoolean("requested", false),
            showRationale = required && shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS),
        )
        when (action) {
            NotificationPermissionAction.REQUEST -> {
                requested.edit().putBoolean("requested", true).commit()
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
            NotificationPermissionAction.OPEN_APP_SETTINGS -> openNotificationSettings(forConnectionChannel = false)
            NotificationPermissionAction.OPEN_CONNECTION_CHANNEL -> openNotificationSettings(forConnectionChannel = true)
            NotificationPermissionAction.NONE -> refreshNotificationStatus()
        }
    }

    private fun openNotificationSettings(forConnectionChannel: Boolean) {
        if (forConnectionChannel) {
            val intent = Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, WeaveVpnService.CONNECTION_NOTIFICATION_CHANNEL_ID)
            try {
                startActivity(intent)
                return
            } catch (_: ActivityNotFoundException) {
                // Some Android builds only expose the app-wide page.
            }
        }
        runCatching {
            startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName))
        }.onFailure {
            runCatching { startActivity(Intent(Settings.ACTION_SETTINGS)) }
        }
    }

    override fun onStart() {
        deviceLock.start()
        if (!deviceLock.locked) findViewById<View>(android.R.id.content).alpha = 1f
        super.onStart()
        started = true
        ContextCompat.registerReceiver(
            this, vpnServiceStarts, IntentFilter(WeaveVpnService.ACTION_SERVICE_STARTED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        attachCoreIfReady()
    }

    private fun attachCoreIfReady(connecting: Boolean = false) {
        if (coreAttached || readyModel == null || !started) return
        if (connecting || hasRunningVpnService()) {
            CoreClient.attach(this)
            coreAttached = true
        } else if (VpnRuntimeState.snapshot.value.state in setOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING)) {
            // The Activity may have stopped receiving events before the tunnel shut down.
            VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        }
    }

    @Suppress("DEPRECATION") // Android continues to expose services owned by the caller.
    private fun hasRunningVpnService(): Boolean {
        val component = ComponentName(this, WeaveVpnService::class.java)
        return getSystemService(ActivityManager::class.java).getRunningServices(Int.MAX_VALUE)
            .any { it.service == component }
    }

    override fun onDestroy() {
        deviceLock.destroy()
        super.onDestroy()
    }

    override fun onStop() {
        // The lifecycle can suspend composition until the first frame on return.
        if (deviceLock.minutes >= 0 && !deviceLock.locked) findViewById<View>(android.R.id.content).alpha = 0f
        deviceLock.stop()
        started = false
        animateFirstHome = false
        unregisterReceiver(vpnServiceStarts)
        if (coreAttached) {
            CoreClient.detach()
            coreAttached = false
        }
        super.onStop()
    }

    /** Shortcuts, the Quick Settings tile, deep links and share-sheet content. */
    private fun handleIntent(intent: Intent?) {
        if (intent == null || isReplayedExitChoice(intent.action, intent.flags)) return
        selectionJob?.cancel()
        if (intent.action == io.weave.client.ui.LauncherExits.ACTION) {
            setIntent(Intent(Intent.ACTION_MAIN))
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) {
                val id = intent.getStringExtra("shortcut")?.takeIf { it.length in 1..80 } ?: return
                offerRequest(ExternalRequest.Launcher(id))
            }
            return
        }
        if (intent.action == io.weave.client.apps.NewAppReminders.ACTION) {
            setIntent(Intent(Intent.ACTION_MAIN))
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY == 0) selectionJob = lifecycleScope.launch {
                reminderApp = withContext(Dispatchers.IO) {
                    runCatching { io.weave.client.apps.NewAppReminders.resolve(this@MainActivity, intent) }.getOrNull()
                }
            }
            return
        }
        if (intent.action == Intent.ACTION_PROCESS_TEXT) {
            forgetImportIntent(intent)
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
            val selected = try {
                intent.takeIf { it.type == "text/plain" }?.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)
                    ?.takeIf { it.length in 1..ExternalImportParser.MAX_SELECTION }?.toString()
            } catch (_: RuntimeException) {
                null
            }
            selectionJob = lifecycleScope.launch {
                val value = withContext(Dispatchers.Default) { selected?.let(ExternalImportParser::fromSelection) }
                if (value != null) offerRequest(ExternalRequest.Import(value))
                else android.widget.Toast.makeText(this@MainActivity, R.string.invalid_selection, android.widget.Toast.LENGTH_SHORT).show()
            }
            return
        }
        val request = when (intent.action) {
            Intent.ACTION_VIEW -> intent.data?.let(::importFromUri)?.let(ExternalRequest::Import)
            Intent.ACTION_SEND -> sharedImport(intent)?.let(ExternalRequest::Import)
            else -> startupShortcutRequest(intent.action)
        }
        forgetImportIntent(intent)
        if (request != null) offerRequest(request)
    }

    private fun offerRequest(request: ExternalRequest) {
        val model = readyModel
        if (model == null) {
            pendingRequest = request
        } else {
            model.offerExternalRequest(request)
        }
    }

    private fun forgetImportIntent(request: Intent?) {
        if (request?.action == Intent.ACTION_VIEW || request?.action == Intent.ACTION_SEND ||
            request?.action == Intent.ACTION_PROCESS_TEXT) {
            // Remove the Activity's additional reference to the original URI, extras and ClipData.
            setIntent(Intent(Intent.ACTION_MAIN))
        }
    }

    private fun importFromUri(uri: Uri): ExternalImport? = when (uri.scheme?.lowercase()) {
        "content" -> ExternalImport.Document(uri.toString(), null)
        else -> ExternalImportParser.fromLink(uri.toString())
    }

    private fun sharedImport(intent: Intent): ExternalImport? = SharedSubscriptionImport.select(
        intent.type,
        intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0,
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString(),
        ExternalImportParser::fromSharedText,
    ) {
        val stream = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM) as? Uri
        }
        stream?.takeIf { it.scheme == "content" }?.let { ExternalImport.Document(it.toString(), null) }
    }

    private fun requestVpnPermission() {
        val model = readyModel ?: return
        if (!vpnPermissionAttempt.canRequest || permissionRequestJob?.isActive == true) return
        permissionRequestJob = lifecycleScope.launch {
            model.awaitRoutingSave()
            if (!started || !vpnPermissionAttempt.canRequest) return@launch
            val permissionIntent: Intent? = VpnService.prepare(this@MainActivity)
            if (permissionIntent == null) {
                attachCoreIfReady(connecting = true)
                WeaveVpnService.start(this@MainActivity)
            } else {
                vpnPermissionAttempt = VpnPermissionAttempt.WAITING
                vpnPermissionLauncher.launch(permissionIntent)
            }
        }
    }

    private fun startGrantedConnectionWhenReady() {
        val model = readyModel ?: return
        if (!started || vpnPermissionAttempt != VpnPermissionAttempt.GRANTED || grantedConnectionJob?.isActive == true) return
        grantedConnectionJob = lifecycleScope.launch {
            model.awaitReady()
            if (!started || vpnPermissionAttempt != VpnPermissionAttempt.GRANTED) return@launch
            vpnPermissionAttempt = VpnPermissionAttempt.IDLE
            if (model.dashboard.value.connectionState !in setOf(ConnectionState.DISCONNECTED, ConnectionState.ERROR) &&
                !VpnRuntimeState.snapshot.value.trustedPause
            ) return@launch
            if (!model.dashboard.value.coreAvailable) {
                model.connect()
            } else if (VpnService.prepare(this@MainActivity) == null) {
                attachCoreIfReady(connecting = true)
                WeaveVpnService.start(this@MainActivity)
            } else {
                // Permission can be revoked after the result. Never re-open consent without another tap.
                VpnRuntimeState.update(ConnectionState.ERROR, "VPN 权限未授予")
            }
        }
    }

    private fun disconnectVpn() {
        if (VpnRuntimeState.snapshot.value.systemManagedSession) {
            openSystemVpnSettings()
            return
        }
        vpnPermissionAttempt = vpnPermissionAttempt.retire()
        permissionRequestJob?.cancel()
        grantedConnectionJob?.cancel()
        runCatching { WeaveVpnService.stop(this) }.onFailure { openSystemVpnSettings() }
    }

    private fun openSystemVpnSettings() {
        runCatching {
            startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
        }.getOrElse {
            startActivity(Intent(Settings.ACTION_SETTINGS))
        }
    }

    private fun setSensitiveSurface(sensitive: Boolean) {
        sensitiveContent = sensitive
        refreshSecureFlag()
    }

    internal fun refreshSecureFlag() {
        if (sensitiveContent || deviceLock.minutes >= 0) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }

    companion object {
        private const val INITIAL_HOME_BUDGET_MS = 150L
        const val ACTION_CONNECT = "io.weave.client.action.CONNECT"
        const val ACTION_DISCONNECT = "io.weave.client.action.DISCONNECT"
        const val ACTION_IMPORT = "io.weave.client.action.IMPORT"
        const val ACTION_CHOOSE_EXIT = "io.weave.client.action.CHOOSE_EXIT"
    }
}

// A task restored from Recents may carry its original notification intent.
internal fun isReplayedExitChoice(action: String?, flags: Int): Boolean =
    action == MainActivity.ACTION_CHOOSE_EXIT && flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0

private val STARTUP_SHORTCUTS = mapOf(
    MainActivity.ACTION_CONNECT to ExternalRequest.Connect,
    MainActivity.ACTION_DISCONNECT to ExternalRequest.Disconnect,
    MainActivity.ACTION_IMPORT to ExternalRequest.OpenImport,
    MainActivity.ACTION_CHOOSE_EXIT to ExternalRequest.ChooseExit,
)

internal fun startupShortcutRequest(action: String?): ExternalRequest? = STARTUP_SHORTCUTS[action]

internal fun ExternalRequest.startupShortcutAction(): String? =
    STARTUP_SHORTCUTS.entries.firstOrNull { it.value == this }?.key
