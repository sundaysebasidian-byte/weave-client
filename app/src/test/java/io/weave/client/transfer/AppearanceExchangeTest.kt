package io.weave.client.transfer

import io.weave.client.domain.WeavePalette
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import org.junit.Assert.*
import org.junit.Test

class AppearanceExchangeTest {
    private fun signer() = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()

    @Test fun freshReceiverChallengeTrustAndReplay() {
        val sender = signer()
        val receiver = AppearanceInbox()
        val reply = AppearanceExchange.reply(receiver.begin(), WeavePalette.MINIMAL_PAPER, sender)
        val first = receiver.review(reply.text, null)
        assertEquals(reply.pin, first.pin)
        assertEquals(WeavePalette.MINIMAL_PAPER, first.palette)
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(first, null, false) }
        receiver.accept(first, null, true)
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(first, first.pin, false) }
        assertThrows(IllegalArgumentException::class.java) { receiver.review(reply.text, first.pin) }
        val fresh = receiver.begin()
        assertThrows(IllegalArgumentException::class.java) { receiver.review(reply.text, first.pin) }
        val next = AppearanceExchange.reply(fresh, WeavePalette.MINIMAL_DARK, sender)
        receiver.accept(receiver.review(next.text, first.pin), first.pin, false)
    }

    @Test fun otherReceiverCannotUseReplyAndTamperingFails() {
        val sender = signer()
        val a = AppearanceInbox()
        val b = AppearanceInbox()
        val reply = AppearanceExchange.reply(a.begin(), WeavePalette.MINIMAL_DARK, sender)
        b.begin()
        assertThrows(IllegalArgumentException::class.java) { b.review(reply.text, null) }
        listOf(reply.text.replace("MINIMAL_DARK", "MINIMAL_PAPER"),
            reply.text.replace("MINIMAL_DARK", "DNS"), reply.text + ".source", "x".repeat(513)).forEach {
            assertThrows(IllegalArgumentException::class.java) { a.review(it, null) }
        }
        assertEquals(WeavePalette.MINIMAL_DARK, a.review(reply.text, null).palette)
    }

    @Test fun wrongSignerAndRevokedOrSupersededPreviewCannotApply() {
        val receiver = AppearanceInbox()
        val request = receiver.begin()
        val good = AppearanceExchange.reply(request, WeavePalette.MINIMAL_PAPER, signer())
        val other = AppearanceExchange.reply(request, WeavePalette.MINIMAL_DARK, signer())
        val old = receiver.review(good.text, good.pin)
        assertThrows(IllegalArgumentException::class.java) { receiver.review(other.text, good.pin) }
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(old, good.pin, false) }
        val valid = receiver.review(good.text, good.pin)
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(valid, other.pin, true) }
        receiver.close()
        assertThrows(IllegalArgumentException::class.java) { receiver.accept(valid, null, true) }
        assertThrows(IllegalArgumentException::class.java) { receiver.review(other.text, null) }
    }

    @Test fun localEditAfterReviewIsNotOverwritten() {
        val initial = WeavePalette.MINIMAL_PAPER
        val target = WeavePalette.MINIMAL_DARK
        val change = ReviewedPaletteChange(initial, target)
        var writes = 0
        assertFalse(change.canApply(target))
        assertThrows(IllegalStateException::class.java) { change.apply(target) { writes++ } }
        assertEquals(0, writes)
        change.apply(initial) { assertEquals(target, it); writes++ }
        assertEquals(1, writes)
    }
}
