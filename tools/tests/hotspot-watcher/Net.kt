package android.net
import java.util.concurrent.Executor
class TetheringInterface(val type:Int, private val name:String){ fun getInterface()=name }
class TetheringManager {
 interface TetheringEventCallback { fun onTetheredInterfacesChanged(interfaces:Set<TetheringInterface>) }
 companion object { const val TETHERING_WIFI=0 }
 lateinit var executor: Executor
 lateinit var listener:TetheringEventCallback
 fun registerTetheringEventCallback(ex:Executor, cb:TetheringEventCallback){ executor=ex;listener=cb }
 fun unregisterTetheringEventCallback(cb:TetheringEventCallback){ check(listener===cb) }
}
