use tokio::net::TcpListener;

#[tokio::main]
async fn main() {
    // usage: mokksy [--port N] [--host H] [--config FILE] [--exit-on-stdin-eof] [--quiet] [--version]   (port 0 = ephemeral)
    let args: Vec<String> = std::env::args().collect();
    let args = parse(&args).unwrap_or_else(|e| {
        eprintln!("mokksy: {e}\n{USAGE}");
        std::process::exit(1);
    });
    if args.version {
        println!("mokksy {}", env!("CARGO_PKG_VERSION"));
        return;
    }
    mokksy::set_quiet(args.quiet);
    let addr = format!("{}:{}", args.host, args.port);
    let limit = std::env::var(mokksy::MAX_BODY_ENV).ok();
    let max_body_bytes = mokksy::parse_max_body_bytes(limit.as_deref()).unwrap_or_else(|e| {
        eprintln!("mokksy: {e}");
        std::process::exit(1);
    });
    // stubs are loaded before the port is bound, so the first request can already match
    let app = build_app(&args.config, max_body_bytes).unwrap_or_else(|e| {
        eprintln!("mokksy: {e}");
        std::process::exit(1);
    });
    let listener = TcpListener::bind(&addr).await.unwrap_or_else(|e| {
        eprintln!("mokksy: cannot bind {addr}: {e}");
        std::process::exit(1);
    });
    if args.exit_on_stdin_eof {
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

struct Args {
    host: String,
    port: String,
    config: String,
    exit_on_stdin_eof: bool,
    quiet: bool,
    version: bool,
}

/// Rejects unknown flags and a `--port`, `--host` or `--config` without a value; the first occurrence of a flag wins.
fn parse(args: &[String]) -> Result<Args, String> {
    let mut out = Args {
        host: "127.0.0.1".into(),
        port: "4242".into(),
        config: "".into(),
        exit_on_stdin_eof: false,
        quiet: false,
        version: false,
    };
    let (mut host, mut port, mut config) = (None, None, None);
    let mut rest = args.iter().skip(1);
    while let Some(a) = rest.next() {
        match a.as_str() {
            "--exit-on-stdin-eof" => out.exit_on_stdin_eof = true,
            "--quiet" => out.quiet = true,
            "--version" => out.version = true,
            "--port" | "--host" | "--config" => match rest.next() {
                Some(v) if !v.starts_with("--") => {
                    let slot = match a.as_str() {
                        "--port" => &mut port,
                        "--host" => &mut host,
                        _ => &mut config,
                    };
                    slot.get_or_insert(v.clone());
                }
                _ => return Err(format!("{a} needs a value")),
            },
            _ => return Err(format!("unknown argument '{a}'")),
        }
    }
    out.host = host.unwrap_or(out.host);
    out.port = port.unwrap_or(out.port);
    out.config = config.unwrap_or(out.config);
    Ok(out)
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
    fn args(a: &[&str]) -> Vec<String> {
        std::iter::once("mokksy").chain(a.iter().copied()).map(String::from).collect()
    }

    #[test]
    fn binds_loopback_4242_unless_host_and_port_say_otherwise() {
        // [SRV-1]
        let d = super::parse(&args(&[])).unwrap();
        assert_eq!((d.host.as_str(), d.port.as_str()), ("127.0.0.1", "4242"));
        let a = super::parse(&args(&["--host", "0.0.0.0", "--port", "9"])).unwrap();
        assert_eq!((a.host.as_str(), a.port.as_str()), ("0.0.0.0", "9"));
    }

    #[test]
    fn rejects_unknown_flags_and_flags_without_a_value() {
        // [SRV-8]
        assert!(super::parse(&args(&["--port", "0", "--quiet", "--exit-on-stdin-eof"])).is_ok());
        for bad in [&["--prot", "1"][..], &["--port"], &["--host", "--quiet"], &["stray"]] {
            assert!(super::parse(&args(bad)).is_err(), "{bad:?}");
        }
    }
}
