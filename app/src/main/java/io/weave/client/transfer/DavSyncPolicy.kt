package io.weave.client.transfer

import java.net.URI

/** Decisions of the scheduled exchange that need neither a network nor storage. */
internal object DavSyncPolicy {
    /** The newest version from another device, unless it was already fetched or cannot be opened. */
    fun nextIncoming(versions: List<String>, own: Set<String>, staged: String?, unreadable: String?): String? =
        versions.firstOrNull { it !in own }?.takeIf { it != staged && it != unreadable }

    /**
     * A file this password cannot open matters only while it is newer than everything uploaded from
     * here. Files left over from an earlier password are superseded by the next own version.
     */
    fun needsAttention(unreadable: String?, own: Set<String>): Boolean =
        unreadable != null && own.none { it > unreadable }

    /** Servers may percent-encode names that the user typed literally, so compare decoded segments. */
    fun isInside(directory: URI, name: String, file: URI): Boolean {
        if (file.rawQuery != null || file.rawFragment != null || file.rawUserInfo != null) return false
        val expected = directory.resolve(name)
        return file.scheme.equals(expected.scheme, ignoreCase = true) &&
            file.host.equals(expected.host, ignoreCase = true) && port(file) == port(expected) &&
            segments(file) == segments(expected)
    }

    private fun port(uri: URI) = if (uri.port == -1) 443 else uri.port

    private fun segments(uri: URI): List<String> = uri.rawPath.orEmpty().split('/').map { segment ->
        if ('%' in segment) URI("x:/$segment").path.substring(1) else segment
    }
}
