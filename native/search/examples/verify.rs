use weave_catalog_search::{Catalog, Decision, Query};
fn main() {
    let labels = [
        "Music",
        "编辑器",
        "Kelvin",
        "İstanbul",
        "ſafe",
        "Σς",
        "𐐀",
        "Café",
        "Editor",
    ];
    let queries = [
        "muSic", "k", "i", "s", "σ", "𐐨", "fé", "编辑", "app.17", "missing", "", ".", "tOr", "app.",
    ];
    let mut c = Catalog::default();
    for i in 0..2048 {
        c.push(
            &format!("{} {i}", labels[i % labels.len()]),
            &format!("com.example.app.{i}"),
        )
        .unwrap();
    }
    let mut batch = Vec::new();
    for (j, text) in queries.iter().enumerate() {
        let q = Query::new(text);
        for i in (0..2048).step_by(128) {
            c.scan(i..i + 128, &q, &mut batch);
            for (off, decision) in batch.iter().enumerate() {
                let v = match decision {
                    Decision::Match => "1",
                    Decision::Miss => "0",
                    Decision::JvmCheck => "?",
                };
                println!("{}:{j} {v}", i + off);
            }
        }
    }
}
