package io.weave.client.data

import android.content.Context
import android.content.SharedPreferences
import android.util.AtomicFile
import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Explicit cross-process snapshots and serialized durable edits of the existing XML files.
 * No Android per-process cache, no Binder payload limit, no plaintext migration of encrypted data.
 * Acquire a new snapshot for each read operation; edits merge only changed keys under the lock.
 */
internal fun Context.crossProcessPreferences(name: String): SharedPreferences =
    TransactionalPreferences(applicationContext, name)

private class TransactionalPreferences(context: Context, name: String) : SharedPreferences {
    private val appContext = context.applicationContext
    private val directory = File(context.applicationInfo.dataDir, "shared_prefs")
    private val file = File(directory, "$name.xml")
    private val atomicFile = AtomicFile(file)
    init { require(name in STORES) { "Unknown settings store" } }
    // Load lazily on first read so write-only `crossProcessPreferences(name).edit()...commit()`
    // callers skip a redundant file lock and full XML parse before Editor.commit()'s locked read.
    @Volatile private var loadedSnapshot: Map<String, Any>? = null

    private fun currentSnapshot(): Map<String, Any> {
        loadedSnapshot?.let { return it }
        return transaction { loadedSnapshot ?: read().also { loadedSnapshot = it } }
    }

    private fun <T> transaction(block: () -> T): T = ProfileStorage.access(appContext) { synchronized(LOCKS.getOrPut(file.path) { Any() }) {
        check(directory.isDirectory || directory.mkdirs()) { "Settings directory unavailable" }
        RandomAccessFile(File(directory, "${file.name}.weave.lock"), "rw").channel.use { channel ->
            channel.lock().use { block() }
        }
    } }

    private fun read(): MutableMap<String, Any> {
        if (!file.exists() && !File(file.path + ".bak").exists()) return linkedMapOf()
        return atomicFile.openRead().use { input ->
            val parser = Xml.newPullParser().apply { setInput(input, "UTF-8") }
            readPreferenceXml(parser)
        }
    }

    private fun write(values: Map<String, Any>) {
        val output = atomicFile.startWrite()
        try {
            val serializer = Xml.newSerializer().apply { setOutput(output, "UTF-8") }
            serializer.startDocument("UTF-8", true)
            serializer.startTag(null, "map")
            values.forEach { (key, value) ->
                val tag = when (value) {
                    is String -> "string"
                    is Set<*> -> "set"
                    is Int -> "int"
                    is Long -> "long"
                    is Float -> "float"
                    is Boolean -> "boolean"
                    else -> error("Unsupported settings value")
                }
                serializer.startTag(null, tag).attribute(null, "name", key)
                when (value) {
                    is String -> serializer.text(value)
                    is Set<*> -> value.forEach { item ->
                        serializer.startTag(null, "string").text(item as String).endTag(null, "string")
                    }
                    else -> serializer.attribute(null, "value", value.toString())
                }
                serializer.endTag(null, tag)
            }
            serializer.endTag(null, "map")
            serializer.endDocument()
            serializer.flush()
            output.fd.sync()
            atomicFile.finishWrite(output)
            // AtomicFile logs some finish failures instead of throwing (including failed rename).
            check(file.isFile && !File(file.path + ".new").exists() && !File(file.path + ".bak").exists()) {
                "Unable to commit settings file"
            }
        } catch (failure: Throwable) {
            atomicFile.failWrite(output)
            throw failure
        }
    }

    override fun getAll(): MutableMap<String, *> = currentSnapshot().let { current ->
        current.mapValuesTo(LinkedHashMap(current.size + current.size / 3 + 1)) { (_, value) ->
            if (value is Set<*>) value.toSet() else value
        }
    }
    override fun contains(key: String) = currentSnapshot().containsKey(key)
    override fun getString(key: String, defValue: String?) = currentSnapshot()[key]?.let { it as String } ?: defValue
    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (currentSnapshot()[key] as Set<String>?)?.toMutableSet() ?: defValues?.toMutableSet()
    override fun getInt(key: String, defValue: Int) = currentSnapshot()[key]?.let { it as Int } ?: defValue
    override fun getLong(key: String, defValue: Long) = currentSnapshot()[key]?.let { it as Long } ?: defValue
    override fun getFloat(key: String, defValue: Float) = currentSnapshot()[key]?.let { it as Float } ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = currentSnapshot()[key]?.let { it as Boolean } ?: defValue
    override fun edit(): SharedPreferences.Editor = Editor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) {
        throw UnsupportedOperationException("Acquire a fresh snapshot after an IPC update")
    }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Editor : SharedPreferences.Editor {
        private val changed = linkedMapOf<String, Any?>()
        private var clear = false
        override fun putString(key: String, value: String?): SharedPreferences.Editor { changed[key] = value; return this }
        override fun putStringSet(key: String, value: MutableSet<String>?): SharedPreferences.Editor { changed[key] = value?.toSet(); return this }
        override fun putInt(key: String, value: Int): SharedPreferences.Editor { changed[key] = value; return this }
        override fun putLong(key: String, value: Long): SharedPreferences.Editor { changed[key] = value; return this }
        override fun putFloat(key: String, value: Float): SharedPreferences.Editor { changed[key] = value; return this }
        override fun putBoolean(key: String, value: Boolean): SharedPreferences.Editor { changed[key] = value; return this }
        override fun remove(key: String): SharedPreferences.Editor { changed[key] = null; return this }
        override fun clear(): SharedPreferences.Editor { clear = true; return this }
        override fun commit(): Boolean = transaction {
            val current = if (clear) linkedMapOf() else read()
            var dirty = clear
            for ((key, value) in changed) {
                if (value == null) {
                    if (current.remove(key) != null) dirty = true
                } else if (current.put(key, value) != value) {
                    dirty = true
                }
            }
            // AtomicFile.openRead has already recovered or cleaned interrupted prior writes.
            // Unchanged values do not need serialization, disk sync or a replacement inode.
            if (dirty || !file.isFile) write(current)
            loadedSnapshot = current
            changed.clear()
            clear = false
            true
        }
        override fun apply() { commit() }
    }

    private companion object {
        val LOCKS = ConcurrentHashMap<String, Any>()
        val STORES = setOf(
            "runtime_settings_v1", "app_routes_v1", "recovery_vault_v1",
            "offline_policy_packs_v1", "encrypted_subscriptions_v1", LanShareGrantStore.PREFERENCES,
            TrustedLanStore.PREFERENCES, TrustedLanStore.PAUSE_PREFERENCES,
            AppControlStore.CONTROLS, AppControlStore.USAGE, HotspotStore.PREFERENCES,
        )
    }
}

/** A malformed or duplicate persisted preference must not be interpreted as a partially
 * valid snapshot. Standard Android XML and the exact existing writer remain compatible. */
internal fun readPreferenceXml(parser: XmlPullParser): MutableMap<String, Any> {
    // Consume the actual document boundary, not merely the first matching root.
    fun boundary(): Int {
        while (true) {
            when (val event = parser.nextToken()) {
                XmlPullParser.COMMENT -> Unit
                XmlPullParser.TEXT, XmlPullParser.IGNORABLE_WHITESPACE -> require(parser.isWhitespace) { "Invalid settings XML boundary" }
                XmlPullParser.START_TAG, XmlPullParser.END_DOCUMENT -> return event
                else -> error("Invalid settings XML boundary")
            }
        }
    }
    val values = linkedMapOf<String, Any>()
    require(boundary() == XmlPullParser.START_TAG && parser.name == "map") { "Invalid settings file" }
    while (true) {
        val event = parser.nextTag()
        if (event == XmlPullParser.END_TAG) {
            require(parser.name == "map") { "Invalid settings root ending" }
            break
        }
        require(event == XmlPullParser.START_TAG) { "Invalid settings entry" }
        val key = requireNotNull(parser.getAttributeValue(null, "name"))
        require(key !in values) { "Duplicate settings key" }
        val tag = parser.name
        val value: Any = when (tag) {
            "string" -> parser.nextText()
            "set" -> {
                val strings = linkedSetOf<String>()
                while (parser.nextTag() == XmlPullParser.START_TAG) {
                    require(parser.name == "string") { "Invalid settings set member" }
                    strings.add(parser.nextText())
                    require(parser.eventType == XmlPullParser.END_TAG && parser.name == "string") { "Invalid settings set member ending" }
                }
                strings
            }
            else -> {
                val raw = requireNotNull(parser.getAttributeValue(null, "value"))
                val typed: Any = when (tag) {
                    "int" -> raw.toInt()
                    "long" -> raw.toLong()
                    "float" -> raw.toFloat()
                    "boolean" -> raw.toBooleanStrict()
                    else -> error("Unsupported settings type")
                }
                require(parser.nextTag() == XmlPullParser.END_TAG) { "Unexpected nested settings value" }
                typed
            }
        }
        require(parser.eventType == XmlPullParser.END_TAG && parser.name == tag) { "Invalid settings entry ending" }
        values[key] = value
    }
    require(boundary() == XmlPullParser.END_DOCUMENT) { "Trailing settings XML" }
    return values
}
