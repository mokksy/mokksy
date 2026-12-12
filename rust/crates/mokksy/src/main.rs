use tokio::net::TcpListener;

#[tokio::main]
async fn main() {
    // usage: mokksy [--port N] [--host H] [--config FILE] [--exit-on-stdin-eof] [--quiet] [--version]   (port 0 = ephemeral)
    let args: Vec<String> = std::env::args().collect();
    if args.iter().any(|a| a == "--version") {
        println!("mokksy {}", env!("CARGO_PKG_VERSION"));
        return;
    }
    if let Err(e) = check_args(&args) {
        eprintln!("mokksy: {e}\n{USAGE}");
        std::process::exit(1);
    }
    mokksy::set_quiet(args.iter().any(|a| a == "--quiet"));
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

const USAGE: &str = "usage: mokksy [--port N] [--host H] [--config FILE] [--exit-on-stdin-eof] [--quiet] [--version]";

/// Rejects unknown flags and a `--port`, `--host` or `--config` without a value.
fn check_args(args: &[String]) -> Result<(), String> {
    let mut rest = args.iter().skip(1);
    while let Some(a) = rest.next() {
        match a.as_str() {
            "--exit-on-stdin-eof" | "--quiet" | "--version" => {}
            "--port" | "--host" | "--config" => match rest.next() {
                Some(v) if !v.starts_with("--") => {}
                _ => return Err(format!("{a} needs a value")),
            },
            _ => return Err(format!("unknown argument '{a}'")),
        }
    }
    Ok(())
}

fn arg(args: &[String], name: &str, default: &str) -> String {
    args.iter().position(|a| a == name).and_then(|i| args.get(i + 1)).cloned().unwrap_or(default.into())
}

fn bind_addr(args: &[String]) -> String {
    format!("{}:{}", arg(args, "--host", "127.0.0.1"), arg(args, "--port", "4242"))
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
    fn binds_loopback_4242_unless_host_and_port_say_otherwise() {
        // [SRV-1]
        let args = |a: &[&str]| a.iter().map(|s| s.to_string()).collect::<Vec<_>>();
        assert_eq!(super::bind_addr(&args(&["mokksy"])), "127.0.0.1:4242");
        assert_eq!(super::bind_addr(&args(&["mokksy", "--host", "0.0.0.0", "--port", "9"])), "0.0.0.0:9");
    }

    #[test]
    fn rejects_unknown_flags_and_flags_without_a_value() {
        // [SRV-8]
        let args =
            |a: &[&str]| std::iter::once("mokksy").chain(a.iter().copied()).map(String::from).collect::<Vec<_>>();
        assert!(super::check_args(&args(&["--port", "0", "--quiet", "--exit-on-stdin-eof"])).is_ok());
        for bad in [&["--prot", "1"][..], &["--port"], &["--host", "--quiet"], &["stray"]] {
            assert!(super::check_args(&args(bad)).is_err(), "{bad:?}");
        }
    }
}
