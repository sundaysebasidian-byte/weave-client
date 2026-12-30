package io.weave.client.routing

/** A stored signature receipt, not a fresh network check or proof the rule is currently installed. */
internal data class SignedRuleEvidence(val activeVersion: Long?, val highestVersion: Long?, val expiresAt: Long?) {
    val restoredEarlier: Boolean get() = activeVersion != null && highestVersion != null && activeVersion < highestVersion
}

private val receiptDigest = Regex("[0-9a-f]{64}")

internal fun RemoteRuleSet.signedRuleEvidence(): SignedRuleEvidence? {
    val trust = signedTrust ?: return null
    val highest = trust.version.takeIf { it > 0 }
    val active = activeVerifiedVersion?.takeIf { highest != null && it in 1..highest }
    val expiry = activeVerifiedExpiresAt?.takeIf { it in 1..253402300799L }
    if (active == null || expiry == null || entryCount <= 0 || sha256?.matches(receiptDigest) != true) {
        return SignedRuleEvidence(null, highest, null)
    }
    return SignedRuleEvidence(active, highest, expiry)
}
