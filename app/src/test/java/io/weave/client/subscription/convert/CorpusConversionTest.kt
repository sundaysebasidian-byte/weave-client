package io.weave.client.subscription.convert

import io.weave.client.subscription.ClashProviderResolver
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionPreparation
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CorpusConversionTest {
    private val parser = SubscriptionPayloadParser()
    private val pipeline = SubscriptionPreparation(ClashProviderResolver(fetch = { error("No network") }), parser)

    /** The node as the core receives it: stored, and read back from storage. */
    private fun converted(case: SubscriptionCorpus.Case): Map<String, Any?> = runBlocking {
        val prepared = pipeline.prepareOffline(case.input)
        assertEquals(case.title, case.format, prepared.inputFormat)
        assertEquals(case.title, emptyList<SkippedNode>(), prepared.skipped)
        parser.runtimeNodes(prepared.first).single()
    }

    @Test fun everyCaseKeepsItsSettings() {
        val problems = SubscriptionCorpus.all.flatMap { case ->
            val node = runCatching { converted(case) }.getOrElse { return@flatMap listOf("${case.title}: $it") }
            case.fields.mapNotNull { (path, expected) ->
                val actual = path.split('.').fold<String, Any?>(node) { value, key -> (value as? Map<*, *>)?.get(key) }
                if (actual == expected) null else "${case.title}: $path is $actual instead of $expected"
            }
        }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    /** The CI step `tools/core-compat` reads this file and asks the pinned core to accept every node. */
    @Test fun writesTheNodesForTheCoreCheck() {
        val nodes = SubscriptionCorpus.all.mapIndexed { index, case -> converted(case) + ("name" to "$index ${case.title}") }
        // Text that looks like another YAML type must reach the core as it was written.
        val texts = ImportToleranceTest.AMBIGUOUS.map { text ->
            mapOf("name" to "text $text", "type" to "ss", "server" to "e.example", "port" to 1, "cipher" to "aes-128-gcm", "password" to text)
        }
        val target = File(System.getProperty("weave.coreCompat") ?: "build/core-compat", "nodes.yaml")
        target.parentFile.mkdirs()
        target.writeText(ClashYamlCodec.write(mapOf("proxies" to nodes + texts)))
        assertEquals(nodes.size + texts.size, ClashYamlCodec.nodes(ClashYamlCodec.read(target.readText())).size)
    }
}
