package io.weave.client.transfer

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import io.weave.client.security.AndroidKeystoreSecretBox
import io.weave.client.subscription.SubscriptionDNSResolver
import io.weave.client.subscription.SubscriptionRepository
import java.io.File
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.json.JSONObject

/** Only encrypted snapshots move automatically. Import always goes through a fresh restore preview. */
internal class DavSync(context: Context) {
    private val app = context.applicationContext
    private val prefs = app.getSharedPreferences("dav-schedule-v1", Context.MODE_PRIVATE)
    private val scheduler = app.getSystemService(JobScheduler::class.java)
    private val staged = DavIncomingStage(app.noBackupFilesDir, ::AtomicDavIncomingBlob)
    private val box = AndroidKeystoreSecretBox()

    data class Status(val enabled: Boolean, val lastRun: Long, val failed: Boolean, val pending: String?)

    // Scheduling and deduplication depend on a confirmed write, including after a restart.
    private inline fun save(change: SharedPreferences.Editor.() -> Unit) {
        check(prefs.edit().apply(change).commit())
    }

    fun status() = synchronized(lock) {
        Status(prefs.contains("id"), prefs.getLong("last", 0L), prefs.getBoolean("failed", false),
            prefs.getString("incoming", null))
    }

    fun enable(address: String, user: String, login: String, password: String) {
        DavFolder(address, user, login)
        require(password.length >= BackupCodec.MIN_PASSPHRASE_LENGTH && password != login)
        val id = UUID.randomUUID().toString()
        val payload = JSONObject().put("url", address).put("user", user).put("login", login)
            .put("password", password).toString().toByteArray()
        val record = try { box.encrypt(payload, aad(id)) } finally { payload.fill(0) }
        val job = JobInfo.Builder(ID, ComponentName(app, DavSyncJob::class.java))
            .setPeriodic(TimeUnit.HOURS.toMillis(6))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
            .setRequiresBatteryNotLow(true).setPersisted(true).build()
        synchronized(lock) {
            check(!prefs.contains("id"))
            save { clear().putString("id", id).putString("config", record) }
            try {
                // A prior failed disable may have cleared in-memory preferences only. Retire
                // incoming files strictly after this replacement configuration is confirmed.
                staged.clear()
                check(requireNotNull(scheduler).schedule(job) == JobScheduler.RESULT_SUCCESS)
            } catch (error: Exception) {
                save { clear() }
                throw error
            }
        }
    }

    fun disable() = synchronized(lock) {
        save { clear() }
        scheduler?.cancel(ID)
        staged.clear()
    }

    fun incoming(expected: String): ByteArray = synchronized(lock) {
        check(prefs.getString("incoming", null) == expected)
        staged.open(expected, prefs.getBoolean("incomingVersioned", false)).use {
            BackupFileReader.read(it, BackupCodec.MAX_BACKUP_BYTES) {}
        }
    }

    suspend fun run(remote: WebDavSnapshots, backup: WeaveBackup) {
        val id = prefs.getString("id", null) ?: return
        val job = currentCoroutineContext()
        fun current() {
            job.ensureActive()
            if (prefs.getString("id", null) != id) throw CancellationException("Disabled")
        }
        try {
            val encrypted = requireNotNull(prefs.getString("config", null))
            val bytes = box.decrypt(encrypted, aad(id))
            val config = try { JSONObject(bytes.decodeToString()) } finally { bytes.fill(0) }
            val folder = DavFolder(config.getString("url"), config.getString("user"), config.getString("login"))
            val password = config.getString("password").toCharArray()
            try {
                current()
                val versions = remote.list(folder)
                val own = prefs.getStringSet("own", emptySet()).orEmpty()
                var unreadable = prefs.getString("unreadable", null)?.takeIf { it in versions }
                val latest = DavSyncPolicy.nextIncoming(versions, own, prefs.getString("incoming", null), unreadable)
                if (latest != null) {
                    current()
                    val data = remote.download(folder, latest)
                    current()
                    // Authenticate the file before it can replace a previously staged version.
                    val opened = try {
                        backup.preview(BackupCodec.decrypt(data, password))
                        true
                    } catch (_: IllegalArgumentException) {
                        // Written with another password or by a newer version. It must neither stop
                        // this device's own backups nor be downloaded again in every window.
                        false
                    }
                    if (!opened) unreadable = latest
                    if (opened) synchronized(lock) {
                        current()
                        staged.publish(latest, data) {
                            current()
                            save { putString("incoming", latest).putBoolean("incomingVersioned", true) }
                        }
                    }
                }
                current()
                val (digest, data) = backup.changedSnapshot(password, prefs.getString("sent", null))
                val published = if (data != null) {
                    current()
                    remote.upload(folder, data)
                } else null
                synchronized(lock) {
                    current()
                    val uploaded = if (published == null) own else own.intersect(versions.toSet()) + published
                    save {
                        putBoolean("failed", DavSyncPolicy.needsAttention(unreadable, uploaded))
                        putString("unreadable", unreadable)
                        putLong("last", System.currentTimeMillis())
                        if (published != null) {
                            putString("sent", digest)
                            putStringSet("own", uploaded)
                        }
                    }
                    // This commit also confirms the current incoming pointer after a prior failed
                    // commit. Only now may obsolete staging files be retired.
                    staged.prune(prefs.getString("incoming", null), prefs.getBoolean("incomingVersioned", false))
                }
            } finally { password.fill('\u0000') }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            synchronized(lock) {
                current()
                save { putBoolean("failed", true) }
            }
            throw error
        }
    }

    private fun aad(id: String) = "weave-dav-sync-v1:$id".toByteArray()

    private companion object {
        const val ID = 4110
        val lock = Any()
    }
}

internal class AtomicDavIncomingBlob(file: File) : DavIncomingStage.Blob {
    private val stored = AtomicFile(file)

    override fun openRead(): java.io.InputStream? = try {
        stored.openRead()
    } catch (missing: java.io.FileNotFoundException) {
        if (stored.baseFile.exists()) throw missing
        null
    }

    override fun write(data: ByteArray) {
        val output = stored.startWrite()
        try {
            output.write(data)
            stored.finishWrite(output)
        } catch (error: Exception) {
            stored.failWrite(output)
            throw error
        }
    }

    override fun delete() = stored.delete()
}

class DavSyncJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var running: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        running?.cancel()
        running = scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val app = applicationContext
                    DavSync(app).run(WebDavSnapshots(SubscriptionDNSResolver.forContext(app)::resolve),
                        WeaveBackup(app, SubscriptionRepository(app)))
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // The panel reports a failure. Wait for the next scheduled window to avoid repeated requests.
            }
            jobFinished(params, false)
        }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.cancel()
        return false
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
