package io.weave.client.data

import android.content.Context
import androidx.core.content.edit

/** Servers the user typed for the measurements. They stay on this device and out of backups. */
internal class MeasureServerStore(context: Context) {
    private val preferences = context.getSharedPreferences("measure_servers_v1", Context.MODE_PRIVATE)

    enum class Key { DOWNLOAD, UPLOAD, STUN }

    operator fun get(key: Key): String = preferences.getString(key.name, null).orEmpty()

    operator fun set(key: Key, value: String) = preferences.edit { putString(key.name, value) }

    var customSpeed: Boolean
        get() = preferences.getBoolean("custom_speed", false)
        set(value) = preferences.edit { putBoolean("custom_speed", value) }

    var customStun: Boolean
        get() = preferences.getBoolean("custom_stun", false)
        set(value) = preferences.edit { putBoolean("custom_stun", value) }
}
