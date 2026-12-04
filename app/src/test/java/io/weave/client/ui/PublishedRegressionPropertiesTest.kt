package io.weave.client.ui

import io.weave.client.core.diagnostics.CommonEndpointReport
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.subscription.LocalSubscriptionNameLimit
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PublishedRegressionPropertiesTest {
    @Test fun displayedNameIsTheLongestWholeScalarPrefixWithinEightyUtf16Units() {
        val random = Random(2864)
        repeat(3000) {
            val cps = List(random.nextInt(180)) {
                when (random.nextInt(3)) {
                    0 -> random.nextInt(32, 126)
                    1 -> random.nextInt(0x4e00, 0x9fff)
                    else -> random.nextInt(0x10000, 0x110000)
                }
            }
            val s = String(cps.toIntArray(), 0, cps.size)
            val actual = LocalSubscriptionNameLimit.truncate(s)
            val prefix = buildString {
                for (c in cps) { if (length + Character.charCount(c) > 80) break; appendCodePoint(c) }
            }
            assertEquals(prefix, actual)
            assertEquals(actual, LocalSubscriptionNameLimit.truncate(actual))
        }
    }

    @Test fun appearanceSlotsAreIndependentOfWhichScreenOrFilterWasVisitedFirst() {
        repeat(100) { seed ->
            val history = WeaveEntranceHistory()
            val values = mutableSetOf<Pair<EntranceRowSlots,Int>>()
            val random = Random(seed)
            repeat(400) {
                val screen = EntranceRowSlots.entries.random(random)
                val i = random.nextInt(-3, 24)
                val key = screen.key(i)
                val count = if (screen == EntranceRowSlots.ROUTES) 14 else 6
                if (i !in 0 until count) assertNull(key)
                else assertEquals("seed=$seed screen=$screen i=$i", values.add(screen to i), history.claim(key!!))
            }
        }
    }

    @Test fun repeatedDismissalsDoNotResurrectOrInventDiagnosticResults() {
        val recent = CommonEndpointReport(1, emptyList(), 12)
        val ip = IpQualityReport(1, null, null, null, emptyList(), emptyList(), 0, 2, 25)
        for (running in listOf(false,true)) for (stale in listOf(false,true)) for (hasReport in listOf(false,true)) {
            val before = if (hasReport) recent else null
            val oldIp = if (hasReport) ip else null
            val endpoints = CommonEndpointProbeState(running = running, report = before, stale = stale).stopped()
            val quality = IpQualityProbeState(running = running, report = oldIp, stale = stale).stopped()
            assertSame(before, endpoints.report)
            assertSame(oldIp, quality.report)
            for ((active, historical) in listOf(endpoints.running to endpoints.stale, quality.running to quality.stale)) {
                assertFalse(active)
                assertEquals(stale || running && hasReport, historical)
            }
            assertEquals(endpoints, endpoints.stopped())
            assertEquals(quality, quality.stopped())
        }
    }

    @Test fun localeTablesPreserveTheirDistinctFallbackContracts() {
        val publicRows = listOf<(String,String) -> String?>(::nodeReviewCopy, ::subscriptionPolicyCopy)
        val keys = listOf("正在读取", "此订阅的更新周期")
        val knownLanguages = listOf("en","ja","fr","de","es","ko","ar","hi","ru")
        for ((lookup, key) in publicRows.zip(keys)) {
            for (language in knownLanguages) {
                val value = lookup(key, language)
                assertFalse("$language $key", value.isNullOrBlank())
                assertEquals(value, lookup(key, language.uppercase() + "-US"))
            }
            assertNull(lookup(key,"fi"))
            assertEquals(key, lookup(key,"zh-HK"))
            assertEquals(lookup(key,"zh-TW"), lookup(key,"zh-Hant"))
            for (tag in knownLanguages) assertNull(lookup("custom:🪷",tag))
        }
        for ((lookup,key) in listOf<Pair<(String,String)->String?,String>>(
                ::routeReviewCopy to "检查路由 YAML", ::laneALocalize to "模块变更预览")) {
            assertEquals(lookup(key,"en"), lookup(key,"fi"))
            assertEquals(key, lookup(key,"zh-CN"))
            for (tag in listOf("zh-TW","zh-HK","zh-MO","zh-Hant-HK"))
                assertEquals(lookup(key,"zh-Hant"), lookup(key,tag))
        }
        assertNull(routeReviewCopy("custom:🪷","fi"))
        assertEquals("custom:🪷", laneALocalize("custom:🪷","fi"))
    }
}
