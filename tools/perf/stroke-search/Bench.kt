import io.weave.client.domain.ProxyNode
import kotlin.math.abs
external fun nativeShape(phase: Float, radius: Float, x: FloatArray, y: FloatArray)
private var guard = 0f
private fun time(n: Int, work: (Int) -> Float): Double {
    var result = 0f
    val start = System.nanoTime()
    repeat(n) { result += work(it) }
    guard += result
    return (System.nanoTime() - start).toDouble() / n
}
fun main() {
    System.load(java.io.File("libstroke.dylib").absolutePath)
    val a = before.OneStroke(161)
    val b = after.OneStroke(161)
    val x = FloatArray(161)
    val y = FloatArray(161)
    val rows = List(10000) { ProxyNode("id-$it", if (it % 100 == 0) "Osaka-$it" else "Berlin-$it", "", "fixture", "vless", null) }
    val old = before.RankedPickerNodes(Any(), rows)
    val new = after.RankedPickerNodes(Any(), rows)
    val terms = listOf("Osaka", "Osaka-1", "Osaka", "Osaka-2")
    val work = listOf<(Int) -> Float>(
        { a.shape(65f,1015f,320f,120f + it%7,0.3f,3f,it*0.01f); a.y[it%161] },
        { b.shape(65f,1015f,320f,120f + it%7,0.3f,3f,it*0.01f); b.y[it%161] },
        { nativeShape(it*0.01f,120f + it%7,x,y); y[it%161] },
        { old.Search(terms[it%4]).run {}.size.toFloat() },
        { new.Search(terms[it%4]).run {}.size.toFloat() },
    )
    repeat(1000) { n ->
        work.take(3).forEach { it(n) }
        for (i in x.indices) {
            check(a.x[i] == b.x[i] && a.y[i] == b.y[i])
            check(abs(x[i]-a.x[i]) < 0.0002f && abs(y[i]-a.y[i]) < 0.0002f)
        }
    }
    for (term in terms) check(old.Search(term).run {} == new.Search(term).run {})
    val times = List(work.size) { mutableListOf<Double>() }
    repeat(43) { run ->
        for (j in work.indices) {
            val i = (run+j)%work.size
            val ns = time(if (i<3) 20000 else 160, work[i])
            if (run >= 12) times[i].add(ns)
        }
    }
    val labels = listOf("stroke base", "stroke Kotlin", "stroke Rust + JNI", "search base", "search Kotlin")
    times.forEachIndexed { i, samples ->
        println("${labels[i]} ns/op median=${samples.sorted()[15]} samples=${samples.joinToString()}")
    }
    println(guard)
}
