package io.weave.client.core.ipc

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Process
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus

private const val TASKER_PACKAGE = "net.dinglisch.android.taskerm"

/** Local package identity only; this is not vendor authentication for sideloaded apps. */
internal fun mayReadTaskerStatus(
    callingPackage: String?,
    callingUid: Int,
    taskerUid: () -> Int?,
    hasReadGrant: () -> Boolean,
): Boolean = callingPackage == TASKER_PACKAGE && callingUid == taskerUid() && hasReadGrant()

internal object TaskerStatusAccess {
    private const val READ = Intent.FLAG_GRANT_READ_URI_PERMISSION
    const val COLUMN = "state"
    fun uri(context: Context): Uri = Uri.parse("content://${context.packageName}.tasker-status/status")

    enum class Access { NOT_INSTALLED, OFF, ON }

    private fun packageUid(context: Context): Int? = try {
        context.packageManager.getPackageUid(TASKER_PACKAGE, 0)
    } catch (_: PackageManager.NameNotFoundException) {
        null
    }

    fun state(context: Context): Access {
        val uid = packageUid(context) ?: return Access.NOT_INSTALLED
        return if (context.checkUriPermission(uri(context), Process.myPid(), uid, READ) == PackageManager.PERMISSION_GRANTED) {
            Access.ON
        } else Access.OFF
    }

    fun allow(context: Context) {
        if (packageUid(context) != null) context.grantUriPermission(TASKER_PACKAGE, uri(context), READ)
    }

    fun revoke(context: Context) = context.revokeUriPermission(TASKER_PACKAGE, uri(context), READ)

    fun callerAllowed(context: Context, packageName: String?, uid: Int): Boolean =
        mayReadTaskerStatus(packageName, uid, { packageUid(context) }) {
            context.checkCallingUriPermission(uri(context), READ) == PackageManager.PERMISSION_GRANTED
        }
}

internal fun taskerStatus(snapshot: VpnRuntimeSnapshot): String = when (snapshot.state) {
    ConnectionState.DISCONNECTED -> "disconnected"
    ConnectionState.CONNECTING -> "connecting"
    ConnectionState.ERROR -> "unavailable"
    ConnectionState.CONNECTED -> when (snapshot.pathStatus) {
        NetworkPathStatus.RECOVERING, NetworkPathStatus.WAITING_NETWORK -> "recovering"
        NetworkPathStatus.TUN_READY, NetworkPathStatus.VERIFIED -> "connected"
        else -> "unavailable"
    }
}

/** Exact read-only, temporary grant. No calls start the tunnel. */
class TaskerStatusProvider : ContentProvider() {
    override fun onCreate() = true

    override fun query(
        uri: Uri, projection: Array<out String>?, selection: String?,
        selectionArgs: Array<out String>?, sortOrder: String?,
    ): Cursor {
        val context = checkNotNull(context)
        if (!TaskerStatusAccess.callerAllowed(context, callingPackage, Binder.getCallingUid())) {
            throw SecurityException("Tasker status access has not been granted")
        }
        require(uri == TaskerStatusAccess.uri(context) &&
            (projection == null || projection.contentEquals(arrayOf(TaskerStatusAccess.COLUMN))) &&
            selection.isNullOrBlank() && selectionArgs.isNullOrEmpty() && sortOrder.isNullOrBlank()
        ) { "Only the fixed Tasker status column can be queried" }
        return MatrixCursor(arrayOf(TaskerStatusAccess.COLUMN), 1).apply {
            addRow(arrayOf(taskerStatus(VpnRuntimeState.snapshot.value)))
        }
    }

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri = throw UnsupportedOperationException("Read only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("Read only")
}
