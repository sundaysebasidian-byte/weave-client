// Host-only Android API surface. These classes are never packaged in the app.
package android.os

object Build {
    object VERSION { var SDK_INT = 35 }
    object VERSION_CODES { const val P = 28; const val Q = 29 }
}
object SystemClock { fun elapsedRealtime() = 1000L }
