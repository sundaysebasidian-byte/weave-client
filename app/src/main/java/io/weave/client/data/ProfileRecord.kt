package io.weave.client.data

import android.content.Context
import io.weave.client.security.AndroidKeystoreSecretBox
import org.json.JSONObject

/**
 * One encrypted JSON object of the current profile. A restored backup starts a new epoch, so a
 * record that the backup did not bring along no longer applies.
 */
internal class ProfileRecord(context: Context, private val key: String) {
    private val app = context.applicationContext
    private val box = AndroidKeystoreSecretBox()
    private val aad = key.encodeToByteArray()
    private val prefs get() = app.crossProcessPreferences(RUNTIME_SETTINGS_NAME)

    fun read(): JSONObject? = ProfileStorage.access(app) {
        val json = prefs.getString(key, null)?.let { JSONObject(box.decrypt(it, aad).decodeToString()) }
        json?.takeIf { it.getString(EPOCH) == ProfileStorage.restoreEpoch(app) }
    }

    fun write(value: JSONObject?) = ProfileStorage.access(app) {
        val editor = prefs.edit()
        if (value == null) editor.remove(key)
        else editor.putString(key, box.encrypt(value.put(EPOCH, ProfileStorage.restoreEpoch(app)).toString().encodeToByteArray(), aad))
        check(editor.commit()) { "Unable to save $key" }
    }

    private companion object {
        const val EPOCH = "epoch"
    }
}
