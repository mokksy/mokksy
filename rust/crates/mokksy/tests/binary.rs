//! The start-up contract the Java, Kotlin and TypeScript launchers rely on.
use std::io::{BufRead, BufReader};
use std::process::{Command, Stdio};

fn mokksy() -> Command {
    let mut c = Command::new(env!("CARGO_BIN_EXE_mokksy"));
    c.env_remove("MOKKSY_CONFIG").env_remove("MOKKSY_MAX_BODY_BYTES");
    c
}

#[tokio::test]
async fn announces_its_port_and_exits_when_stdin_closes() {
    // [SRV-2, SRV-4, SRV-90]
    let mut child = mokksy()
        .args(["--port", "0", "--exit-on-stdin-eof"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut line = String::new();
    BufReader::new(child.stdout.take().unwrap()).read_line(&mut line).unwrap();
    let url = line.trim().strip_prefix("MOKKSY_LISTENING ").expect(&line);
    assert_eq!(reqwest::get(format!("{url}/__mokksy/health")).await.unwrap().status(), 200);

    drop(child.stdin.take());
    assert!(child.wait().unwrap().success());
}

#[test]
fn a_bad_setting_stops_the_start_with_a_message() {
    // [SRV-7]
    let out = mokksy().env("MOKKSY_MAX_BODY_BYTES", "10MB").output().unwrap();
    assert_eq!(out.status.code(), Some(1));
    assert!(String::from_utf8_lossy(&out.stderr).contains("MOKKSY_MAX_BODY_BYTES must be a number"));
}

#[tokio::test]
async fn header_mismatch_omits_values_from_the_response_and_log() {
    // [SRV-66, SRV-63]
    let mut child = mokksy()
        .args(["--port", "0", "--exit-on-stdin-eof"])
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .stderr(Stdio::piped())
        .spawn()
        .unwrap();
    let mut line = String::new();
    BufReader::new(child.stdout.take().unwrap()).read_line(&mut line).unwrap();
    let url = line.trim().strip_prefix("MOKKSY_LISTENING ").expect(&line);
    let stub = serde_json::json!({"path":"/x", "headers":{"Authorization":"synthetic-token"}, "respond":{"kind":"raw","body":"ok"}});
    reqwest::Client::new()
        .post(format!("{url}/__mokksy/stubs"))
        .json(&stub)
        .send()
        .await
        .unwrap()
        .error_for_status()
        .unwrap();
    let miss = reqwest::get(format!("{url}/x")).await.unwrap();
    assert_eq!(miss.status(), 404);
    let body = miss.text().await.unwrap();
    let out = child.wait_with_output().unwrap();
    assert!(out.status.success());
    for diagnostic in [&body[..], &String::from_utf8_lossy(&out.stderr)] {
        assert!(diagnostic.contains("Authorization"));
        assert!(!diagnostic.contains("synthetic-token"));
    }
}

#[test]
fn version_can_be_queried_without_starting_a_server() {
    // [SRV-5]
    let out = mokksy().args(["--version", "--host", "invalid address"]).output().unwrap();
    assert!(out.status.success());
    assert_eq!(String::from_utf8(out.stdout).unwrap().trim(), concat!("mokksy ", env!("CARGO_PKG_VERSION")));
}

#[test]
fn unavailable_port_is_reported_as_a_startup_error() {
    // [SRV-3]
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port().to_string();
    let out = mokksy().args(["--port", &port]).output().unwrap();
    assert_eq!(out.status.code(), Some(1));
    assert!(String::from_utf8_lossy(&out.stderr).contains(&format!("cannot bind 127.0.0.1:{port}")));
    assert!(out.stdout.is_empty());
}
