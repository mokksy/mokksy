//! A downstream binary mounts its own route (here a WebSocket echo) on the normal server CLI.
//! The test re-executes itself as that binary: with `MOKKSY_EXTENSION_SERVER` set it runs
//! `cli::run_with`, otherwise it drives it over HTTP and WebSocket. `harness = false`: the CLI reads the process args.
use axum::{
    extract::ws::WebSocketUpgrade,
    routing::{get, post},
    Router,
};
use futures_util::{SinkExt, StreamExt};
use std::io::Write;
use std::process::Stdio;
use std::time::Duration;
use tokio::io::{AsyncBufReadExt, BufReader};
use tokio::process::Command;
use tokio::time::timeout;
use tokio_tungstenite::tungstenite::Message;

const SERVER_ENV: &str = "MOKKSY_EXTENSION_SERVER";
const DEADLINE: Duration = Duration::from_secs(30);

fn extend(router: Router) -> Router {
    router.route("/neutral/size", post(|body: axum::body::Bytes| async move { body.len().to_string() })).route(
        "/neutral/ws",
        get(|ws: WebSocketUpgrade| async {
            ws.on_upgrade(|mut socket| async move {
                while let Some(Ok(axum::extract::ws::Message::Text(text))) = socket.recv().await {
                    let reply = axum::extract::ws::Message::Text(format!("echo:{text}").into());
                    if socket.send(reply).await.is_err() {
                        break;
                    }
                }
            })
        }),
    )
}

fn main() {
    if std::env::var_os(SERVER_ENV).is_some() {
        let runtime = tokio::runtime::Runtime::new().unwrap();
        runtime.block_on(mokksy::cli::run_with("neutral", "0", mokksy::default_registry(), extend));
        return;
    }
    tokio::runtime::Runtime::new().unwrap().block_on(async {
        // A hung server must fail the test, not stall it.
        timeout(DEADLINE, upgrades_and_exchanges_messages_next_to_the_normal_server())
            .await
            .expect("extension test exceeded its deadline");
    });
    println!("extension: ok");
}

async fn upgrades_and_exchanges_messages_next_to_the_normal_server() {
    // [SRV-153]
    let mut yaml = tempfile::Builder::new().suffix(".yaml").tempfile().unwrap();
    yaml.write_all(b"stubs: [{path: /from-yaml, respond: {kind: raw, body: ok}}]").unwrap();
    let mut child = Command::new(std::env::current_exe().unwrap())
        .env(SERVER_ENV, "1")
        .env_remove("MOKKSY_CONFIG")
        .env("MOKKSY_MAX_BODY_BYTES", "16")
        .kill_on_drop(true)
        .args(["--port", "0", "--quiet", "--exit-on-stdin-eof", "--config"])
        .arg(yaml.path())
        .stdin(Stdio::piped())
        .stdout(Stdio::piped())
        .spawn()
        .unwrap();
    let mut lines = BufReader::new(child.stdout.take().unwrap()).lines();
    let line = timeout(DEADLINE, lines.next_line())
        .await
        .expect("server did not announce its address")
        .unwrap()
        .expect("server closed stdout");
    let base = line.trim().strip_prefix("MOKKSY_LISTENING ").expect(&line).to_string();

    let (mut ws, _) =
        tokio_tungstenite::connect_async(format!("{}/neutral/ws", base.replacen("http", "ws", 1))).await.unwrap();
    ws.send(Message::text("hi")).await.unwrap();
    let echoed = timeout(DEADLINE, ws.next()).await.expect("no echo");
    assert_eq!(echoed.unwrap().unwrap(), Message::text("echo:hi"));

    let get = |path: &str| reqwest::get(format!("{base}{path}"));
    assert_eq!(get("/from-yaml").await.unwrap().text().await.unwrap(), "ok");
    assert_eq!(get("/__mokksy/health").await.unwrap().text().await.unwrap(), "ok");
    assert_eq!(get("/no-such-path").await.unwrap().status(), 404);
    let post = |body: &'static str| reqwest::Client::new().post(format!("{base}/neutral/size")).body(body).send();
    assert_eq!(post("small").await.unwrap().text().await.unwrap(), "5");
    assert_eq!(post("this body is over the sixteen byte limit").await.unwrap().status(), 413);
    drop(child.stdin.take());
    let status = timeout(DEADLINE, child.wait()).await.expect("server did not exit").unwrap();
    assert!(status.success(), "server exited with {status}");
}
