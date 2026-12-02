package io.weave.client.ui
import io.weave.client.apps.InstalledApp
import kotlin.system.measureNanoTime
fun main() {
    val labels=listOf("Music Player","Photo Editor","Web Browser","Secure Notes","Calendar","Mail Client","Battery Monitor")
    val apps=List(2048){ InstalledApp("org.example.app.$it", "${labels[it%labels.size]} $it", "X",0) }
    val qs=listOf("music","PLaYeR","org.example","app.17","absent query","2","BAT","com")
    for(indexed in listOf(false,true)) {
        val c=InstalledAppSearch(apps);val times=mutableListOf<Long>();var checksum=0
        for (rep in 0..60) { checksum=0; val t=measureNanoTime { repeat(20) { for(q in qs) {
            checksum+=if(indexed)c.matching(q){}.size else matchingInstalledApps(apps,q){}.size
        } } }; if(rep>=10) times.add(t/160) }
        times.sort();println("actual Kotlin indexed=$indexed median_ns=${times[25]} p95_ns=${times[48]} checksum=$checksum")
    }
}
