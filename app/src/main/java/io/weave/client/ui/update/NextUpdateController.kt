package io.weave.client.ui.update

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageInstaller
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.weave.client.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject

/** Which user-selected action a verified archive belongs to. Never persisted across process death. */
internal enum class NextApkAction { INSTALL, SAVE }

/** UI-process only. Nothing runs at boot or in the tunnel service. */
internal class NextUpdateController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val readInstalled: (Context) -> InstalledNextPackage? = NextApkTransfer::installedOfficial,
    private val preferenceStore: () -> SharedPreferences = {
        context.getSharedPreferences("next_release_check", Context.MODE_PRIVATE)
    },
    private val downloadApk: suspend (Context, NextRelease, (Int) -> Unit) -> File = NextApkTransfer::download,
    private val installApk: suspend (Context, NextRelease, File) -> Int = NextApkTransfer::install,
    private val saveApk: suspend (Context, NextRelease, File, Uri) -> Unit = NextApkTransfer::save,
    private val fetchLatest: suspend (String, Int, String) -> Pair<Boolean, NextRelease?> = NextReleaseFeed::latest,
) {
    private val prefs by lazy(preferenceStore)
    private var installed: InstalledNextPackage? = null
    private var operation: Job? = null
    private var automaticInFlight = false
    private var cancelRequested by mutableStateOf(false)
    private var temp: File? = null
    private val downloadPercent = MutableStateFlow(0)
    val downloadProgress = downloadPercent.asStateFlow()
    var ready by mutableStateOf(false); private set
    var eligible by mutableStateOf(false); private set
    var enabled by mutableStateOf(true); private set
    var busy by mutableStateOf(false); private set
    var staged by mutableStateOf(false); private set
    var verifiedAction by mutableStateOf<NextApkAction?>(null); private set
    private var confirmationLaunchedFor: Int? = null
    var installSessionId by mutableStateOf<Int?>(null); private set
    var pendingConfirm by mutableStateOf<Pair<Int, Intent>?>(null); private set
    var status by mutableStateOf<String?>(null); private set
    var release by mutableStateOf<NextRelease?>(null); private set
    var notice by mutableStateOf<NextRelease?>(null); private set

    val canCancel: Boolean
        get() = busy && !cancelRequested && (status == "CHECKING" || status == "DOWNLOADING")

    fun foreground() {
        if (busy || staged || (ready && (!eligible || !enabled))) return
        if (ready) {
            val now = System.currentTimeMillis()
            val last = prefs.getLong("attempt", 0L)
            if (now >= last && !NextRelease.due(now, last)) return
        }
        runOperation {
            if (!ready) {
                val snapshot = withContext(Dispatchers.IO) {
                    val current = readInstalled(context)?.takeIf { it.build > 0 && NextRelease.supportedAbi(it.abi) }
                    val cutoff = System.currentTimeMillis() - NextRelease.INTERVAL
                    context.cacheDir.listFiles { f ->
                        f.name.startsWith("next-update-") && f.name.endsWith(".apk") && f.lastModified() < cutoff
                    }?.forEach { it.delete() }
                    Triple(current, prefs.getBoolean("automatic", true),
                        current?.let { restore(prefs.getString("release", null), it) })
                }
                eligible = snapshot.first != null
                installed = snapshot.first
                enabled = snapshot.second
                release = snapshot.third
                ready = true
                if (!eligible) status = "INELIGIBLE" else if (release != null) status = "AVAILABLE"
            }
            if (eligible && enabled) check(manual = false)
        }
    }

    fun changeAutomatic(value: Boolean) {
        if (!ready || !eligible) return
        enabled = value
        prefs.edit().putBoolean("automatic", value).apply()
        if (!value) {
            notice = null
            if (automaticInFlight) {
                operation?.cancel()
                status = if (release == null) null else "AVAILABLE"
            }
        }
    }

    fun manual() {
        if (!ready || !eligible || busy || verifiedAction != null || installSessionId != null) return
        runOperation { check(manual = true) }
    }

    fun cancelCheckOrDownload() {
        val running = operation ?: return
        if (!canCancel || !running.isActive) return
        cancelRequested = true
        running.cancel()
    }

    private suspend fun check(manual: Boolean) {
        val current = installed ?: return
        automaticInFlight = !manual
        val reserved = withContext(Dispatchers.IO) {
            NextRelease.reserve(manual, System.currentTimeMillis(), { prefs.getBoolean("automatic", true) },
                { prefs.getLong("attempt", 0L) }, { prefs.edit().putLong("attempt", it).commit() })
        }
        if (!reserved) {
            if (manual) status = "STORAGE"
            return
        }
        status = "CHECKING"
        val (compatible, candidate) = try {
            withContext(Dispatchers.IO) { fetchLatest(BuildConfig.VERSION_NAME, current.build, current.abi) }
        } catch (e: FeedFailure) {
            currentCoroutineContext().ensureActive()
            status = e.status; return
        } catch (_: JSONException) {
            currentCoroutineContext().ensureActive()
            status = "INVALID_FEED"; return
        } catch (_: IOException) {
            currentCoroutineContext().ensureActive()
            status = "NETWORK"; return
        }
        if (!manual && !enabled) return
        if (candidate != null && candidate.abi != current.abi) {
            status = "INVALID_FEED"
            return
        }
        val previous = release
        if (staged && (candidate == null || previous == null || candidate.url != previous.url ||
                candidate.digest != previous.digest || candidate.size != previous.size || temp?.isFile != true)) {
            clearTemp()
        }
        release = candidate
        prefs.edit().putString("release", candidate?.let(::serialize)).apply()
        status = when {
            staged -> "VERIFIED"
            candidate != null -> "AVAILABLE"
            compatible -> "CURRENT"
            else -> "NO_COMPATIBLE"
        }
        // A newer manual result supersedes any unconsumed automatic notice.
        notice = if (manual) null else candidate
    }

    fun dismissNotice(shown: NextRelease) {
        if (notice === shown) notice = null
    }

    fun prepare(action: NextApkAction) {
        val candidate = release ?: return
        if (busy || !eligible || installSessionId != null || verifiedAction != null) return
        if (staged) {
            if (temp?.isFile == true) {
                verifiedAction = action
                return
            }
            // Android can remove cached files while Settings or the document picker is open.
            clearTemp()
        }
        runOperation {
            downloadPercent.value = 0
            status = "DOWNLOADING"
            try {
                temp = downloadApk(context, candidate) { downloadPercent.value = it }
                currentCoroutineContext().ensureActive()
                staged = true
                status = "VERIFIED"
                verifiedAction = action
            } catch (cancelled: CancellationException) {
                clearTemp()
                throw cancelled
            } catch (_: IOException) { status = "VERIFY_FAILED" }
              catch (_: SecurityException) { status = "VERIFY_FAILED" }
            finally { downloadPercent.value = 0 }
        }
    }

    /** A UI recreation, a return from Settings, or another resume must not replay this action. */
    fun takeVerifiedAction(): NextApkAction? {
        if (busy || !staged) return null
        return verifiedAction.also { verifiedAction = null }
    }

    /** Hands the verified APK to Android's installer, which asks the person to confirm. */
    fun install() {
        val apk = temp
        val candidate = release
        if (apk == null || candidate == null) {
            status = "RETRY_DOWNLOAD"
            return
        }
        if (busy || !staged || installSessionId != null) return
        pendingConfirm = null
        confirmationLaunchedFor = null
        NextInstallResults.clear()
        runOperation {
            status = "INSTALLING"
            try {
                installSessionId = installApk(context, candidate, apk)
            } catch (_: IOException) { failedTransfer(apk, "INSTALL_FAILED") }
              catch (_: SecurityException) { failedTransfer(apk, "INSTALL_FAILED") }
              catch (_: IllegalStateException) { failedTransfer(apk, "INSTALL_FAILED") }
        }
    }

    /** Android's answer to a committed session; a success replaces this process. */
    fun installResult(result: NextInstallResults.Result) {
        if (result.sessionId != installSessionId) return
        if (result.status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            if (confirmationLaunchedFor == result.sessionId) return
            val confirm = result.confirmIntent
            if (confirm != null) {
                pendingConfirm = result.sessionId to confirm
                return
            }
        }
        pendingConfirm = null
        installSessionId = null
        if (result.status == PackageInstaller.STATUS_SUCCESS) {
            clearTemp()
            release = null
            notice = null
            status = "CURRENT"
        } else {
            status = "INSTALL_FAILED"
        }
    }

    /** Clears the pending installer prompt once launched, or abandons the session if launch failed. */
    fun consumePendingConfirm(sessionId: Int, launched: Boolean) {
        if (pendingConfirm?.first != sessionId || installSessionId != sessionId) return
        pendingConfirm = null
        if (launched) confirmationLaunchedFor = sessionId
        if (!launched) {
            runCatching { context.packageManager.packageInstaller.abandonSession(sessionId) }
            installResult(NextInstallResults.Result(sessionId, PackageInstaller.STATUS_FAILURE))
        }
    }

    /** Android has not yet allowed Weave to install apps. */
    fun installPermissionNeeded() {
        if (staged && installSessionId == null) status = "INSTALL_PERMISSION"
    }

    fun save(destination: Uri) {
        val apk = temp
        val candidate = release
        if (apk == null || candidate == null) {
            // The result can arrive after process death: no unverified bytes may be written.
            status = "RETRY_DOWNLOAD"
            return
        }
        if (busy || !staged || installSessionId != null) return
        runOperation {
            status = "SAVING"
            try {
                saveApk(context, candidate, apk, destination)
                clearTemp()
                status = "SAVED"
            } catch (_: IOException) { failedTransfer(apk, "SAVE_FAILED") }
              catch (_: SecurityException) { failedTransfer(apk, "SAVE_FAILED") }
        }
    }

    fun discard() {
        if (!busy && installSessionId == null) {
            clearTemp()
            if (release != null) status = "AVAILABLE"
        }
    }

    fun close() {
        operation?.cancel()
        pendingConfirm = null
        clearTemp()
    }

    private fun failedTransfer(apk: File, failure: String) {
        if (apk.isFile) {
            status = failure
        } else {
            clearTemp()
            status = "RETRY_DOWNLOAD"
        }
    }

    private fun clearTemp() {
        verifiedAction = null
        temp?.delete(); temp = null; staged = false
    }

    private fun runOperation(block: suspend () -> Unit) {
        busy = true
        operation = scope.launch {
            try {
                block()
            } finally {
                if (cancelRequested) {
                    status = when {
                        staged && temp?.isFile != true -> {
                            clearTemp()
                            "RETRY_DOWNLOAD"
                        }
                        staged -> "VERIFIED"
                        release != null -> "AVAILABLE"
                        else -> null
                    }
                    cancelRequested = false
                }
                automaticInFlight = false
                busy = false
            }
        }
    }

    private fun serialize(r: NextRelease): String = JSONObject().put("tag", r.tag).put("name", r.name)
        .put("abi", r.abi).put("digest", "sha256:" + r.digest).put("size", r.size).put("url", r.url).toString()

    private fun restore(raw: String?, current: InstalledNextPackage): NextRelease? {
        if (raw == null) return null
        return try {
            val obj = JSONObject(raw)
            val tag = obj.getString("tag")
            // Historical records had no ABI field and could only have been ARM64.
            if (obj.has("abi")) {
                if (obj.optString("abi") != current.abi) return null
            } else if (current.abi != NextRelease.ARM64) return null
            NextRelease.parse(tag, false, tag.contains("-rc"), BuildConfig.VERSION_NAME,
                obj.getString("name"), obj.getString("digest"), obj.getLong("size"), obj.getString("url"),
                current.abi)?.takeIf { it.upgrades(BuildConfig.VERSION_NAME, current.build) }
        } catch (_: JSONException) { null }
    }
}
