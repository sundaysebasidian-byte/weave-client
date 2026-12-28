package io.weave.client.core.engine

import io.weave.client.subscription.ClashYamlCodec
import org.junit.Assert.*
import org.junit.Test

class ConfigOverrideDnsMergeRegressionTest {
    private val names = object : ConfigOverride.Names {
        override fun group(name: String): String? = null
        override fun subscription(name: String): String? = null
        override val subscriptions = emptyList<String>()
    }

    @Test fun largeFilterMergePreservesExactNewOrderOldItemsAndOtherDnsSections() {
        val existing = List(128) { "+.old-$it.invalid" }
        val imports = List(256) { if (it % 3 == 0) "+.old-${it % 128}.invalid" else "+.new-$it.invalid" }
        val input = "dns:\n  fake-ip-filter:\n" + imports.joinToString("") { "    - \"$it\"\n" } +
            "  use-hosts: false\n"
        val base = "mode: rule\ndns:\n  enable: true\n  use-hosts: true\n  fake-ip-filter:\n" +
            existing.joinToString("") { "    - \"$it\"\n" } +
            "  nameserver:\n    - \"https://dns.example.invalid/dns-query\"\nproxy-groups:\n  - name: DEFAULT\n"
        val result = ConfigOverride.parse(input).merge(base, names)
        val dns = ClashYamlCodec.read(result)["dns"] as Map<*, *>
        assertEquals(imports.distinct().filterNot { it in existing } + existing, dns["fake-ip-filter"])
        assertEquals(listOf("https://dns.example.invalid/dns-query"), dns["nameserver"])
        assertEquals(false, dns["use-hosts"])
    }

    @Test fun existingRealAddressDnsDoesNotGetAFakeIpFilter() {
        val base = "mode: rule\ndns:\n  enable: true\n  nameserver:\n    - \"https://dns.example.invalid/dns-query\"\nproxy-groups:\n  - name: DEFAULT\n"
        val result = ConfigOverride.parse("dns:\n  fake-ip-filter: [\"+.new.invalid\"]\n").merge(base, names)
        val dns = ClashYamlCodec.read(result)["dns"] as Map<*, *>
        assertFalse(dns.containsKey("fake-ip-filter"))
        assertEquals(listOf("https://dns.example.invalid/dns-query"), dns["nameserver"])
    }
}
