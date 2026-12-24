#[tokio::main]
async fn main() {
    mokksy::cli::run("mokksy", env!("CARGO_PKG_VERSION"), mokksy::default_registry()).await;
}
