package io.weave.client.core.control

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.content.ContextCompat
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.data.AppControlStore
import java.time.LocalDate
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject

internal data class CoreControlStatus(
    val counted: Map<Int, Long>, val blocked: Set<Int>, val refused: Map<Int, Long>, val unknown: Long, val nodes: List<NodeFailure>,
) {
    companion object {
        fun parse(text: String): CoreControlStatus {
            val json = JSONObject(text)
            val counted = HashMap<Int, Long>()
            val blocked = HashSet<Int>()
            val refused = HashMap<Int, Long>()
            json.optJSONArray("apps")?.let { rows ->
                for (i in 0 until rows.length()) rows.getJSONObject(i).let {
                    val uid = it.getInt("uid")
                    val count = when (val raw = it.opt("counted")) {
                        is Int -> raw.toLong()
                        is Long -> raw
                        else -> null
                    }
                    if (count != null && count >= 0) counted[uid] = count else counted.remove(uid)
                    refused[uid] = it.getLong("refused")
                    if (it.getBoolean("blocked")) blocked += uid
                }
            }
            val nodes = json.optJSONArray("nodes")?.let { rows ->
                List(rows.length()) { i ->
                    rows.getJSONObject(i).let {
                        NodeFailure(it.getString("name"), it.getLong("failed"), it.getInt("hosts"), it.getLong("firstAt"),
                            it.getLong("lastAt"), it.getLong("answeredAt"))
                    }
                }
            }.orEmpty()
            return CoreControlStatus(counted, blocked, refused, json.optLong("unknown"), nodes)
        }
    }
}

/** Apply and report against one provider identity snapshot. The caller owns the lock. */
internal inline fun <A, S, R> withResolvedControlSnapshot(
    resolve: () -> A, apply: (A) -> S, report: (A, S) -> R,
): R {
    val apps = resolve()
    return report(apps, apply(apps))
}

/** What the control page shows for one app while the VPN runs. */
internal data class LiveControl(val used: Long, val blocked: Boolean, val refused: Long,
    val usageKnown: Boolean = false)
internal data class LiveControls(val apps: Map<String, LiveControl>, val unknown: Long, val enforced: Boolean)

/**
 * Keeps the core's per-app limits in step with the phone: screen, keyguard, billing of the current
 * network, installed apps and the calendar. Nothing here reloads the tunnel.
 *
 * [network] returns the current network's handle and whether it is metered, or null without one.
 */
internal class AppControlRuntime(
    private val context: Context,
    private val scope: CoroutineScope,
    private val network: () -> Pair<Long, Boolean>?,
    private val control: (String?) -> String? = NativeBridge::control,
) {
    private val store = AppControlStore(context)
    private val alerts = AppAlerts(context)
    private val power = context.getSystemService(PowerManager::class.java)
    private val keyguard = context.getSystemService(KeyguardManager::class.java)
    // Read on first use, not here: the service creates this object from network callbacks and from
    // code that already holds the profile lock, and reading storage in both would deadlock.
    private val ledger: AppControlLedger by lazy { ledger(store) }
    @Volatile private var book: AppControlBook? = null
    private var unreadable = false
    // An unknown network counts as metered: it must not cost money by mistake.
    private var metered = true
    private var epoch = 0L
    private var savedAt = 0L
    private var saved: Map<String, SavedUsage>? = null
    private var enforced = true
    private var ticker: Job? = null
    private var unlockWatch: Job? = null
    private var screenWatch: Job? = null
    private val screens = ForegroundApps(context)
    /** UIDs with a background limit and every package that shares them. */
    private var background: Map<Int, Set<String>> = emptyMap()
    private var onScreen: Set<Int>? = emptySet()
    private var accessLost = false
    @Volatile private var running = false
    @Volatile var observingOwners = false
        private set
    @Volatile var lookupOnly = false
        private set

    fun observeOwners(enabled: Boolean) {
        if (observingOwners == enabled) return
        observingOwners = enabled
        if (running) scope.launch {
            lock.withLock {
                // User limits already request owners. Opening a page must not reapply them.
                if (running && (lookupOnly || book?.apps?.isEmpty() == true)) apply()
            }
        }
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_SCREEN_ON) {
                awaitUnlock()
                watchScreens(restart = true)
            }
            refresh()
        }
    }

    /**
     * UIDs that must stay inside the tunnel, whatever their route says. Takes no lock: the caller
     * already holds the settings lock that [load] needs.
     */
    fun controlledUids(): Set<Int> {
        val current = runCatching { store.book() }.getOrNull() ?: book ?: return emptySet()
        return resolve(current).values.toSet()
    }

    /** Puts the limits in place before the first packet. A broken setting never stops the VPN. */
    suspend fun prepare() {
        lock.withLock {
            // A replacement TUN must wait for its own connected revision to be observed.
            observingOwners = false
            load()
            apply()
        }
        start()
    }

    /** Reads the settings again after the user changed them. */
    suspend fun reload() {
        lock.withLock {
            load()
            apply()
        }
        start()
    }

    fun refresh() {
        if (running) scope.launch { lock.withLock { apply() } }
    }

    suspend fun live(): LiveControls = lock.withLock {
        withResolvedControlSnapshot({ resolve() }, { apply(it) }) { apps, status ->
            val today = LocalDate.now()
            LiveControls(
                apps.entries.associate { (app, uid) ->
                    val known = status?.counted?.containsKey(uid) == true && ledger.hasCurrentUsage(app, uid, today)
                    app.packageName to LiveControl(ledger.used(app.packageName), status != null && uid in status.blocked,
                        status?.refused?.get(uid) ?: 0, usageKnown = known)
                },
                status?.unknown ?: 0, enforced,
            )
        }
    }

    suspend fun stop() = withContext(NonCancellable) {
        lock.withLock {
            if (!running) return@withLock
            running = false
            observingOwners = false
            ticker?.cancel()
            unlockWatch?.cancel()
            screenWatch?.cancel()
            runCatching { context.unregisterReceiver(receiver) }
            runCatching { apply() }
            save(force = true)
        }
    }

    private suspend fun start() = lock.withLock {
        if (!running) {
            running = true
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
            ContextCompat.registerReceiver(context, receiver, IntentFilter().apply {
                addAction(Intent.ACTION_PACKAGE_ADDED)
                addAction(Intent.ACTION_PACKAGE_REMOVED)
                addDataScheme("package")
            }, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        val current = book ?: return@withLock
        val counts = current.nodeAlerts || current.apps.any { it.limitBytes > 0 }
        if (!counts) {
            ticker?.cancel()
            ticker = null
        } else if (ticker?.isActive != true) {
            ticker = scope.launch {
                while (isActive) {
                    delay(TICK_MS)
                    lock.withLock { apply() }
                }
            }
        }
        if (isOffScreen()) awaitUnlock()
        watchScreens()
    }

    /** Android does not announce app switches, so its log is read while the phone is in use. */
    private fun watchScreens(restart: Boolean = false) {
        fun wanted() = power.isInteractive && book?.apps.orEmpty().any { it.background }
        if (restart) screenWatch?.cancel() else if (screenWatch?.isActive == true) return
        if (!wanted()) return
        screenWatch = scope.launch {
            while (isActive && wanted()) {
                lock.withLock { if (running && look() != onScreen) apply() }
                delay(SCREEN_MS)
            }
        }
    }

    /** Null when it is unknown what is on screen. */
    private fun look(): Set<Int>? {
        if (background.isEmpty()) return emptySet()
        val visible = screens.visible() ?: return null
        if (!power.isInteractive) return emptySet()
        // Traffic cannot be told apart within a UID, so one visible app brings its mates along.
        return background.filterValues { names -> names.any { it in visible } }.keys
    }

    /** Not every phone announces an unlock, so a lit lock screen is checked until it goes away. */
    private fun awaitUnlock() {
        if (unlockWatch?.isActive == true || book?.apps.orEmpty().none { it.offScreen }) return
        unlockWatch = scope.launch {
            while (isActive && power.isInteractive && isOffScreen()) delay(1_000)
            if (isActive && !isOffScreen()) lock.withLock { apply() }
        }
    }

    private fun isOffScreen() = !power.isInteractive || keyguard.isKeyguardLocked

    private fun load() {
        try {
            book = store.book()
            unreadable = false
        } catch (error: Exception) {
            // Limits that were read before stay in force.
            Log.w(TAG, "App limits unreadable: ${error.javaClass.simpleName}")
            unreadable = true
        }
    }

    private fun resolve(from: AppControlBook? = book): Map<AppControl, Int> = buildMap {
        for (app in from?.apps.orEmpty()) {
            val uid = runCatching {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageUid(app.packageName, 0)
            }.getOrNull() ?: continue
            if (canControl(uid)) put(app, uid)
        }
    }

    private fun apply(apps: Map<AppControl, Int> = resolve()): CoreControlStatus? {
        val current = book ?: AppControlBook()
        val today = LocalDate.now()
        network()?.let { (handle, isMetered) ->
            metered = isMetered
            epoch = handle
        }
        background = apps.entries.filter { it.key.background }.groupBy({ it.value }, { it.key.packageName }).mapValues { (uid, names) ->
            names.toSet() + runCatching { context.packageManager.getPackagesForUid(uid) }.getOrNull().orEmpty()
        }
        onScreen = look()
        reportAccess(apps.keys.filter { it.background }.map { it.packageName })
        val state = DeviceState(isOffScreen(), metered, onScreen.orEmpty())
        fun push(): CoreControlStatus? {
            val limits = ledger.policy(apps, state)
            val policy = limits.withLiveOwners(
                observingOwners && running && !state.offScreen && !unreadable && book?.apps?.isEmpty() == true,
                android.os.Process.myUid(),
            )
            // A diagnostic lookup must never seed or borrow the retry cache used by routing.
            val transient = limits.isEmpty() && policy.isNotEmpty()
            // The hook can run before control() returns. On failure the old policy stays active.
            val previous = lookupOnly
            if (transient) lookupOnly = true
            var applied = false
            val status = try {
                control(AppControlLedger.encode(policy, true, epoch))?.also { applied = true }
            } finally {
                lookupOnly = if (applied) transient else previous
            }
            return status?.let(CoreControlStatus::parse)
        }
        return try {
            var status = control(null)?.let(CoreControlStatus::parse)
            val due = ArrayList<LimitAlert>()
            // Nothing was read yet: keep the saved usage instead of forgetting apps that may be listed.
            if (status != null && book != null) due += ledger.observe(apps, status.counted, today, current.apps)
            var pushed = push()
            if (pushed != null && !ledger.ready(apps)) {
                // The core names a counter only once the app is in the policy.
                due += ledger.observe(apps, pushed.counted, today, current.apps)
                pushed = push()
            }
            status = pushed
            report(status != null && !unreadable, apps.isNotEmpty() || unreadable)
            due.forEach(alerts::limit)
            if (status != null) {
                NODE_ALERTS.decide(if (current.nodeAlerts) status.nodes else emptyList(), System.currentTimeMillis(),
                    recover = { names -> names.forEach(alerts::nodeRecovered) }, deliver = alerts::node)
            }
            save(force = due.isNotEmpty())
            status
        } catch (error: Exception) {
            Log.w(TAG, "App limits not applied: ${error.javaClass.simpleName}")
            report(false, apps.isNotEmpty() || unreadable)
            null
        }
    }

    private fun report(ok: Boolean, matters: Boolean) {
        val now = ok || !matters
        if (enforced == now) return
        enforced = now
        if (now) alerts.enforced() else alerts.notEnforced()
    }

    private fun reportAccess(names: List<String>) {
        val lost = names.isNotEmpty() && !ForegroundApps.granted(context)
        if (accessLost == lost) return
        accessLost = lost
        if (lost) alerts.accessLost(names) else alerts.accessBack()
    }

    private fun save(force: Boolean) {
        if (book == null) return
        val now = SystemClock.elapsedRealtime()
        val rows = ledger.saved()
        if (rows == saved || !force && now - savedAt < SAVE_MS) return
        savedAt = now
        runCatching { store.saveUsage(rows) }.onSuccess { saved = rows }
            .onFailure { Log.w(TAG, "App usage not saved: ${it.javaClass.simpleName}") }
    }

    companion object {
        private const val TAG = "WeaveAppControl"
        private const val TICK_MS = 30_000L
        private const val SCREEN_MS = 1_000L
        private const val SAVE_MS = 60_000L
        // The core's counters live as long as the process, so what was read from them must too.
        private var shared: AppControlLedger? = null
        private val NODE_ALERTS = NodeAlertPolicy()
        // An old and a new service instance can overlap for a moment; they share one core.
        private val lock = Mutex()

        @Synchronized private fun ledger(store: AppControlStore): AppControlLedger =
            shared ?: AppControlLedger(store.usage()).also { shared = it }

        /** Android's own core services share UIDs below the first app UID; blocking one breaks the phone. */
        fun canControl(uid: Int): Boolean =
            uid % 100_000 >= android.os.Process.FIRST_APPLICATION_UID && uid != android.os.Process.myUid()
    }
}
