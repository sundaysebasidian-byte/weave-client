package io.weave.client.data

import android.content.SharedPreferences
import java.lang.reflect.Proxy
import org.junit.Assert.*
import org.junit.Test

class RegionalSelectionReadTest {
    @Test fun regionalSelectionNeverCopiesOtherSettingsAndPreservesUnsupportedVsAbsent() {
        fun read(value: Any?, present: Boolean = true): StoredReleaseAppCopySelection {
            val type = SharedPreferences::class.java
            val prefs = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
                check(args?.firstOrNull() == ReleaseAppCopySelection.KEY) { "Must not copy unrelated settings" }
                when (method.name) { "contains" -> present; "getString" -> value as String?; else -> error(method.name) }
            } as SharedPreferences
            return readRegionalSelection(prefs)
        }
        assertEquals(StoredReleaseAppCopySelection.Absent, read(null, false))
        for (bad in listOf(null, "ES-mx", 17, "")) assertEquals(StoredReleaseAppCopySelection.Unsupported, read(bad))
        for (tag in listOf("ar-EG", "es-MX", "ko-KR", "ru-RU", "hi-IN")) {
            assertEquals(StoredReleaseAppCopySelection.Selected(tag), read(tag))
        }
    }
}
