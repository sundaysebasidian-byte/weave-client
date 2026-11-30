package io.weave.client.core.quality

import android.content.Context
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

internal object AndroidProbeHistory {
    @Volatile private var instance: ProbeHistory? = null

    fun archive(context: Context): ProbeHistory = instance ?: synchronized(this) {
        instance ?: ProbeHistory(File(context.applicationContext.noBackupFilesDir, "manual-probe-history-v1"))
            .also { instance = it }
    }

    fun day(time: Long) = Instant.ofEpochMilli(time).atZone(ZoneId.systemDefault()).toLocalDate().toEpochDay()
    fun today() = LocalDate.now().toEpochDay()
}
