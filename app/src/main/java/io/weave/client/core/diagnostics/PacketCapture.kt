package io.weave.client.core.diagnostics

import android.content.Context
import androidx.compose.runtime.Immutable
import java.io.File
import org.json.JSONObject

@Immutable
internal data class PacketCapture(
    val running: Boolean, val uid: Int, val startedAt: Long, val endedAt: Long, val packets: Long, val bytes: Long,
    val dropped: Long, val unknown: Long, val limitBytes: Long, val limitSeconds: Long, val end: End?,
) {
    enum class End(val code: String) { SIZE("size"), TIME("time"), USER("user"), TUNNEL("tunnel"), STORAGE("storage") }

    companion object {
        /** An empty capture still holds the 24-byte file header. */
        const val HEADER_BYTES = 24L

        /** The core writes to this one private file; it never takes a path from anyone. */
        fun file(context: Context) = File(context.filesDir, "mihomo/weave-capture.pcap")

        fun parse(json: JSONObject) = PacketCapture(
            running = json.getBoolean("running"), uid = json.getInt("uid"),
            startedAt = json.getLong("startedAt"), endedAt = json.getLong("endedAt"),
            packets = json.getLong("packets"), bytes = json.getLong("bytes"), dropped = json.getLong("dropped"),
            unknown = json.getLong("unknown"), limitBytes = json.getLong("limitBytes"), limitSeconds = json.getLong("limitSeconds"),
            end = json.optString("reason").let { code -> End.entries.find { it.code == code } },
        )
    }
}
