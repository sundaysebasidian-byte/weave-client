package io.weave.client.subscription

import java.util.UUID

internal data class CmfaDocument(val id: String, val name: String, val mime: String)

/** Metadata paths mirror CMFA's official Picker/FilesProvider; only selected content is opened. */
internal object CmfaProfileCatalogue {
    private const val DIRECTORY = "vnd.android.document/directory"
    fun records(rootId: String, root: CmfaDocument, children: (String) -> List<CmfaDocument>,
        read: (String) -> String): List<ClientSourceRecord> {
        val profiles = if (rootId == "/") children(rootId) else listOf(root)
        require(profiles.size <= 256) { "订阅文件格式无效" }
        val seen = HashSet<String>()
        return profiles.mapNotNull { profile ->
            if (profile.mime != DIRECTORY) return@mapNotNull null
            val uuid = profile.id.removePrefix("/")
            val valid = profile.id == "/$uuid" && uuid.length == 36 &&
                try { UUID.fromString(uuid).toString() == uuid.lowercase() } catch (_: IllegalArgumentException) { false }
            if (!valid) {
                // A root can contain unrelated folders; never query them. Choosing such
                // a folder directly still fails rather than broadening the user's grant.
                require(rootId == "/") { "请选择 CMFA 的配置目录" }
                return@mapNotNull null
            }
            if (!seen.add(profile.id)) return@mapNotNull null
            val configId = profile.id + "/config.yaml"
            val available = try {
                children(profile.id).any { it.id == configId && it.mime != DIRECTORY }
            } catch (cancelled: java.util.concurrent.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
            val name = normalizedSubscriptionName(profile.name, "Imported subscription")
            ClientSourceRecord(ClientSourceEntry(UUID.randomUUID().toString(), name, available,
                if (available) null else "无法读取所选订阅文件"), "local://user-selected-file") {
                require(available) { "无法读取所选订阅文件" }
                CmfaProviderSnapshot.materialize(read(configId)) { relative -> read(profile.id + "/" + relative) }
            }
        }
    }
}
