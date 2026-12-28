//! Request and response log on stderr, with ANSI colours and JSON highlighting on a terminal.
use crate::scope::SCOPE_PREFIX;
use mokksy_core::journal::ClosestStub;
use mokksy_core::request::Request;
use mokksy_core::stub::Stub;
use std::io::{IsTerminal, Write};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::OnceLock;

/// Set by `--quiet`: the request log stays silent.
pub(crate) static QUIET: AtomicBool = AtomicBool::new(false);

/// The end of a miss's line, naming the stub that came closest, if any did.
pub(crate) fn closest_hint(closest: Option<&ClosestStub>) -> String {
    closest.map_or_else(String::new, |c| format!(", closest stub: {}", serde_json::json!(c)))
}

/// The end of a match's line, warning if another stub matches as well as stub `id`.
pub(crate) fn tie_warning(id: &str, tied_with: Option<&Stub>) -> String {
    tied_with.map_or_else(String::new, |other| {
        let other = other.id.as_deref().unwrap_or_default();
        format!(" (warning: {other} matches equally well; {id} was registered first)")
    })
}

/// Prints the request to stderr; stdout carries only the line that clients read the port from.
/// Headers are left out, so API keys stay out of test logs.
pub(crate) fn request(req: &Request, ok: bool, outcome: &str) {
    if QUIET.load(Ordering::Relaxed) {
        return;
    }
    let body = match req.body.raw().text() {
        Some(text) => show(text),
        None => format!("<{} bytes>", req.body.raw().as_bytes().len()),
    };
    let newline = if body.is_empty() { "" } else { "\n" };
    let scope = req.scope.as_ref().map(|s| format!("{SCOPE_PREFIX}{s}")).unwrap_or_default();
    // ANSI codes: dim prefix, bold request, green or red outcome
    let [dim, bold, tone, reset] = match (use_color(), ok) {
        (false, _) => [""; 4],
        (true, true) => ["\x1b[2m", "\x1b[1m", "\x1b[32m", "\x1b[0m"],
        (true, false) => ["\x1b[2m", "\x1b[1m", "\x1b[31m", "\x1b[0m"],
    };
    // not eprintln!, which panics when nobody reads stderr any more
    let _ = writeln!(
        std::io::stderr(),
        "{dim}mokksy:{reset} {bold}{} {scope}{}{reset} -> {tone}{outcome}{reset}{newline}{body}",
        req.method,
        req.path
    );
}

/// Prints a buffered response body; streamed bodies are not logged.
pub(crate) fn response(body: &[u8]) {
    if QUIET.load(Ordering::Relaxed) {
        return;
    }
    let body = std::str::from_utf8(body).map_or_else(|_| format!("<{} bytes>", body.len()), show);
    let _ = writeln!(std::io::stderr(), "{}\n{}", paint("2", "mokksy: <- response"), body);
}

/// Truncates a body for the log and, on a colour terminal, highlights it when it looks like JSON.
fn show(text: &str) -> String {
    const MAX_CHARS: usize = 2000;
    let mut out: String = text.chars().take(MAX_CHARS).collect();
    let truncated = out.len() < text.len();
    if use_color() && matches!(out.trim_start().chars().next(), Some('{' | '[')) {
        out = highlight(&out);
    }
    if truncated {
        out.push_str("... (truncated)");
    }
    out
}

fn paint(code: &str, s: &str) -> String {
    if use_color() {
        format!("\x1b[{code}m{s}\x1b[0m")
    } else {
        s.into()
    }
}

/// Colours JSON tokens without parsing, so truncated bodies work too: keys cyan, strings green,
/// numbers yellow, `true`/`false`/`null` magenta.
fn highlight(text: &str) -> String {
    let c: Vec<char> = text.chars().collect();
    let (mut out, mut i) = (String::new(), 0);
    while i < c.len() {
        let end = if c[i] == '"' {
            let mut j = i + 1;
            while j < c.len() && c[j] != '"' {
                j += if c[j] == '\\' { 2 } else { 1 };
            }
            (j + 1).min(c.len())
        } else if c[i].is_ascii_digit() || c[i] == '-' {
            i + c[i..].iter().take_while(|x| x.is_ascii_digit() || "+-.eE".contains(**x)).count()
        } else if c[i].is_ascii_alphabetic() {
            i + c[i..].iter().take_while(|x| x.is_ascii_alphabetic()).count()
        } else {
            i + 1
        };
        let token: String = c[i..end].iter().collect();
        let code = match c[i] {
            '"' if c[end..].iter().find(|x| !x.is_whitespace()) == Some(&':') => "36",
            '"' => "32",
            '0'..='9' | '-' => "33",
            _ if matches!(token.as_str(), "true" | "false" | "null") => "35",
            _ => "",
        };
        out.push_str(&if code.is_empty() { token } else { format!("\x1b[{code}m{token}\x1b[0m") });
        i = end;
    }
    out
}

/// `NO_COLOR` wins, then `FORCE_COLOR` (for launchers that pipe stderr), then whether stderr is a terminal.
fn use_color() -> bool {
    static COLOR: OnceLock<bool> = OnceLock::new();
    *COLOR.get_or_init(|| {
        let var = |name| std::env::var(name).ok().filter(|v| !v.is_empty());
        var("NO_COLOR").is_none() && var("FORCE_COLOR").map_or_else(|| std::io::stderr().is_terminal(), |v| v != "0")
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn highlight_colours_keys_values_and_literals() {
        assert_eq!(
            highlight(r#"{"a": 1, "b": "x\"y", "c": null}"#),
            "{\x1b[36m\"a\"\x1b[0m: \x1b[33m1\x1b[0m, \x1b[36m\"b\"\x1b[0m: \x1b[32m\"x\\\"y\"\x1b[0m, \x1b[36m\"c\"\x1b[0m: \x1b[35mnull\x1b[0m}"
        );
    }
}
