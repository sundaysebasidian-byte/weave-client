package io.weave.client.ui

/**
 * Renderer for verification of not-yet-advertised locales. A caller must load a complete
 * catalog first. Recognized copy has no English fallback; unknown input (including user data)
 * is still passed through verbatim. No file I/O runs during text rendering.
 */
internal class StagedComposeLocale(
    val languageTag: String,
    private val entries: Map<String, String>,
) {
    fun lookupStatic(key: String): String? = if (key.startsWith("dynamic:")) null else entries[key]

    fun static(key: String): String = entries.getValue(key)

    // Keys exist only in the verified local catalog; a missing key never enters the cache.
    private val templates = java.util.concurrent.ConcurrentHashMap<String, LocalizedTemplate>()

    fun format(key: String, vararg arguments: Pair<String, String>): String {
        val template = templates.computeIfAbsent(key) { LocalizedTemplate(entries.getValue("dynamic:$it")) }
        // Released templates have at most seven distinct slots. Avoid a short-lived map
        // for these calls; keep a map for larger argument lists to bound repeated lookup.
        val values = if (arguments.size > 8) arguments.toMap() else null
        // Match only placeholders in the template. Inserted values are never scanned again.
        return template.render { slot ->
            if (values != null) values.getValue(slot)
            else arguments.lastOrNull { it.first == slot }?.second
                ?: throw NoSuchElementException("Key $slot is missing in the map.")
        }
    }

}
