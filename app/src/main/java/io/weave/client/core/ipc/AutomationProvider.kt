package io.weave.client.core.ipc

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.net.VpnService
import android.os.Binder
import android.os.Bundle
import android.os.PersistableBundle
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.VpnDisclosureStore
import io.weave.client.domain.*
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.GroupProfileStore
import io.weave.client.subscription.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

internal object AutomationAccess {
    private const val WRITE = Intent.FLAG_GRANT_WRITE_URI_PERMISSION
    private const val JOB = 4124
    val revisions = MutableStateFlow(0L)

    fun uri(context: Context): Uri = Uri.parse("content://${context.packageName}.automation/control")
    private fun store(context: Context) = context.getSharedPreferences("automation_grants", Context.MODE_PRIVATE)

    @Suppress("DEPRECATION")
    private fun uid(context: Context, name: String): Int? = try {
        val info = context.packageManager.getPackageInfo(name, 0)
        info.applicationInfo?.uid?.takeIf { info.sharedUserId == null && name != context.packageName }
    } catch (_: PackageManager.NameNotFoundException) { null }

    private fun instance(context: Context, uid: Int): String {
        val boot = android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT)
        return "$boot:$uid:"
    }

    fun grant(context: Context, name: String): String? {
        val token = store(context).getString(name, null) ?: return null
        val uid = uid(context, name) ?: return null
        return token.takeIf {
            token.startsWith(instance(context, uid)) &&
                context.checkUriPermission(uri(context), android.os.Process.myPid(), uid, WRITE) == PackageManager.PERMISSION_GRANTED
        }
    }

    @Synchronized fun set(context: Context, name: String, allow: Boolean) {
        if (allow) {
            val token = instance(context, requireNotNull(uid(context, name))) + UUID.randomUUID()
            context.grantUriPermission(name, uri(context), WRITE)
            try {
                check(store(context).edit().remove("result:$name").putString(name, token).commit())
                check(grant(context, name) == token)
            } catch (error: Exception) {
                context.revokeUriPermission(name, uri(context), WRITE)
                throw error
            }
        } else {
            context.revokeUriPermission(name, uri(context), WRITE)
            check(store(context).edit().remove(name).remove("result:$name").commit())
            val scheduler = context.getSystemService(JobScheduler::class.java)
            if (scheduler.getPendingJob(JOB)?.extras?.getString("package") == name) scheduler.cancel(JOB)
        }
    }

    fun caller(context: Context, name: String, caller: Int): String? {
        if (uid(context, name) != caller || context.checkCallingUriPermission(uri(context), WRITE) !=
            PackageManager.PERMISSION_GRANTED) return null
        return grant(context, name)
    }

    @Synchronized fun refresh(context: Context, name: String, token: String): String {
        if (grant(context, name) != token) return "denied"
        val scheduler = context.getSystemService(JobScheduler::class.java)
        if (scheduler.getPendingJob(JOB) != null) return "busy"
        val data = PersistableBundle().apply { putString("package", name); putString("token", token) }
        val job = JobInfo.Builder(JOB, ComponentName(context, AutomationRefreshJob::class.java))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setExtras(data).build()
        val result = if (scheduler.schedule(job) == JobScheduler.RESULT_SUCCESS) "queued" else "schedule_failed"
        record(context, name, token, result)
        return result
    }

    @Synchronized fun record(context: Context, name: String, token: String, result: String) {
        if (grant(context, name) == token) store(context).edit().putString("result:$name", result).apply()
    }

    @Synchronized fun result(context: Context, name: String): String {
        val result = store(context).getString("result:$name", null) ?: "idle"
        if (result != "queued") return result
        val job = context.getSystemService(JobScheduler::class.java).getPendingJob(JOB)
        return if (job?.extras?.getString("package") == name) result else "failed"
    }
}

internal fun ProxyNode.controlId() = "node.$subscriptionId.$id"

internal fun automationTarget(id: String, nodes: List<ProxyNode>, groups: List<CustomProxyGroup>): RouteTarget? {
    if (id.length !in 1..256 || id.any(Char::isISOControl)) return null
    return when {
        id.startsWith("node.") -> nodes.singleOrNull { it.controlId() == id }?.let {
            RouteTarget(RouteKind.FIXED, it.displayName, it.subscriptionId, it.id)
        }
        id.startsWith("group.") -> groups.singleOrNull { "group.${it.id}" == id }?.let {
            RouteTarget(RouteKind.GROUP, it.name, groupId = it.id)
        }
        else -> null
    }
}

private suspend fun <T> Context.withVpnState(block: suspend () -> T): T =
    withRefreshBinding(Dispatchers.Main.immediate, Dispatchers.IO, { CoreClient.attach(this) }, CoreClient::detach) {
        check(CoreClient.awaitConnected())
        block()
    }

/** ContentProvider.call has no path-based enforcement of its own. Check the exact write grant
 * and the Binder package before dropping the remote identity or inspecting any profile. */
class AutomationProvider : ContentProvider() {
    private val executing = AtomicBoolean()
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val app = requireNotNull(context)
        val name = callingPackage ?: throw SecurityException()
        val token = AutomationAccess.caller(app, name, Binder.getCallingUid()) ?: throw SecurityException()
        fun reply(code: String) = Bundle().apply { putString("result", code) }
        if (extras != null || (method == "exit") != (arg != null)) return reply("invalid_arguments")
        if (!executing.compareAndSet(false, true)) return reply("busy")
        val identity = Binder.clearCallingIdentity()
        try {
            if (AutomationAccess.grant(app, name) != token) return reply("denied")
            return reply(when (method) {
                "connect" -> if (!VpnDisclosureStore(app).isAccepted() || VpnService.prepare(app) != null) "consent_required"
                    else { WeaveVpnService.start(app); "accepted" }
                "disconnect" -> runBlocking {
                    app.withVpnState {
                        val state = VpnRuntimeState.snapshot.value
                        when {
                            state.systemManagedSession || state.systemAlwaysOn == true -> "always_on"
                            state.state == ConnectionState.DISCONNECTED -> "disconnected"
                            AutomationAccess.grant(app, name) != token -> "denied"
                            else -> { WeaveVpnService.stop(app); "accepted" }
                        }
                    }
                }
                "exit" -> {
                    val store = GroupProfileStore(app, SubscriptionRepository(app))
                    val profile = store.read()
                    val target = automationTarget(requireNotNull(arg), profile.nodes, profile.groups)
                        ?: return reply("unknown_exit")
                    if (AutomationAccess.grant(app, name) != token) return reply("denied")
                    store.changeDefault(profile.epoch, target)
                    AutomationAccess.revisions.update { it + 1 }
                    WeaveVpnService.reloadIfRunning(app)
                    "saved"
                }
                "refresh" -> AutomationAccess.refresh(app, name, token)
                "refreshResult" -> AutomationAccess.result(app, name)
                else -> "unknown_command"
            })
        } catch (_: IllegalArgumentException) {
            return reply("invalid_target")
        } catch (_: Exception) {
            return reply("unavailable")
        } finally {
            Binder.restoreCallingIdentity(identity)
            executing.set(false)
        }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?): Cursor = throw UnsupportedOperationException()
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException()
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException()
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException()
}

class AutomationRefreshJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        val name = params.extras.getString("package") ?: return false
        val token = params.extras.getString("token") ?: return false
        task = scope.launch {
            withContext(Dispatchers.IO) {
                val result = try {
                    withVpnState {
                        SubscriptionAutoUpdater(applicationContext).runAuthorized {
                            AutomationAccess.grant(applicationContext, name) == token
                        }
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { "failed" }
                AutomationAccess.record(applicationContext, name, token, result)
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        task?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
