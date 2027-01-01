fn main() {
    if std::env::args_os().len() != 1 {
        eprintln!("This isolated fixture accepts no arguments.");
        std::process::exit(1);
    }
    if let Err(error) = weave_linux_core_runtime_check::run_isolated_acceptance() {
        eprintln!("WEAVE_RUST_CORE_REFUSED {error}");
        std::process::exit(1);
    }
}
