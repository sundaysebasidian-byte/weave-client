use std::io::Write;
use std::process::{Command, Output, Stdio};

fn run_check(input: &[u8]) -> Output {
    let mut child = Command::new(env!("CARGO_BIN_EXE_weave-core"))
        .arg("--check")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    child.stdin.take().unwrap().write_all(input).unwrap();
    child.wait_with_output().unwrap()
}

fn rejected(output: Output, summary: &str) {
    assert!(!output.status.success());
    assert!(output.stdout.is_empty());
    let stderr = String::from_utf8(output.stderr).unwrap();
    assert_eq!(stderr.trim(), format!("Error: \"{summary}\""));
    assert!(!stderr.contains("SYNTHETIC_DO_NOT_ECHO"));
}

#[test]
fn checks_local_policy_without_starting_core() {
    let output = run_check(
        b"DNS,127.0.0.1:5353,DUAL\nAND,((DOMAIN,example.test),(DST-PORT,443),(NETWORK,TCP)),REJECT\nMATCH,DIRECT",
    );
    assert!(output.status.success());
    assert_eq!(output.stdout, b"CHECK_OK\n");
    assert!(output.stderr.is_empty());
}

#[test]
fn invalid_input_is_bounded_and_redacted() {
    rejected(
        run_check(b"# synthetic\nUNKNOWN,SYNTHETIC_DO_NOT_ECHO,DIRECT\nMATCH,REJECT"),
        "CHECK_ERROR invalid policy line 2",
    );
    rejected(
        run_check(b"DNS,127.0.0.1:8853,DUAL,DOT,resolver.test\nMATCH,DIRECT"),
        "CHECK_ERROR invalid policy line 1",
    );
    rejected(run_check(b"\xff"), "CHECK_ERROR invalid input");
    rejected(
        run_check(&vec![b'#'; 8 * 1024 * 1024 + 1]),
        "CHECK_ERROR invalid policy line 0",
    );
    let output = Command::new(env!("CARGO_BIN_EXE_weave-core"))
        .args(["--check", "SYNTHETIC_DO_NOT_ECHO"])
        .stdin(Stdio::null())
        .output()
        .unwrap();
    rejected(output, "CHECK_ERROR unexpected arguments");
}

#[cfg(target_os = "linux")]
#[test]
fn owned_check_process_has_no_socket_while_reading() {
    use std::fs;
    use std::time::Duration;

    let mut child = Command::new(env!("CARGO_BIN_EXE_weave-core"))
        .arg("--check")
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    let mut input = child.stdin.take().unwrap();
    input.write_all(b"MATCH,").unwrap();
    // Only inspect this owned test child, intentionally held waiting for EOF.
    std::thread::sleep(Duration::from_millis(30));
    assert!(child.try_wait().unwrap().is_none());
    let own_fds = fs::read_dir(format!("/proc/{}/fd", child.id())).unwrap();
    let mut count = 0;
    for fd in own_fds {
        let destination = fs::read_link(fd.unwrap().path()).unwrap();
        assert!(!destination.to_string_lossy().starts_with("socket:["));
        count += 1;
    }
    assert!(count >= 3);
    input.write_all(b"DIRECT\n").unwrap();
    drop(input);
    let output = child.wait_with_output().unwrap();
    assert!(output.status.success());
    assert_eq!(output.stdout, b"CHECK_OK\n");
    assert!(output.stderr.is_empty());
}
