#![allow(dead_code)]
//! Scaffolding shared by the integration tests.
use mokksy_client::Client;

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
