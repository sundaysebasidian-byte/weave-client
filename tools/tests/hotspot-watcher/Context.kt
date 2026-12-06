package android.content
import android.net.TetheringManager
open class Context(private val manager:TetheringManager) {
 val applicationContext get() = this
 fun <T> getSystemService(c:Class<T>):T? = c.cast(manager)
}
