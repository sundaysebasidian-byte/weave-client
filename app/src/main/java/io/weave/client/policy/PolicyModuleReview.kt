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
    val added: List<PolicyRule>
    val removed: List<PolicyRule>
    val orderChanged: Boolean

    init {
        if (previous == null) {
            added = ArrayList(next.rules)
            removed = ArrayList()
            orderChanged = false
        } else {
            // Each occurrence has exactly one destination. Derive common order and
            // unmatched rows in the same pass, rather than rebuilding each count map.
            val candidate = partition(next.rules, previous.rules)
            val installed = partition(previous.rules, next.rules)
            added = candidate.unmatched
            removed = installed.unmatched
            orderChanged = installed.common != candidate.common
        }
    }

    private fun capabilities(before: List<PolicyRule>, after: List<PolicyRule>): List<Capability> {
        // The compiler collapses identical declarations; don't overstate this module's scope.
        fun counts(rules: List<PolicyRule>) = rules.toSet().groupingBy { it.type to it.action }.eachCount()
        val previousCounts = counts(before)
        val candidateCounts = counts(after)
        return (previousCounts.keys + candidateCounts.keys)
            .sortedWith(compareBy({ it.first }, { it.second }))
            .map { key -> Capability(key.first, key.second, previousCounts[key] ?: 0, candidateCounts[key] ?: 0) }
    }

    private data class OccurrencePartition(val common: List<PolicyRule>, val unmatched: List<PolicyRule>)

    private fun partition(a: List<PolicyRule>, b: List<PolicyRule>): OccurrencePartition {
        val counts = HashMap<PolicyRule, Int>()
        for (rule in b) counts[rule] = (counts[rule] ?: 0) + 1
        val common = ArrayList<PolicyRule>()
        val unmatched = ArrayList<PolicyRule>()
        for (rule in a) {
            val remaining = counts[rule] ?: 0
            if (remaining > 0) {
                counts[rule] = remaining - 1
                common.add(rule)
            } else {
                unmatched.add(rule)
            }
        }
        return OccurrencePartition(common, unmatched)
    }

    fun matches(current: PolicyPack?): Boolean = previous?.let { before ->
        current != null && current.sha256 == before.sha256 && current.version == before.version &&
            current.signaturePublicKey == before.signaturePublicKey && current.active == before.active
    } ?: (current == null)

}
