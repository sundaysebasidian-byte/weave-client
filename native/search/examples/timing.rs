// Diagnostic host microbenchmark. No JNI, no ART, no JVM-side Unicode fallback.
use std::{hint::black_box, time::Instant};
use weave_catalog_search::{Catalog, Decision, Query};
fn main() {
    let labels = [
        "Music Player",
        "Photo Editor",
        "Web Browser",
        "Secure Notes",
        "Calendar",
        "Mail Client",
        "Battery Monitor",
    ];
    let queries = [
        "music",
        "PLaYeR",
        "org.example",
        "app.17",
        "absent query",
        "2",
        "BAT",
        "com",
    ];
    let mut c = Catalog::default();
    let start = Instant::now();
    for i in 0..2048 {
        c.push(
            &format!("{} {i}", labels[i % 7]),
            &format!("org.example.app.{i}"),
        )
        .unwrap()
    }
    let build = start.elapsed().as_micros();
    let mut out = Vec::with_capacity(128);
    let mut times = Vec::new();
    let mut last = 0;
    for rep in 0..61 {
        let begin = Instant::now();
        let mut sum = 0;
        for _ in 0..20 {
            for text in queries {
                let q = Query::new(black_box(text));
                for i in (0..c.len()).step_by(128) {
                    c.scan(i..i + 128, &q, &mut out);
                    sum += out.iter().filter(|&&d| d == Decision::Match).count();
                }
            }
        }
        last = black_box(sum);
        if rep >= 10 {
            times.push(begin.elapsed().as_nanos() as u64 / (20 * 8));
        }
    }
    times.sort();
    println!(
        "Rust prepared median_ns/query={} p95={} checksum={} build_us={} heap_capacity_bytes={}",
        times[25],
        times[48],
        last,
        build,
        c.heap_capacity_bytes()
    );
}
