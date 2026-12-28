package io.weave.client.benchmark

import java.lang.management.ManagementFactory
import org.junit.Test

/** Qualification-only wrappers. The task must fork once per test class. */
private fun exactB198Worker(profile:String, kind:String, scope:String, warm:Int, fork:Int,
                            properties:Map<String,String>, action:()->Unit) {
    val runtime=ManagementFactory.getRuntimeMXBean()
    val worker=System.getProperty("org.gradle.test.worker") ?: error("missing actual test worker")
    println("B198-Q-WORKER class=$profile kind=$kind scope=$scope warmup=$warm fork=$fork worker=$worker pid=${runtime.name.substringBefore('@')} start=${runtime.startTime}")
    val old=properties.mapValues{System.getProperty(it.key)}
    try {
        for((key,value) in properties)System.setProperty(key,value)
        action()
    } finally {
        for((key,value) in old)if(value==null)System.clearProperty(key) else System.setProperty(key,value)
    }
}

class B198Q001 {
    @Test fun runExactProfile() = exactB198Worker("B198Q001","threeway","node-0",20,1,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q002 {
    @Test fun runExactProfile() = exactB198Worker("B198Q002","threeway","node-0",20,2,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q003 {
    @Test fun runExactProfile() = exactB198Worker("B198Q003","threeway","node-0",20,3,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q004 {
    @Test fun runExactProfile() = exactB198Worker("B198Q004","threeway","node-1",20,1,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q005 {
    @Test fun runExactProfile() = exactB198Worker("B198Q005","threeway","node-1",20,2,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q006 {
    @Test fun runExactProfile() = exactB198Worker("B198Q006","threeway","node-1",20,3,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q007 {
    @Test fun runExactProfile() = exactB198Worker("B198Q007","threeway","node-12",20,1,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q008 {
    @Test fun runExactProfile() = exactB198Worker("B198Q008","threeway","node-12",20,2,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q009 {
    @Test fun runExactProfile() = exactB198Worker("B198Q009","threeway","node-12",20,3,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q010 {
    @Test fun runExactProfile() = exactB198Worker("B198Q010","threeway","throughput-48-4-video",20,1,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q011 {
    @Test fun runExactProfile() = exactB198Worker("B198Q011","threeway","throughput-48-4-video",20,2,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q012 {
    @Test fun runExactProfile() = exactB198Worker("B198Q012","threeway","throughput-48-4-video",20,3,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q013 {
    @Test fun runExactProfile() = exactB198Worker("B198Q013","threeway","throughput-48-4-download",20,1,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q014 {
    @Test fun runExactProfile() = exactB198Worker("B198Q014","threeway","throughput-48-4-download",20,2,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q015 {
    @Test fun runExactProfile() = exactB198Worker("B198Q015","threeway","throughput-48-4-download",20,3,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q016 {
    @Test fun runExactProfile() = exactB198Worker("B198Q016","threeway","node-0",152,1,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q017 {
    @Test fun runExactProfile() = exactB198Worker("B198Q017","threeway","node-0",152,2,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q018 {
    @Test fun runExactProfile() = exactB198Worker("B198Q018","threeway","node-0",152,3,mapOf("weave.b198.workload" to "node-0","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q019 {
    @Test fun runExactProfile() = exactB198Worker("B198Q019","threeway","node-1",152,1,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q020 {
    @Test fun runExactProfile() = exactB198Worker("B198Q020","threeway","node-1",152,2,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q021 {
    @Test fun runExactProfile() = exactB198Worker("B198Q021","threeway","node-1",152,3,mapOf("weave.b198.workload" to "node-1","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q022 {
    @Test fun runExactProfile() = exactB198Worker("B198Q022","threeway","node-12",152,1,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q023 {
    @Test fun runExactProfile() = exactB198Worker("B198Q023","threeway","node-12",152,2,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q024 {
    @Test fun runExactProfile() = exactB198Worker("B198Q024","threeway","node-12",152,3,mapOf("weave.b198.workload" to "node-12","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q025 {
    @Test fun runExactProfile() = exactB198Worker("B198Q025","threeway","node-48",152,1,mapOf("weave.b198.workload" to "node-48","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q026 {
    @Test fun runExactProfile() = exactB198Worker("B198Q026","threeway","node-48",152,2,mapOf("weave.b198.workload" to "node-48","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q027 {
    @Test fun runExactProfile() = exactB198Worker("B198Q027","threeway","node-48",152,3,mapOf("weave.b198.workload" to "node-48","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q028 {
    @Test fun runExactProfile() = exactB198Worker("B198Q028","threeway","node-1024",152,1,mapOf("weave.b198.workload" to "node-1024","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q029 {
    @Test fun runExactProfile() = exactB198Worker("B198Q029","threeway","node-1024",152,2,mapOf("weave.b198.workload" to "node-1024","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q030 {
    @Test fun runExactProfile() = exactB198Worker("B198Q030","threeway","node-1024",152,3,mapOf("weave.b198.workload" to "node-1024","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q031 {
    @Test fun runExactProfile() = exactB198Worker("B198Q031","threeway","node-8192",152,1,mapOf("weave.b198.workload" to "node-8192","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q032 {
    @Test fun runExactProfile() = exactB198Worker("B198Q032","threeway","node-8192",152,2,mapOf("weave.b198.workload" to "node-8192","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q033 {
    @Test fun runExactProfile() = exactB198Worker("B198Q033","threeway","node-8192",152,3,mapOf("weave.b198.workload" to "node-8192","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q034 {
    @Test fun runExactProfile() = exactB198Worker("B198Q034","threeway","throughput-48-4-video",152,1,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q035 {
    @Test fun runExactProfile() = exactB198Worker("B198Q035","threeway","throughput-48-4-video",152,2,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q036 {
    @Test fun runExactProfile() = exactB198Worker("B198Q036","threeway","throughput-48-4-video",152,3,mapOf("weave.b198.workload" to "throughput-48-4-video","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q037 {
    @Test fun runExactProfile() = exactB198Worker("B198Q037","threeway","throughput-48-48-video",152,1,mapOf("weave.b198.workload" to "throughput-48-48-video","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q038 {
    @Test fun runExactProfile() = exactB198Worker("B198Q038","threeway","throughput-48-48-video",152,2,mapOf("weave.b198.workload" to "throughput-48-48-video","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q039 {
    @Test fun runExactProfile() = exactB198Worker("B198Q039","threeway","throughput-48-48-video",152,3,mapOf("weave.b198.workload" to "throughput-48-48-video","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q040 {
    @Test fun runExactProfile() = exactB198Worker("B198Q040","threeway","throughput-1024-12-video",152,1,mapOf("weave.b198.workload" to "throughput-1024-12-video","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q041 {
    @Test fun runExactProfile() = exactB198Worker("B198Q041","threeway","throughput-1024-12-video",152,2,mapOf("weave.b198.workload" to "throughput-1024-12-video","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q042 {
    @Test fun runExactProfile() = exactB198Worker("B198Q042","threeway","throughput-1024-12-video",152,3,mapOf("weave.b198.workload" to "throughput-1024-12-video","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q043 {
    @Test fun runExactProfile() = exactB198Worker("B198Q043","threeway","throughput-8192-16-video",152,1,mapOf("weave.b198.workload" to "throughput-8192-16-video","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q044 {
    @Test fun runExactProfile() = exactB198Worker("B198Q044","threeway","throughput-8192-16-video",152,2,mapOf("weave.b198.workload" to "throughput-8192-16-video","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q045 {
    @Test fun runExactProfile() = exactB198Worker("B198Q045","threeway","throughput-8192-16-video",152,3,mapOf("weave.b198.workload" to "throughput-8192-16-video","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q046 {
    @Test fun runExactProfile() = exactB198Worker("B198Q046","threeway","throughput-48-4-download",152,1,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q047 {
    @Test fun runExactProfile() = exactB198Worker("B198Q047","threeway","throughput-48-4-download",152,2,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q048 {
    @Test fun runExactProfile() = exactB198Worker("B198Q048","threeway","throughput-48-4-download",152,3,mapOf("weave.b198.workload" to "throughput-48-4-download","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.ui.B198SmallWorkloadThreeWayBenchmarkTest().freshWorkerSingleExactWorkload()
    }
}

class B198Q049 {
    @Test fun runExactProfile() = exactB198Worker("B198Q049","independent","observe",20,1,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q050 {
    @Test fun runExactProfile() = exactB198Worker("B198Q050","independent","observe",20,2,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q051 {
    @Test fun runExactProfile() = exactB198Worker("B198Q051","independent","observe",20,3,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q052 {
    @Test fun runExactProfile() = exactB198Worker("B198Q052","independent","observe",152,1,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q053 {
    @Test fun runExactProfile() = exactB198Worker("B198Q053","independent","observe",152,2,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q054 {
    @Test fun runExactProfile() = exactB198Worker("B198Q054","independent","observe",152,3,mapOf("weave.b198.path" to "observe","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q055 {
    @Test fun runExactProfile() = exactB198Worker("B198Q055","independent","encode",20,1,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q056 {
    @Test fun runExactProfile() = exactB198Worker("B198Q056","independent","encode",20,2,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q057 {
    @Test fun runExactProfile() = exactB198Worker("B198Q057","independent","encode",20,3,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q058 {
    @Test fun runExactProfile() = exactB198Worker("B198Q058","independent","encode",152,1,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q059 {
    @Test fun runExactProfile() = exactB198Worker("B198Q059","independent","encode",152,2,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q060 {
    @Test fun runExactProfile() = exactB198Worker("B198Q060","independent","encode",152,3,mapOf("weave.b198.path" to "encode","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q061 {
    @Test fun runExactProfile() = exactB198Worker("B198Q061","independent","map",20,1,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "20","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q062 {
    @Test fun runExactProfile() = exactB198Worker("B198Q062","independent","map",20,2,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "20","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q063 {
    @Test fun runExactProfile() = exactB198Worker("B198Q063","independent","map",20,3,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "20","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q064 {
    @Test fun runExactProfile() = exactB198Worker("B198Q064","independent","map",152,1,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "152","weave.b198.fork" to "1")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q065 {
    @Test fun runExactProfile() = exactB198Worker("B198Q065","independent","map",152,2,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "152","weave.b198.fork" to "2")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q066 {
    @Test fun runExactProfile() = exactB198Worker("B198Q066","independent","map",152,3,mapOf("weave.b198.path" to "map","weave.b198.warmup" to "152","weave.b198.fork" to "3")) {
        io.weave.client.core.control.B198IndependentPathHostBenchmarkTest().freshWorkerOneIndependentCandidate()
    }
}

class B198Q067 {
    @Test fun runExactProfile() = exactB198Worker("B198Q067","general","P1-address",100,1,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualAddressPredicateRetainsPolicyAndReducesWork()
    }
}

class B198Q068 {
    @Test fun runExactProfile() = exactB198Worker("B198Q068","general","P1-address",100,2,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualAddressPredicateRetainsPolicyAndReducesWork()
    }
}

class B198Q069 {
    @Test fun runExactProfile() = exactB198Worker("B198Q069","general","P1-address",100,3,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualAddressPredicateRetainsPolicyAndReducesWork()
    }
}

class B198Q070 {
    @Test fun runExactProfile() = exactB198Worker("B198Q070","general","P3-quota-mask",100,1,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualQuotaParserPreservesEveryFieldAndUsesFewerSets()
    }
}

class B198Q071 {
    @Test fun runExactProfile() = exactB198Worker("B198Q071","general","P3-quota-mask",100,2,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualQuotaParserPreservesEveryFieldAndUsesFewerSets()
    }
}

class B198Q072 {
    @Test fun runExactProfile() = exactB198Worker("B198Q072","general","P3-quota-mask",100,3,emptyMap()) {
        io.weave.client.subscription.B198AddressQuotaPerfTest().actualQuotaParserPreservesEveryFieldAndUsesFewerSets()
    }
}

class B198Q073 {
    @Test fun runExactProfile() = exactB198Worker("B198Q073","general","history",100,1,emptyMap()) {
        io.weave.client.core.diagnostics.TrafficHistoryRetainB198PerfTest().actualPriorAndCurrentRetainForEveryConsentAndBoundedHistory()
    }
}

class B198Q074 {
    @Test fun runExactProfile() = exactB198Worker("B198Q074","general","history",100,2,emptyMap()) {
        io.weave.client.core.diagnostics.TrafficHistoryRetainB198PerfTest().actualPriorAndCurrentRetainForEveryConsentAndBoundedHistory()
    }
}

class B198Q075 {
    @Test fun runExactProfile() = exactB198Worker("B198Q075","general","history",100,3,emptyMap()) {
        io.weave.client.core.diagnostics.TrafficHistoryRetainB198PerfTest().actualPriorAndCurrentRetainForEveryConsentAndBoundedHistory()
    }
}

class B198Q076 {
    @Test fun runExactProfile() = exactB198Worker("B198Q076","general","quota-sort",100,1,emptyMap()) {
        io.weave.client.ui.RemainingQuotaOrderB198PerfTest().actualRemainingComparatorExactPriorAfterQuotaFix()
    }
}

class B198Q077 {
    @Test fun runExactProfile() = exactB198Worker("B198Q077","general","quota-sort",100,2,emptyMap()) {
        io.weave.client.ui.RemainingQuotaOrderB198PerfTest().actualRemainingComparatorExactPriorAfterQuotaFix()
    }
}

class B198Q078 {
    @Test fun runExactProfile() = exactB198Worker("B198Q078","general","quota-sort",100,3,emptyMap()) {
        io.weave.client.ui.RemainingQuotaOrderB198PerfTest().actualRemainingComparatorExactPriorAfterQuotaFix()
    }
}

class B198Q079 {
    @Test fun runExactProfile() = exactB198Worker("B198Q079","general","node-multiplier",100,1,emptyMap()) {
        io.weave.client.subscription.NodeMultiplierB198PerfTest().actualMatcherParityAndHostWork()
    }
}

class B198Q080 {
    @Test fun runExactProfile() = exactB198Worker("B198Q080","general","node-multiplier",100,2,emptyMap()) {
        io.weave.client.subscription.NodeMultiplierB198PerfTest().actualMatcherParityAndHostWork()
    }
}

class B198Q081 {
    @Test fun runExactProfile() = exactB198Worker("B198Q081","general","node-multiplier",100,3,emptyMap()) {
        io.weave.client.subscription.NodeMultiplierB198PerfTest().actualMatcherParityAndHostWork()
    }
}

class B198Q082 {
    @Test fun runExactProfile() = exactB198Worker("B198Q082","general","rtl-label",100,1,emptyMap()) {
        io.weave.client.ui.ConnectionTrafficLabelB198PerfTest().actualPriorAndCurrentDisplayLabelSameUtf16AndWork()
    }
}

class B198Q083 {
    @Test fun runExactProfile() = exactB198Worker("B198Q083","general","rtl-label",100,2,emptyMap()) {
        io.weave.client.ui.ConnectionTrafficLabelB198PerfTest().actualPriorAndCurrentDisplayLabelSameUtf16AndWork()
    }
}

class B198Q084 {
    @Test fun runExactProfile() = exactB198Worker("B198Q084","general","rtl-label",100,3,emptyMap()) {
        io.weave.client.ui.ConnectionTrafficLabelB198PerfTest().actualPriorAndCurrentDisplayLabelSameUtf16AndWork()
    }
}

class B198Q085 {
    @Test fun runExactProfile() = exactB198Worker("B198Q085","general","duplicates",100,1,emptyMap()) {
        io.weave.client.core.engine.NodeDuplicatesB198PerfTest().exactPriorAndCurrentDuplicateFinderHostPairs()
    }
}

class B198Q086 {
    @Test fun runExactProfile() = exactB198Worker("B198Q086","general","duplicates",100,2,emptyMap()) {
        io.weave.client.core.engine.NodeDuplicatesB198PerfTest().exactPriorAndCurrentDuplicateFinderHostPairs()
    }
}

class B198Q087 {
    @Test fun runExactProfile() = exactB198Worker("B198Q087","general","duplicates",100,3,emptyMap()) {
        io.weave.client.core.engine.NodeDuplicatesB198PerfTest().exactPriorAndCurrentDuplicateFinderHostPairs()
    }
}

