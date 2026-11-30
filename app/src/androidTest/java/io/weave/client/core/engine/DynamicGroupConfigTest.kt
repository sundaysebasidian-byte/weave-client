package io.weave.client.core.engine

import android.content.Context
import android.content.ContextWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.CustomProxyGroupStore
import io.weave.client.routing.CustomProxyGroupValidator
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRouteRuleStore
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.MemberFilter
import io.weave.client.subscription.ClashYamlCodec
import io.weave.client.subscription.SubscriptionPayloadParser
import io.weave.client.subscription.SubscriptionSecretStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.nio.file.Files
import java.util.UUID

/** Only reads the generated YAML as data; no VPN, listener, native profile execution or network request. */
@RunWith(AndroidJUnit4::class)
class DynamicGroupConfigTest {
    @Test fun savedNestedGroupFollowsProviderRefreshAndFailsClosedWhenLastMatchDisappears() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = Files.createTempDirectory(context.cacheDir.toPath(), "dynamic-fixture").toFile()
        val isolated = object : ContextWrapper(context) {
            override fun getApplicationContext(): Context = this
            override fun getCacheDir(): File = File(root, "cache").also { it.mkdirs() }
            override fun getNoBackupFilesDir(): File = File(root, "no-backup").also { it.mkdirs() }
            override fun getApplicationInfo() = android.content.pm.ApplicationInfo(context.applicationInfo).apply { dataDir = root.absolutePath }
            override fun getSharedPreferences(name: String, mode: Int) = context.getSharedPreferences(root.name + name, mode)
        }
        val store = SubscriptionSecretStore(isolated)
        val subId = UUID.randomUUID().toString()
        try {
            val parser = SubscriptionPayloadParser()
            fun replace(vararg names:String) {
                val payload = "proxies:\n" + names.joinToString("\n") {
                    "  - {name: $it, type: socks5, server: 127.0.0.1, port: 1}"
                }
                val normalized = parser.normalizeForMihomo(payload)
                store.save("Test","inline://fixture",normalized,parser.parse(normalized),id=subId)
            }
            val leaf = CustomProxyGroup(name="Moving",members=emptyList(),memberFilter=MemberFilter(subId,include="Zone",exclude="Slow"))
            val outer = CustomProxyGroup(name="Parent",members=emptyList(),childGroups=listOf(leaf.id))
            val groups = CustomProxyGroupStore(isolated)
            groups.save(listOf(leaf,outer))
            assertEquals(listOf(leaf,outer), groups.snapshot())
            val target = RouteTarget(RouteKind.GROUP,"fixture",groupId=outer.id)
            val assembler = MihomoConfigAssembler(isolated,secretStore=store)
            val childName = CustomProxyGroupValidator.groupName(leaf.id)
            val parentName = CustomProxyGroupValidator.groupName(outer.id)
            fun inspect(expected:String) {
                val compiled = assembler.assemble(emptyList(),RoutingMode.GLOBAL,target)
                val data = ClashYamlCodec.read(compiled.yaml)
                assertTrue(compiled.requiredNodeGroups.containsAll(listOf(childName,parentName)))
                val rows = (data["proxy-groups"] as List<*>).map { it as Map<*,*> }.associateBy { it["name"] }
                assertEquals(listOf(childName),rows.getValue(parentName)["proxies"])
                assertFalse(rows.getValue(parentName).containsKey("use"))
                assertTrue(rows.getValue(childName)["filter"].toString().contains(expected))
                val provider = (data["proxy-providers"] as Map<*,*>).values.single() as Map<*,*>
                assertEquals(listOf(expected),(provider["payload"] as List<*>).map { (it as Map<*,*>)["name"] })
            }
            LocalRouteRuleStore(isolated).edit { listOf(LocalRouteRule(
                type = LocalRuleType.EXPRESSION, value = "service.example.test & tcp & port:443",
                action = LocalRuleAction.REJECT, groupId = outer.id,
            )) }
            fun inspectRule(exit: String, available: Boolean) {
                val compiled = assembler.assemble(emptyList(), RoutingMode.RULE, RouteTarget(RouteKind.DIRECT, ""))
                val rules = ClashYamlCodec.read(compiled.yaml)["rules"] as List<*>
                assertTrue(rules.any { it.toString().startsWith("AND,") &&
                    "DOMAIN,service.example.test" in it.toString() && it.toString().endsWith(",$exit") })
                assertEquals(available, compiled.requiredNodeGroups.contains(parentName))
                assertEquals(available, compiled.requiredNodeGroups.contains(childName))
            }
            replace("Zone-A","Zone-Slow","Other"); inspect("Zone-A"); inspectRule(parentName, true)
            replace("Zone-B","Zone-Slow","Other"); inspect("Zone-B"); inspectRule(parentName, true)
            replace("Other")
            assertTrue(runCatching { assembler.assemble(emptyList(),RoutingMode.GLOBAL,target) }.isFailure)
            inspectRule("REJECT", false)
        } finally {
            if (store.list().any { it.id == subId }) store.delete(subId)
            root.deleteRecursively()
        }
    }
}
