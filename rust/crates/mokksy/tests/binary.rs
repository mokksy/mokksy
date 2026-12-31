//! The start-up contract the Java, Kotlin and TypeScript launchers rely on.
use std::io::{BufRead, BufReader, Write};
use std::process::{Child, Command, Stdio};

fn mokksy() -> Command {
    let mut c = Command::new(env!("CARGO_BIN_EXE_mokksy"));
    c.env_remove("MOKKSY_CONFIG").env_remove("MOKKSY_MAX_BODY_BYTES");
    c.env_remove("MOKKSY_JOURNAL_MAX_ENTRIES").env_remove("MOKKSY_JOURNAL_MAX_BYTES");
    c.env_remove("MOKKSY_JOURNAL_RESPONSES");
    c.env_remove("NO_COLOR").env_remove("FORCE_COLOR").env_remove("MOKKSY_WEBHOOK_HOSTS");
    c
}

/// A running server whose stderr is drained on a thread (so a full pipe never blocks it);
/// `finish` stops it and returns what it logged. Dropping it closes stdin, which stops the server too.
struct Server {
    child: Child,
    url: String,
    log: std::thread::JoinHandle<String>,
}

impl Server {
    fn start(cmd: &mut Command) -> Self {
        let mut child = cmd
            .args(["--port", "0", "--exit-on-stdin-eof"])
            .stdin(Stdio::piped())
            .stdout(Stdio::piped())
            .stderr(Stdio::piped())
            .spawn()
            .unwrap();
        let mut stderr = child.stderr.take().unwrap();
        let log = std::thread::spawn(move || {
            let mut s = String::new();
            std::io::Read::read_to_string(&mut stderr, &mut s).unwrap();
            s
        });
        let mut line = String::new();
        BufReader::new(child.stdout.take().unwrap()).read_line(&mut line).unwrap();
        let url = line.trim().strip_prefix("MOKKSY_LISTENING ").expect(&line).to_string();
        Self { child, url, log }
    }

    fn finish(mut self) -> String {
        drop(self.child.stdin.take());
        self.child.wait().unwrap();
        self.log.join().unwrap()
    }
}

/// Writes a temporary YAML config and keeps its path alive for the child process.
fn config_file(yaml: &str) -> tempfile::TempPath {
    let mut file = tempfile::Builder::new().prefix("mokksy-").suffix(".yaml").tempfile().unwrap();
    file.write_all(yaml.as_bytes()).unwrap();
    file.into_temp_path()
}

async fn status(method: reqwest::Method, url: String, body: String) -> u16 {
    reqwest::Client::new()
        .request(method, url)
        .header("content-type", "application/json")
        .body(body)
        .send()
        .await
        .unwrap()
        .status()
        .as_u16()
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

#[test]
fn a_bad_journal_limit_stops_the_start_with_a_message() {
    // [SRV-150]
    let out = mokksy().env("MOKKSY_JOURNAL_MAX_BYTES", "100").output().unwrap();
    assert_eq!(out.status.code(), Some(1));
    assert!(String::from_utf8_lossy(&out.stderr).contains("MOKKSY_JOURNAL_MAX_BYTES must be at least"));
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
    let stub = serde_json::json!({"path":"/x", "headers":{"Authorization":"synthetic-token"}, "reply":{"kind":"raw","body":"ok"}});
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
fn unknown_flags_and_missing_values_stop_the_start_with_usage() {
    // [SRV-8]
    for args in [&["--bogus"][..], &["--port"]] {
        let out = mokksy().args(args).output().unwrap();
        assert_eq!(out.status.code(), Some(1), "{args:?}");
        assert!(String::from_utf8_lossy(&out.stderr).contains("usage: mokksy"));
        assert!(out.stdout.is_empty());
    }
}

#[tokio::test]
async fn quiet_silences_the_request_log() {
    // [SRV-120]
    let server = Server::start(mokksy().arg("--quiet"));
    assert_eq!(reqwest::get(format!("{}/nothing", server.url)).await.unwrap().status(), 404);
    assert_eq!(server.finish(), "");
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

#[tokio::test]
async fn port_zero_picks_a_free_port() {
    // [SRV-1] the defaults are unit-tested in main.rs, without binding 4242
    let server = Server::start(&mut mokksy());
    let port = server.url.strip_prefix("http://127.0.0.1:").expect(&server.url).parse::<u16>().unwrap();
    assert_ne!(port, 0);
}

#[tokio::test]
async fn the_body_limit_is_2_mib_or_the_environment_setting_and_covers_stubs() {
    // [SRV-6]
    let big_stub = |len: usize| serde_json::json!({"path": "/p", "reply": {"kind": "raw", "body": "x".repeat(len)}});
    let post_stub = |url: String, stub: serde_json::Value| async move {
        status(reqwest::Method::POST, format!("{url}/__mokksy/stubs"), stub.to_string()).await
    };

    let default = Server::start(&mut mokksy());
    let url = default.url.clone();
    assert_eq!(post_stub(url.clone(), big_stub(2 << 20)).await, 413);
    assert_eq!(post_stub(url.clone(), big_stub(1 << 20)).await, 201);
    let echo = |len: usize| status(reqwest::Method::POST, format!("{url}/p"), "y".repeat(len));
    assert_eq!(echo(2 << 20).await, 200);
    assert_eq!(echo((2 << 20) + 1).await, 413);

    let small = Server::start(mokksy().env("MOKKSY_MAX_BODY_BYTES", "1024"));
    let url = small.url.clone();
    assert_eq!(post_stub(url.clone(), big_stub(2000)).await, 413);
    assert_eq!(post_stub(url.clone(), big_stub(100)).await, 201);
    assert_eq!(status(reqwest::Method::POST, format!("{url}/p"), "y".repeat(1024)).await, 200);
    assert_eq!(status(reqwest::Method::POST, format!("{url}/p"), "y".repeat(1025)).await, 413);
}

#[tokio::test]
async fn config_is_loaded_from_the_flag_before_the_environment_and_before_binding() {
    // [SRV-10]
    let flag = config_file("stubs: [{path: /from-flag, reply: {kind: raw, body: f}}]");
    let env = config_file("stubs: [{path: /from-env, reply: {kind: raw, body: e}}]");
    let get = |url: &str, path: &str| status(reqwest::Method::GET, format!("{url}{path}"), String::new());

    let both = Server::start(mokksy().arg("--config").arg(&flag).env("MOKKSY_CONFIG", &env));
    assert_eq!((get(&both.url, "/from-flag").await, get(&both.url, "/from-env").await), (200, 404));
    let env_only = Server::start(mokksy().env("MOKKSY_CONFIG", &env));
    assert_eq!(get(&env_only.url, "/from-env").await, 200);

    // an invalid file is reported even though the port is taken: the file is read first
    let listener = std::net::TcpListener::bind("127.0.0.1:0").unwrap();
    let port = listener.local_addr().unwrap().port().to_string();
    let bad = config_file("stubs: [{path: /a, reply: {kind: no.such}}]");
    let out = mokksy().arg("--config").arg(&bad).args(["--port", &port]).output().unwrap();
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert!(stderr.contains("invalid config file") && !stderr.contains("cannot bind"), "{stderr}");
}

#[test]
fn a_config_stub_with_respond_stops_the_start_and_names_the_field() {
    // [SRV-16, SRV-185]
    let config = config_file("stubs: [{path: /a, respond: {kind: raw}}]");
    let out = mokksy().arg("--config").arg(&config).output().unwrap();
    assert!(!out.status.success());
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert!(stderr.contains("unknown field `respond`"), "{stderr}");
}

#[tokio::test]
async fn config_applies_merge_keys_and_accepts_an_empty_stub_list() {
    // [SRV-10]
    let yaml = "base: &base {kind: raw, status: 201}
stubs:
  - {path: /merged, reply: {<<: *base, status: 202}}";
    let merged_config = config_file(yaml);
    let merged = Server::start(mokksy().arg("--config").arg(&merged_config));
    assert_eq!(status(reqwest::Method::GET, format!("{}/merged", merged.url), String::new()).await, 202);

    let empty_config = config_file("stubs:\n");
    let empty = Server::start(mokksy().arg("--config").arg(&empty_config));
    let stubs = reqwest::get(format!("{}/__mokksy/stubs", empty.url)).await.unwrap().text().await.unwrap();
    assert_eq!(stubs, "[]");
}

#[test]
fn an_unreadable_config_file_stops_the_start() {
    // [SRV-11]
    let out = mokksy().args(["--config", "/no/such/mokksy.yaml"]).output().unwrap();
    assert_eq!(out.status.code(), Some(1));
    assert!(String::from_utf8_lossy(&out.stderr).contains("cannot read config file '/no/such/mokksy.yaml'"));
    assert!(out.stdout.is_empty());
}

#[tokio::test]
async fn a_missing_environment_config_file_only_warns() {
    // [SRV-12]
    let server = Server::start(mokksy().env("MOKKSY_CONFIG", "/no/such/mokksy.yaml"));
    let stubs = reqwest::get(format!("{}/__mokksy/stubs", server.url)).await.unwrap().text().await.unwrap();
    assert_eq!(stubs, "[]");
    assert!(server.finish().contains("MOKKSY_CONFIG file '/no/such/mokksy.yaml' not found"));
}

#[test]
fn a_config_with_a_repeated_key_stops_the_start() {
    // [SRV-13]
    let config = config_file("stubs:\n  - {path: /a, path: /b, reply: {kind: raw}}");
    let out = mokksy().arg("--config").arg(&config).output().unwrap();
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert_eq!(out.status.code(), Some(1));
    assert!(stderr.contains("duplicate mapping key"), "{stderr}");
}

#[test]
fn the_first_invalid_stub_in_the_config_stops_the_start_and_is_named() {
    // [SRV-13]
    let yaml = "stubs:
  - {name: fine, path: /a, reply: {kind: raw}}
  - {name: first-bad, path: /b, reply: {kind: no.such}}
  - {name: second-bad, path: /c, reply: {kind: no.such}}";
    let config = config_file(yaml);
    let out = mokksy().arg("--config").arg(&config).output().unwrap();
    let stderr = String::from_utf8_lossy(&out.stderr);
    assert_eq!(out.status.code(), Some(1));
    assert!(stderr.contains("first-bad") && !stderr.contains("second-bad"), "{stderr}");
    assert!(out.stdout.is_empty());
}

#[tokio::test]
async fn a_tie_decided_only_by_registration_order_is_logged_as_a_warning() {
    // [SRV-62, SRV-186]
    let server = Server::start(&mut mokksy());
    let http = reqwest::Client::new();
    for (id, once) in [("a", true), ("b", false), ("q", true), ("c", false)] {
        let stub = serde_json::json!({"id": id, "path": "/t", "once": once, "reply": {"kind": "raw"}});
        http.post(format!("{}/__mokksy/stubs", server.url)).json(&stub).send().await.unwrap();
    }
    // the once stubs `a` and `q` win first without a tie (SRV-186), then `b` ties with `c`
    for _ in 0..3 {
        reqwest::get(format!("{}/t", server.url)).await.unwrap();
    }
    let log = server.finish();
    let lines: Vec<_> = log.lines().filter(|l| l.contains("matched")).collect();
    assert_eq!(lines.len(), 3, "{log}");
    assert!(lines[0].contains("matched a") && !lines[0].contains("warning"), "{log}");
    assert!(lines[1].contains("matched q") && !lines[1].contains("warning"), "{log}");
    assert!(lines[2].contains("warning") && lines[2].contains("c matches equally well"), "{log}");
}

#[tokio::test]
async fn logged_bodies_are_cut_after_2000_characters() {
    // [SRV-122]
    let server = Server::start(&mut mokksy());
    let body = "é".repeat(2500);
    let stub = serde_json::json!({"path": "/big", "reply": {"kind": "raw", "body": body}});
    reqwest::Client::new().post(format!("{}/__mokksy/stubs", server.url)).json(&stub).send().await.unwrap();
    reqwest::Client::new().post(format!("{}/big", server.url)).body(body).send().await.unwrap();
    let log = server.finish();
    assert_eq!(log.matches(&format!("{}... (truncated)", "é".repeat(2000))).count(), 2, "request and response");
    assert!(!log.contains(&"é".repeat(2001)));
}

#[tokio::test]
async fn color_follows_force_color_and_no_color_but_not_a_pipe() {
    // not tagged SRV-123: "stderr is a terminal" needs a pty
    let log_with = |env: &[(&str, &str)]| {
        let mut cmd = mokksy();
        let server = Server::start(cmd.envs(env.iter().copied()));
        let url = format!("{}/nothing", server.url);
        async move {
            reqwest::get(url).await.unwrap();
            server.finish()
        }
    };
    assert!(!log_with(&[]).await.contains('\x1b'), "a pipe is not a terminal");
    assert!(log_with(&[("FORCE_COLOR", "1")]).await.contains('\x1b'));
    assert!(!log_with(&[("FORCE_COLOR", "1"), ("NO_COLOR", "1")]).await.contains('\x1b'));
}

#[tokio::test]
async fn webhook_hosts_beyond_loopback_come_from_the_environment() {
    // [SRV-166]
    let stub = |host: &str| {
        let step = serde_json::json!({"action": "webhook", "url": format!("http://{host}/hook")});
        serde_json::json!({"path": "/p", "reply": {"kind": "raw"}, "then": [step]}).to_string()
    };
    let register = |url: &str, host: &str| status(reqwest::Method::POST, format!("{url}/__mokksy/stubs"), stub(host));

    let listed = Server::start(mokksy().env("MOKKSY_WEBHOOK_HOSTS", "hooks.internal, 2001:db8::1"));
    assert_eq!(register(&listed.url, "HOOKS.internal:8080").await, 201);
    assert_eq!(register(&listed.url, "[2001:db8::1]").await, 201);
    assert_eq!(register(&listed.url, "other.internal").await, 400);
    let any = Server::start(mokksy().env("MOKKSY_WEBHOOK_HOSTS", "*"));
    assert_eq!(register(&any.url, "other.internal").await, 201);
}

#[tokio::test]
async fn webhooks_ignore_proxy_settings() {
    // [SRV-166]
    let mut command = mokksy();
    command.env("HTTP_PROXY", "http://127.0.0.1:1").env("http_proxy", "http://127.0.0.1:1");
    command.env_remove("NO_PROXY").env_remove("no_proxy").env_remove("REQUEST_METHOD");
    let server = Server::start(&mut command);
    let http = reqwest::Client::builder().no_proxy().build().unwrap();
    let step = serde_json::json!({"action": "webhook", "url": format!("{}/hook", server.url)});
    let stub = serde_json::json!({"path": "/p", "reply": {"kind": "raw"}, "then": [step]});
    http.post(format!("{}/__mokksy/stubs", server.url)).json(&stub).send().await.unwrap();
    http.get(format!("{}/p", server.url)).send().await.unwrap();

    let replies = tokio::time::timeout(std::time::Duration::from_secs(15), async {
        loop {
            let query = serde_json::json!({"type": "webhookReply"});
            let response = http.post(format!("{}/__mokksy/events/query", server.url)).json(&query).send().await;
            let replies: serde_json::Value = response.unwrap().json().await.unwrap();
            if replies != serde_json::json!([]) {
                return replies;
            }
            tokio::time::sleep(std::time::Duration::from_millis(10)).await;
        }
    })
    .await
    .expect("timed out waiting for the reply");
    assert_eq!(replies[0]["status"], 404, "{replies}");
}

#[tokio::test]
async fn the_environment_turns_on_recording_of_replies() {
    // [SRV-184]
    let server = Server::start(mokksy().env("MOKKSY_JOURNAL_RESPONSES", "true"));
    let url = server.url.clone();
    reqwest::get(format!("{url}/nope")).await.unwrap();
    let query = serde_json::json!({"type": "response"});
    let found: serde_json::Value = reqwest::Client::new()
        .post(format!("{url}/__mokksy/events/query"))
        .json(&query)
        .send()
        .await
        .unwrap()
        .json()
        .await
        .unwrap();
    assert_eq!(found[0]["body"]["error"], "no matching stub", "{found}");

    let http = reqwest::Client::new();
    for (path, reply, expected_body) in [
        ("/buffered", serde_json::json!({"kind": "raw", "body": "buffered"}), "buffered"),
        (
            "/streamed",
            serde_json::json!({"kind": "stream", "framing": "raw", "steps": [{"action": "send", "data": "streamed"}]}),
            "streamed",
        ),
    ] {
        let stub = serde_json::json!({"path": path, "recordResponse": false, "reply": reply});
        http.post(format!("{url}/__mokksy/stubs")).json(&stub).send().await.unwrap().error_for_status().unwrap();
        let reply = http.get(format!("{url}{path}")).send().await.unwrap().error_for_status().unwrap();
        assert_eq!(reply.text().await.unwrap(), expected_body);

        let events: Vec<serde_json::Value> = http
            .post(format!("{url}/__mokksy/events/query"))
            .json(&serde_json::json!({"path": path}))
            .send()
            .await
            .unwrap()
            .error_for_status()
            .unwrap()
            .json()
            .await
            .unwrap();
        let types: Vec<_> = events.iter().map(|event| event["type"].as_str().unwrap()).collect();
        if path == "/buffered" {
            assert_eq!(types, ["request", "response"]);
            assert_eq!(events[1]["bodyDropped"], "notRecorded");
            assert!(events[1]["body"].is_null());
        } else {
            assert_eq!(types, ["request", "response", "close"]);
            assert_eq!(events[2]["aborted"], false);
        }
    }

    let out = mokksy().env("MOKKSY_JOURNAL_RESPONSES", "yes").output().unwrap();
    assert!(String::from_utf8_lossy(&out.stderr).contains("MOKKSY_JOURNAL_RESPONSES must be true or false"));
}
