use tokio::net::TcpListener;

#[tokio::main]
async fn main() {
    // usage: mokksy [--port N] [--host H] [--config FILE] [--exit-on-stdin-eof] [--version]   (port 0 = ephemeral)
    let args: Vec<String> = std::env::args().collect();
    if args.iter().any(|a| a == "--version") {
        println!("mokksy {}", env!("CARGO_PKG_VERSION"));
        return;
    }
    let arg = |name: &str, default: &str| arg(&args, name, default);
    let addr = bind_addr(&args);
    let limit = std::env::var(mokksy::MAX_BODY_ENV).ok();
    let max_body_bytes = mokksy::parse_max_body_bytes(limit.as_deref()).unwrap_or_else(|e| {
        eprintln!("mokksy: {e}");
        std::process::exit(1);
    });
    // stubs are loaded before the port is bound, so the first request can already match
    let app = build_app(&arg("--config", ""), max_body_bytes).unwrap_or_else(|e| {
        eprintln!("mokksy: {e}");
        std::process::exit(1);
    });
    let listener = TcpListener::bind(&addr).await.unwrap_or_else(|e| {
        eprintln!("mokksy: cannot bind {addr}: {e}");
        std::process::exit(1);
    });
    if args.iter().any(|a| a == "--exit-on-stdin-eof") {
        // lets test clients avoid orphaned servers if the parent JVM/Node process dies
        tokio::spawn(async {
            let _ = tokio::io::copy(&mut tokio::io::stdin(), &mut tokio::io::sink()).await;
            std::process::exit(0);
        });
    }
    // clients parse this line to discover the port
    println!("MOKKSY_LISTENING http://{}", listener.local_addr().unwrap());
    axum::serve(listener, app).await.unwrap();
}

fn arg(args: &[String], name: &str, default: &str) -> String {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).cloned().unwrap_or(default.into())
}

fn bind_addr(args: &[String]) -> String {
    format!("{}:{}", arg(args, "--host", "127.0.0.1"), arg(args, "--port", "8080"))
}

/// `--config` must exist; a missing `MOKKSY_CONFIG` file only warns, so an image can set a default path.
fn build_app(flag: &str, max_body_bytes: usize) -> Result<axum::Router, String> {
    let registry = mokksy::default_registry();
    let env = std::env::var("MOKKSY_CONFIG").unwrap_or_default();
    let path = if flag.is_empty() { env.trim() } else { flag };
    if path.is_empty() {
        return Ok(mokksy::app_with_limit(registry, max_body_bytes));
    }
    if flag.is_empty() && !std::path::Path::new(path).exists() {
        eprintln!("mokksy: MOKKSY_CONFIG file '{path}' not found, starting without stubs");
        return Ok(mokksy::app_with_limit(registry, max_body_bytes));
    }
    let yaml = std::fs::read_to_string(path).map_err(|e| format!("cannot read config file '{path}': {e}"))?;
    mokksy::app_with_config(registry, max_body_bytes, &yaml).map_err(|e| format!("invalid config file '{path}': {e}"))
}

#[cfg(test)]
mod tests {
    #[test]
    fn binds_loopback_8080_unless_host_and_port_say_otherwise() {
        // [SRV-1]
        let args = |a: &[&str]| a.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        assert_eq!(super::bind_addr(&args(&["mokksy"])), "127.0.0.1:8080");
        assert_eq!(super::bind_addr(&args(&["mokksy", "--host", "0.0.0.0", "--port", "9"])), "0.0.0.0:9");
    }
}
