#![allow(dead_code)]
//! Scaffolding shared by the integration tests.
use mokksy_client::Client;
use std::time::Duration;

/// Serves `app` on a free localhost port and returns its base URL.
pub async fn serve(app: axum::Router) -> String {
    let listener = tokio::net::TcpListener::bind("127.0.0.1:0").await.unwrap();
    let url = format!("http://{}", listener.local_addr().unwrap());
    tokio::spawn(async move { axum::serve(listener, app).await.unwrap() });
    url
}

/// Control client for a fresh bundled server.
pub async fn client() -> Client {
    Client::new(&serve(mokksy::app()).await).unwrap()
}

/// A frame can span several HTTP chunks. Read until all expected bytes arrive.
pub async fn expect_bytes(response: &mut reqwest::Response, expected: &[u8]) {
    let mut seen = Vec::new();
    tokio::time::timeout(Duration::from_secs(5), async {
        while seen.len() < expected.len() {
            let chunk = response.chunk().await.unwrap().expect("stream ended early");
            seen.extend_from_slice(&chunk);
        }
    })
    .await
    .expect("timed out waiting for stream bytes");
    assert_eq!(seen, expected);
}
