package io.weave.client.routing

import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.util.Base64
import org.junit.Assert.*
import org.junit.Test

private const val FIXTURE_SOURCE = "https://rules.example/feed"
private const val FIXTURE_TIME = 1_800_000_000L

internal fun fixturePublisher(curve: String = "secp256r1"): KeyPair = KeyPairGenerator.getInstance("EC").run {
    initialize(ECGenParameterSpec(curve))
    generateKeyPair()
}

internal fun signFixture(owner: KeyPair, source: String, behavior: String, version: Long, expiry: Long, body: String): String {
    // Independent producer: encode the public wire contract, not a signing helper from production.
    val message = listOf("WEAVE-SIGNED-RULES/1", source, behavior, version.toString(), expiry.toString(), body)
        .joinToString("\n").toByteArray(Charsets.UTF_8)
    val signature = Signature.getInstance("SHA256withECDSA").run {
        initSign(owner.private)
        update(message)
        Base64.getEncoder().encodeToString(sign())
    }
    return "WEAVE-SIGNED-RULES/1\n$version\n$expiry\n$signature\n$body"
}

class SignedRuleFeedTest {
    private val owner = fixturePublisher()
    private val pin = Base64.getEncoder().encodeToString(owner.public.encoded)
    private val trust = SignedRuleTrust(pin)
    private val endpoint = FIXTURE_SOURCE
    private val now = FIXTURE_TIME
    private val payload = "first.example\nsecond.example\n"

    private fun verify(signed: String, publisher: SignedRuleTrust = trust, source: String = endpoint, behavior: String = "DOMAIN") =
        SignedRuleFeed.verify(signed, publisher, source, behavior, now)

    @Test fun acceptsOnlyNewerAuthenticBodyAndDoesNotNormalizeAwayExactBytes() {
        val envelope = signFixture(owner, endpoint, "DOMAIN", 9, now + 10, payload)
        assertEquals(SignedRuleFeed.Verified(payload, 9, now + 10), verify(envelope, trust.copy(version = 7)))
        for (old in listOf(9L, 10L)) assertThrows(RuleSetException::class.java) { verify(envelope, trust.copy(version = old)) }
        assertEquals(95, SignedRuleFeed.fingerprint(pin)?.length)
    }

    @Test fun bindsPublisherSourceBehaviorVersionExpiryAndEveryPayloadByte() {
        val envelope = signFixture(owner, endpoint, "DOMAIN", 9, now + 10, payload)
        val unrelated = Base64.getEncoder().encodeToString(fixturePublisher().public.encoded)
        assertThrows(RuleSetException::class.java) { verify(envelope, SignedRuleTrust(unrelated)) }
        assertThrows(RuleSetException::class.java) { verify(envelope, source = endpoint + "/other") }
        assertThrows(RuleSetException::class.java) { verify(envelope, behavior = "CLASSICAL") }
        for (altered in listOf(envelope.replaceFirst("\n9\n", "\n10\n"),
            envelope.replaceFirst("\n${now + 10}\n", "\n${now + 11}\n"), envelope.trimEnd(),
            envelope.replace("first.example", "changed.example"))) {
            assertThrows(RuleSetException::class.java) { verify(altered) }
        }
    }

    @Test fun rejectsExpiredMalformedAndOversizedInputWithoutAcceptingAnotherKeyType() {
        for (expiry in listOf(now - 1, now)) {
            val envelope = signFixture(owner, endpoint, "DOMAIN", 9, expiry, payload)
            assertThrows(RuleSetException::class.java) { verify(envelope) }
        }
        val signed = signFixture(owner, endpoint, "DOMAIN", 1, now + 30, payload)
        for (bad in listOf("first.example", signed.replaceFirst("\n1\n", "\n01\n"), signed.replaceFirst("\n1\n", "\n9223372036854775808\n"),
            signed.replaceFirst("WEAVE-SIGNED-RULES/1", "WEAVE-SIGNED-RULES/2"), signed + "a".repeat(2 * 1024 * 1024),
            signed + "β.example")) {
            assertThrows(RuleSetException::class.java) { verify(bad) }
        }
        assertNull(SignedRuleFeed.fingerprint(pin.dropLast(1)))
        assertNull(SignedRuleFeed.fingerprint(Base64.getEncoder().encodeToString(fixturePublisher("secp384r1").public.encoded)))
        assertNull(SignedRuleFeed.fingerprint("A".repeat(129)))
    }
    @Test fun cadenceNeedsAllThreeOptInConditionsAndAnElapsedPeriod() {
        val seen = now * 1000
        val due = RemoteRuleSet(name = "Synthetic", url = endpoint, behavior = RuleSetBehavior.DOMAIN,
            action = LocalRuleAction.REJECT, signedTrust = trust, autoRefresh = true, updatedAtMillis = seen)
        assertFalse(due.signedUpdateDue(seen + 23 * 60 * 60 * 1000L))
        val next = seen + 24 * 60 * 60 * 1000L
        assertTrue(due.signedUpdateDue(next))
        assertFalse(due.copy(autoRefresh = false).signedUpdateDue(next))
        assertFalse(due.copy(enabled = false).signedUpdateDue(next))
        assertFalse(due.copy(signedTrust = null).signedUpdateDue(next))
        assertFalse(due.copy(behavior = RuleSetBehavior.CLASSICAL).signedUpdateDue(next))
    }

}
