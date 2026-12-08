package io.weave.client.subscription

import io.weave.client.data.utf8SizeUpTo

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import java.util.UUID

/** The only access is through CMFA's public DocumentsProvider and the user's SAF URI grant. */
internal class CmfaDocumentsSource(private val resolver: ContentResolver, private val reader: LocalSubscriptionReader = LocalSubscriptionReader()) {
    fun catalogue(tree: Uri, checkActive: () -> Unit): List<ClientSourceRecord> {
        require(tree.scheme == "content" && DocumentsContract.isTreeUri(tree) && ClientSourceCapabilities.isCmfaAuthority(tree.authority)) {
            "请选择 CMFA 的配置目录"
        }
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = query(DocumentsContract.buildDocumentUriUsingTree(tree, rootId), checkActive).single()
        require(root.mime == DocumentsContract.Document.MIME_TYPE_DIR) { "请选择 CMFA 的配置目录" }
        return CmfaProfileCatalogue.records(rootId, root, { id ->
            query(DocumentsContract.buildChildDocumentsUriUsingTree(tree, id), checkActive)
        }, { read(tree, it) })
    }
    private fun read(tree: Uri, id: String): String = resolver.openInputStream(DocumentsContract.buildDocumentUriUsingTree(tree, id))
        ?.use(reader::read) ?: throw SubscriptionImportException("无法读取所选订阅文件")
    private fun query(uri: Uri, checkActive: () -> Unit): List<CmfaDocument> {
        checkActive()
        return resolver.query(uri, arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME, DocumentsContract.Document.COLUMN_MIME_TYPE), null, null, null)?.use { cursor ->
            val result = mutableListOf<CmfaDocument>()
            while (true) {
                checkActive()
                if (!cursor.moveToNext()) break
                require(result.size < 256) { "订阅文件格式无效" }
                result += CmfaDocument(cursor.getString(0), cursor.getString(1), cursor.getString(2))
            }
            result
        } ?: throw SubscriptionImportException("无法读取所选订阅文件")
    }
}

/** Copies only granted provider-cache data, preserving existing override/filter validation. */
internal object CmfaProviderSnapshot {
    fun materialize(input: String, readProvider: (String) -> String): String {
        val plain = ClashSubscriptionDocument.unwrap(input)
        val parsedRoot = ClashSubscriptionDocument.readRootWithKey(plain, "proxy-providers") ?: return input
        var remaining = 20 * 1024 * 1024
        fun account(text: String) {
            remaining -= requireNotNull(utf8SizeUpTo(text, remaining)) { "订阅内容超过大小限制" }
        }
        account(input)
        val root = parsedRoot.toMutableMap()
        val providers = root["proxy-providers"] as? Map<*, *> ?: throw SubscriptionImportException("订阅节点集合格式无效")
        require(providers.size <= 16) { "订阅引用的节点集合过多" }
        val snapshots = mutableMapOf<String, Pair<Int, List<Map<String, Any?>>>>()
        root["proxy-providers"] = providers.mapValues { (_, raw) ->
            val provider = (raw as? Map<*, *>)?.entries?.associate { it.key.toString() to it.value }?.toMutableMap()
                ?: throw SubscriptionImportException("订阅节点集合格式无效")
            if (provider["type"]?.toString()?.lowercase() == "file") {
                val path = safeProviderPath(provider["path"] as? String ?: "")
                val (bytes, nodes) = snapshots.getOrPut(path) {
                    val text = readProvider(path)
                    val bytes = requireNotNull(utf8SizeUpTo(text, remaining)) { "订阅内容超过大小限制" }
                    val child = ClashYamlCodec.read(ClashSubscriptionDocument.unwrap(text))
                    require(!child.containsKey("proxy-providers")) { "不支持循环或多层节点集合" }
                    val nodes = ClashYamlCodec.nodes(child)
                    require(nodes.isNotEmpty()) { "订阅中没有可用节点" }
                    bytes to nodes
                }
                require(bytes <= remaining) { "订阅内容超过大小限制" }
                remaining -= bytes
                provider["type"] = "inline"; provider["payload"] = nodes; provider.remove("path")
            }
            provider
        }
        return ClashYamlCodec.write(root)
    }
    fun safeProviderPath(raw: String): String {
        val value = raw.removePrefix("./")
        require(value.startsWith("providers/") && value.length <= 512 && '\\' !in value && ':' !in value && '\u0000' !in value &&
            value.split('/').none { it.isBlank() || it == "." || it == ".." }) { "节点集合文件路径不安全" }
        return value
    }
}
