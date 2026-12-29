//! Command line of the `mokksy` binary, for every binary that serves its own set of providers.
use crate::{
    build, parse_journal_limits, parse_journal_responses, parse_max_body_bytes, set_quiet, JournalLimits, Settings,
    JOURNAL_RESPONSES_ENV,
};
use crate::{JOURNAL_BYTES_ENV, JOURNAL_ENTRIES_ENV, MAX_BODY_ENV, WEBHOOK_HOSTS_ENV};
use mokksy_core::registry::Registry;
use tokio::net::TcpListener;

/// Runs the server with the providers of `registry` until the process ends, reading the process arguments.
/// `name` and `version` identify the binary in `--version`, usage and error messages. Exits with code 1 if the
/// server cannot start.
///
/// ```no_run
/// # async fn start() {
/// let mut registry = mokksy::default_registry();
/// registry.add("my.kind", |_, _, _| Ok(mokksy_core::plan::Plan::sse(vec![])));
/// mokksy::cli::run("my-mokksy", env!("CARGO_PKG_VERSION"), registry).await;
/// # }
/// ```
pub async fn run(name: &str, version: &str, registry: Registry) {
    run_with(name, version, registry, |router| router).await
}

/// Like [`run`], with a callback that can add routes to the configured router.
/// Added routes take precedence over the stub fallback, including stubs loaded from YAML.
/// Avoid overlapping admin routes because axum panics on conflicting registrations.
///
/// The request body limit applies to axum extractors such as `Bytes` and `Json`.
/// Handlers that read raw bodies or WebSocket messages must enforce their own limits.
///
/// ```no_run
/// # async fn start() {
/// mokksy::cli::run_with("my-mokksy", "1", mokksy::default_registry(), |router| {
///     router.route("/hello", axum::routing::get(|| async { "hi" }))
/// })
/// .await;
/// # }
/// ```
pub async fn run_with(
    name: &str,
    version: &str,
    registry: Registry,
    extend: impl FnOnce(axum::Router) -> axum::Router,
) {
    // port 0 = ephemeral
    let args: Vec<String> = std::env::args().collect();
    let args = parse(&args).unwrap_or_else(|e| {
        eprintln!("{name}: {e}\nusage: {name} {OPTIONS}");
        std::process::exit(1);
    });
    if args.version {
        println!("{name} {version}");
        return;
    }
    set_quiet(args.quiet);
    let addr = format!("{}:{}", args.host, args.port);
    let limit = std::env::var(MAX_BODY_ENV).ok();
    let max_body_bytes = parse_max_body_bytes(limit.as_deref()).unwrap_or_else(|e| {
        eprintln!("{name}: {e}");
        std::process::exit(1);
    });
    let env = |name| std::env::var(name).ok();
    let (entries, bytes) = (env(JOURNAL_ENTRIES_ENV), env(JOURNAL_BYTES_ENV));
    let journal = parse_journal_limits(entries.as_deref(), bytes.as_deref(), max_body_bytes).unwrap_or_else(|e| {
        eprintln!("{name}: {e}");
        std::process::exit(1);
    });
    let journal_responses = parse_journal_responses(env(JOURNAL_RESPONSES_ENV).as_deref()).unwrap_or_else(|e| {
        eprintln!("{name}: {e}");
        std::process::exit(1);
    });
    // stubs are loaded before the port is bound, so the first request can already match
    let app = build_app(name, registry, &args.config, max_body_bytes, journal, journal_responses).unwrap_or_else(|e| {
        eprintln!("{name}: {e}");
        std::process::exit(1);
    });
    let app = extend(app).layer(axum::extract::DefaultBodyLimit::max(max_body_bytes));
    let listener = TcpListener::bind(&addr).await.unwrap_or_else(|e| {
        eprintln!("{name}: cannot bind {addr}: {e}");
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

const OPTIONS: &str = "[--port N] [--host H] [--config FILE] [--exit-on-stdin-eof] [--quiet] [--version]";

struct Args {
    host: String,
    port: String,
    config: String,
    exit_on_stdin_eof: bool,
    quiet: bool,
    version: bool,
}

impl Args {
    fn set_switch(&mut self, flag: &str) -> bool {
        let enabled = match flag {
            "--exit-on-stdin-eof" => &mut self.exit_on_stdin_eof,
            "--quiet" => &mut self.quiet,
            "--version" => &mut self.version,
            _ => return false,
        };
        *enabled = true;
        true
    }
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
    let mut rest = args.iter().skip(1).map(String::as_str);
    while let Some(flag) = rest.next() {
        if out.set_switch(flag) {
            continue;
        }
        let slot = match flag {
            "--port" => &mut port,
            "--host" => &mut host,
            "--config" => &mut config,
            _ => return Err(format!("unknown argument '{flag}'")),
        };
        let value =
            rest.next().filter(|value| !value.starts_with("--")).ok_or_else(|| format!("{flag} needs a value"))?;
        slot.get_or_insert_with(|| value.to_owned());
    }
    out.host = host.unwrap_or(out.host);
    out.port = port.unwrap_or(out.port);
    out.config = config.unwrap_or(out.config);
    Ok(out)
}

/// `--config` must exist; a missing `MOKKSY_CONFIG` file only warns, so an image can set a default path.
fn build_app(
    name: &str,
    registry: Registry,
    flag: &str,
    max_body_bytes: usize,
    journal: JournalLimits,
    journal_responses: bool,
) -> Result<axum::Router, String> {
    let env = std::env::var("MOKKSY_CONFIG").unwrap_or_default();
    let path = if flag.is_empty() { env.trim() } else { flag };
    let webhook_hosts = std::env::var(WEBHOOK_HOSTS_ENV).unwrap_or_default();
    let settings = Settings { webhook_hosts, journal_responses };
    if path.is_empty() {
        return build(registry, max_body_bytes, journal, None, settings);
    }
    if flag.is_empty() && !std::path::Path::new(path).exists() {
        eprintln!("{name}: MOKKSY_CONFIG file '{path}' not found, starting without stubs");
        return build(registry, max_body_bytes, journal, None, settings);
    }
    let yaml = std::fs::read_to_string(path).map_err(|e| format!("cannot read config file '{path}': {e}"))?;
    build(registry, max_body_bytes, journal, Some(&yaml), settings)
        .map_err(|e| format!("invalid config file '{path}': {e}"))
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

    #[test]
    fn repeated_value_flags_keep_the_first_value_but_validate_every_occurrence() {
        // [SRV-1, SRV-8]
        let parsed = super::parse(&args(&[
            "--port",
            "1",
            "--port",
            "2",
            "--host",
            "localhost",
            "--host",
            "127.0.0.1",
            "--config",
            "first.yaml",
            "--config",
            "second.yaml",
        ]))
        .unwrap();
        assert_eq!(
            (parsed.port.as_str(), parsed.host.as_str(), parsed.config.as_str()),
            ("1", "localhost", "first.yaml")
        );
        assert_eq!(super::parse(&args(&["--port", "1", "--port"])).err().as_deref(), Some("--port needs a value"));
    }
}
