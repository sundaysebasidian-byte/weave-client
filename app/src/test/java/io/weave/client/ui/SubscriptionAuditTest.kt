package io.weave.client.ui

import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.domain.WeaveLanguage
import io.weave.client.subscription.INLINE_IMPORT_SOURCE
import io.weave.client.subscription.LOCAL_IMPORT_SOURCE
import io.weave.client.subscription.MANUAL_SOCKS_SOURCE
import io.weave.client.subscription.QR_IMPORT_SOURCE
import io.weave.client.subscription.subscriptionOrigin
import org.junit.Assert.*
import org.junit.Test

class SubscriptionAuditTest {
    @Test fun inMemoryDraftIsNotPrintableOrReplayableAndIsClearedWhenClosed() {
        val draft = SubscriptionImportDraft()
        draft.open(SubscriptionSourceKind.QR_CODE, guide = true)
        assertTrue(draft.consume(SubscriptionSourceKind.QR_CODE))
        draft.name = "Local fixture"
        draft.text = "https://example.invalid/test\nss://fixture#demo"
        draft.cameraDenied = true
        assertFalse(draft.consume(SubscriptionSourceKind.QR_CODE))
        draft.open(SubscriptionSourceKind.LOCAL_FILE)
        assertNull(draft.startWith)
        assertTrue(draft.visible && draft.fromGuide)
        assertFalse(draft.toString().contains("fixture"))
        draft.close()
        assertFalse(draft.visible || draft.fromGuide || draft.cameraDenied)
        assertTrue(draft.name.isEmpty() && draft.text.isEmpty())
        assertNull(draft.startWith)
    }

    @Test fun remoteFormStaysFocusedOnTheLinkOnlyUntilItCloses() {
        val draft = SubscriptionImportDraft()
        draft.open(SubscriptionSourceKind.REMOTE, guide = true)
        assertTrue(draft.consume(SubscriptionSourceKind.REMOTE))
        assertTrue(draft.linkOnly)
        draft.close()
        draft.open()
        assertFalse(draft.linkOnly)
    }

    @Test fun wideSyntaxIsFlaggedButNamesAndOpaqueQueryStringsAreNotAltered() {
        assertTrue(hasWideLinkPunctuation("https：／／example.invalid"))
        assertTrue(hasWideLinkPunctuation("\n  ss://fixture＠example.invalid：8080"))
        assertFalse(hasWideLinkPunctuation("ss://fixture@example.invalid:8080#日本：大阪／東京"))
        assertFalse(hasWideLinkPunctuation("https://example.invalid/?label=一：二"))
        assertFalse(hasWideLinkPunctuation("name: 出口：一"))
        assertFalse(hasWideLinkPunctuation("a".repeat(100_000)))
    }

    @Test fun sourceClassificationNeverGuessesQrForManualOrUnknownData() {
        assertEquals(SubscriptionSourceKind.INLINE, subscriptionOrigin(INLINE_IMPORT_SOURCE))
        assertEquals(SubscriptionSourceKind.INLINE, subscriptionOrigin(MANUAL_SOCKS_SOURCE))
        assertEquals(SubscriptionSourceKind.QR_CODE, subscriptionOrigin(QR_IMPORT_SOURCE))
        assertEquals(SubscriptionSourceKind.LOCAL_FILE, subscriptionOrigin(LOCAL_IMPORT_SOURCE))
        assertEquals(SubscriptionSourceKind.REMOTE, subscriptionOrigin("HTTPS://example.invalid/feed"))
        assertEquals(SubscriptionSourceKind.UNKNOWN, subscriptionOrigin("unrecognized"))
    }

    @Test fun englishCountsAgreeWithTheNounAndPreserveRawLabels() {
        fun render(text: String) = localizeWeaveText(text, WeaveLanguage.ENGLISH)
        for (count in listOf(0, 1, 2, 11, 21)) {
            val suffix = if (count == 1) "" else "s"
            assertEquals("$count node$suffix", render("$count 个节点"))
            assertEquals("$count node$suffix total", render("共 $count 个节点"))
            assertEquals("$count subscription$suffix", render("$count 个订阅"))
            assertEquals("Showing 0 of $count subscription$suffix", render("显示 0 / $count 个订阅"))
            assertEquals("Import $count subscription$suffix", render("确认导入 $count 个订阅"))
            assertEquals("$count compatible client$suffix detected", render("检测到 $count 个兼容客户端"))
        }
        val name = "Jenny's 1 nodes"
        assertTrue(render("将永久删除「$name」、加密订阅地址和 1 个节点。").endsWith("“$name”, the encrypted subscription URL and 1 node."))
        for (kind in SubscriptionSourceKind.entries) {
            val label = render(kind.label)
            assertNotEquals(kind.label, label)
            assertEquals("Source: $label", render("来源：$label"))
        }
    }
}
