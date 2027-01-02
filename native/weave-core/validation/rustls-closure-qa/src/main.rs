//! QA-only fixed local lifecycle; no product API or arbitrary endpoint selection.
mod local;
#[cfg(feature = "tls")]
mod tls_memory;

type QaResult<T> = Result<T, Box<dyn std::error::Error + Send + Sync>>;

fn main() -> QaResult<()> {
    match std::env::var("WEAVE_RUSTLS_QA_MODE")?.as_str() {
        "matched-plain" => local::matched_plain(),
        #[cfg(feature = "tls")]
        "matched-tls" => local::matched_tls(),
        #[cfg(feature = "tls")]
        "conformance" => {
            // The earlier exact no-socket TLS fixture remains unchanged except entry point.
            tls_memory::run().map_err(|error| error.to_string())?;
            local::conformance()
        }
        _ => Err("unknown QA mode".into()),
    }
}
