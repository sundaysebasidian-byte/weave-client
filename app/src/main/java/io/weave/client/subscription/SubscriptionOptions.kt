package io.weave.client.subscription

import java.util.Locale

/** Only local edits can enable a second network path. Never import this from a provider. */
data class SubscriptionOptions(
    val userAgent: String = "",
    val retryViaProxy: Boolean = false,
    val hiddenWords: List<String> = emptyList(),
    val aliases: Map<String, String> = emptyMap(),
    val hiddenIds: Set<String> = emptySet(),
    val maxMultiplier: Double? = null,
) {
    init {
        require(validAgent(userAgent))
        require(maxMultiplier == null || maxMultiplier.isFinite() && maxMultiplier > 0)
        require(aliases.values.all { it.isNotBlank() && it.length <= 80 && it.none(Char::isISOControl) })
        require(hiddenWords.size <= MAX_WORDS && hiddenWords.all {
            it.length in 1..MAX_WORD_LENGTH && it == it.trim() && it.none(Char::isISOControl)
        })
    }

    fun hides(name: String): Boolean = hiddenWords.any { name.contains(it, ignoreCase = true) }

    internal fun hides(node: StoredNode) = node.id in hiddenIds || hides(node.name)

    internal fun exceedsLimit(name: String): Boolean = maxMultiplier?.let { limit ->
        nodeMultiplier(name)?.let { it > limit }
    } == true

    internal fun hiddenCount(names: List<String>, checkActive: () -> Unit = {}): Int {
        if (hiddenWords.isEmpty()) return 0
        var count = 0
        names.forEachIndexed { index, name ->
            if (index % 128 == 0) checkActive()
            if (hides(name)) count++
        }
        return count
    }

    internal fun encode() = (listOf(userAgent, retryViaProxy.toString()) + hiddenWords).joinToString("\n")

    override fun toString() = "SubscriptionOptions"

    companion object {
        const val MAX_AGENT_LENGTH = 256
        const val MAX_WORDS = 24
        const val MAX_WORD_LENGTH = 48
        val DEFAULT = SubscriptionOptions()

        fun validAgent(value: String) = value.length <= MAX_AGENT_LENGTH &&
            value.all { it in ' '..'~' } && value == value.trim()

        fun words(text: String): List<String>? {
            if (text.length > MAX_WORDS * (MAX_WORD_LENGTH + 2)) return null
            val words = text.split(',', '，', '\n').map(String::trim).filter(String::isNotEmpty)
                .distinctBy { it.lowercase(Locale.ROOT) }
            return words.takeIf { it.size <= MAX_WORDS && it.all { word ->
                word.length <= MAX_WORD_LENGTH && word.none(Char::isISOControl)
            } }
        }

        internal fun decode(text: String): SubscriptionOptions {
            val parts = text.split('\n', limit = MAX_WORDS + 3)
            require(parts.size in 2..MAX_WORDS + 2)
            return SubscriptionOptions(parts[0], parts[1].toBooleanStrict(), parts.drop(2))
        }
    }
}

/** Absent fields preserve local choices on an existing ID. Proxy consent never travels. */
internal class SubscriptionBackupSettings(
    val userAgent: String? = null,
    val hiddenWords: List<String>? = null,
    val cadence: SourceCadence? = null,
) {
    init {
        require(userAgent == null || SubscriptionOptions.validAgent(userAgent))
        require(hiddenWords == null || hiddenWords.size <= SubscriptionOptions.MAX_WORDS &&
            hiddenWords.all { it.length <= SubscriptionOptions.MAX_WORD_LENGTH } &&
            SubscriptionOptions.words(hiddenWords.joinToString(",")) == hiddenWords)
    }

    fun merge(local: SubscriptionOptions) = local.copy(
        retryViaProxy = false,
        userAgent = userAgent ?: local.userAgent,
        hiddenWords = hiddenWords ?: local.hiddenWords,
    )
}

internal fun sameSubscriptionAuthority(first: String, second: String): Boolean {
    val policy = SubscriptionUrlPolicy()
    return try {
        policy.validate(first).rawAuthority.equals(policy.validate(second).rawAuthority, ignoreCase = true)
    } catch (_: SubscriptionImportException) {
        false
    }
}
