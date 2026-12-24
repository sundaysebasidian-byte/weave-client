package io.weave.client.core.hotspot

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.os.Process

/** Receives the helper that root or adb started. Only those two accounts may call it. */
internal class HotspotHelperProvider : ContentProvider() {
    override fun onCreate() = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        val caller = Binder.getCallingUid()
        if (caller != 0 && caller != Process.SHELL_UID) throw SecurityException("Not allowed")
        if (method != OFFER) return null
        val helper = extras?.getBinder(HELPER) ?: return null
        if (!HotspotAccess.offered(IHotspotHelper.Stub.asInterface(helper))) {
            context?.let { HotspotShare.of(it).refresh() }
        }
        return Bundle().apply { putBinder(OWNER, HotspotAccess.owner) }
    }

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, sort: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

    companion object {
        const val OFFER = "offer"
        const val HELPER = "helper"
        const val OWNER = "owner"
    }
}
