package io.weave.client.policy

import java.security.MessageDigest
import java.util.Base64

/** Signed bytes prove integrity, not publisher identity. The first chosen key is local trust. */
internal class PolicyModuleReview(val previous: PolicyPack?, val next: PolicyPack, val epoch: String) {
    init {
        require(next.rules.isNotEmpty() && next.version >= 1)
        if (previous != null) {
            require(previous.id == next.id && next.version > previous.version) { "版本必须高于已安装版本" }
            if (previous.integrity == PolicyPackIntegrity.VERIFIED_SIGNATURE) {
                require(next.integrity == previous.integrity && previous.signaturePublicKey != null &&
                    previous.signaturePublicKey == next.signaturePublicKey) { "签名密钥与已安装版本不符" }
            }
        }
    }
    val signerFingerprint: String? = next.signaturePublicKey?.let {
        MessageDigest.getInstance("SHA-256").digest(Base64.getDecoder().decode(it))
            .joinToString("") { b -> "%02x".format(b) }
    }
    data class Capability(val type: PolicyRuleType, val action: PolicyRuleAction, val before: Int, val after: Int)

    val replacesActiveVersion: Boolean = previous?.active == true
    val capabilities: List<Capability> = capabilities(previous?.rules.orEmpty(), next.rules)
    val added: List<PolicyRule> = difference(next.rules, previous?.rules.orEmpty())
    val removed: List<PolicyRule> = difference(previous?.rules.orEmpty(), next.rules)
    val orderChanged: Boolean = previous != null &&
        commonOrder(previous.rules, next.rules) != commonOrder(next.rules, previous.rules)

    private fun capabilities(before: List<PolicyRule>, after: List<PolicyRule>): List<Capability> {
        // The compiler collapses identical declarations; don't overstate this module's scope.
        fun counts(rules: List<PolicyRule>) = rules.toSet().groupingBy { it.type to it.action }.eachCount()
        val previousCounts = counts(before)
        val candidateCounts = counts(after)
        return (previousCounts.keys + candidateCounts.keys)
            .sortedWith(compareBy({ it.first }, { it.second }))
            .map { key -> Capability(key.first, key.second, previousCounts[key] ?: 0, candidateCounts[key] ?: 0) }
    }

    private fun commonOrder(a: List<PolicyRule>, b: List<PolicyRule>): List<PolicyRule> {
        val counts = b.groupingBy { it }.eachCount().toMutableMap()
        return a.filter { rule ->
            val n = counts[rule] ?: 0
            if (n > 0) counts[rule] = n - 1
            n > 0
        }
    }
    fun matches(current: PolicyPack?): Boolean = previous?.let { before ->
        current != null && current.sha256 == before.sha256 && current.version == before.version &&
            current.signaturePublicKey == before.signaturePublicKey && current.active == before.active
    } ?: (current == null)

    private fun difference(a: List<PolicyRule>, b: List<PolicyRule>): List<PolicyRule> {
        val counts = b.groupingBy { it }.eachCount().toMutableMap()
        return a.filter { rule ->
            val remaining = counts[rule] ?: 0
            if (remaining > 0) counts[rule] = remaining - 1
            remaining == 0
        }
    }
}
