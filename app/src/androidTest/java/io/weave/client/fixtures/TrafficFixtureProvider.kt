package io.weave.client.fixtures

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process
import java.net.InetSocketAddress
import java.net.Socket

/** Opens one synthetic connection as the test APK's own UID. Only the app under test may ask for it. */
class TrafficFixtureProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val manager = requireNotNull(context).packageManager
        check(manager.checkSignatures(Binder.getCallingUid(), Process.myUid()) == android.content.pm.PackageManager.SIGNATURE_MATCH)
        val received = runCatching {
            Socket().use { client ->
                client.soTimeout = 5_000
                client.connect(InetSocketAddress(requireNotNull(arg), 443), 5_000)
                client.getOutputStream().apply { write("$method\n".toByteArray()); flush() }
                client.getInputStream().readBytes().size
            }
        }.getOrDefault(0)
        return Bundle().apply { putInt("received", received) }
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, sort: String?) = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}
