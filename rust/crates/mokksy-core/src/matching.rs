//! Request matching: every condition of a stub must hold; the stub with most conditions wins.
use crate::request::Request;
use crate::stub::{Matcher, Stub};
use serde_json::Value;
use std::borrow::Cow;
use std::collections::HashSet;

/// How well a stub fits a request: the number of conditions met, and a description of each one that is not.
pub struct Evaluation {
    pub score: usize,
    pub failed: Vec<String>,
}

impl Evaluation {
    fn check(&mut self, ok: bool, describe: impl FnOnce() -> String) {
        if ok {
            self.score += 1;
        } else {
            self.failed.push(describe());
        }
    }
}

/// Returns the specificity score if the stub matches, `None` otherwise.
pub fn score(stub: &Stub, req: &Request) -> Option<usize> {
    // most stubs are for other routes or scopes: skip them before their body conditions walk the request
    if !in_scope(stub, req) || !path_matches(stub, req) {
        return None;
    }
    let e = evaluate(stub, req);
    e.failed.is_empty().then_some(e.score)
}

/// Unscoped stubs serve every request.
fn in_scope(stub: &Stub, req: &Request) -> bool {
    stub.scope.is_none() || stub.scope == req.scope
}

fn path_matches(stub: &Stub, req: &Request) -> bool {
    stub.path_regex.as_ref().map_or_else(|| stub.path == req.path, |r| r.is_match(&req.path))
}

/// Checks every condition (no short-circuit), so a miss can be explained.
pub fn evaluate(stub: &Stub, req: &Request) -> Evaluation {
    let mut e = Evaluation { score: 0, failed: Vec::new() };
    // not scored: `Engine` ranks scoped stubs above shared ones on its own
    if let Some(scope) = stub.scope.as_ref().filter(|_| !in_scope(stub, req)) {
        e.failed.push(format!("scope: expected '{scope}'"));
    }
    e.check(path_matches(stub, req), || format!("path: expected '{}' but was '{}'", stub.path, req.path));
    if let Some(m) = &stub.method {
        e.check(m.eq_ignore_ascii_case(&req.method), || format!("method: expected {m} but was {}", req.method));
    }
    for (k, v) in &stub.headers {
        e.check(req.headers.get(&k.to_ascii_lowercase()) == Some(v), || format!("header: {k} mismatch"));
    }
    if !stub.query.is_empty() {
        let given: Vec<_> = form_urlencoded::parse(req.query.as_deref().unwrap_or("").as_bytes()).collect();
        for (k, v) in &stub.query {
            e.check(given.iter().any(|(n, x)| n == k && x == v), || format!("query: {k} = '{v}'"));
        }
    }
    let cookie = |name: &str| cookie(req, name);
    for (k, v) in &stub.cookies {
        e.check(cookie(k) == Some(v.as_str()), || format!("cookie: {k} = '{v}'"));
    }
    for (k, r) in &stub.cookie_regexes {
        e.check(cookie(k).is_some_and(|v| r.is_match(v)), || format!("cookie: {k} matches {}", r.as_str()));
    }
    for k in &stub.absent_cookies {
        e.check(cookie(k).is_none(), || format!("cookie: {k} absent"));
    }
    for needle in &stub.body_contains {
        e.check(contains(req.body.raw().as_bytes(), needle.as_bytes()), || format!("body: contains '{needle}'"));
    }
    for m in &stub.matchers {
        e.check(holds(m, req), || {
            let want = m
                .equals
                .as_ref()
                .map(|v| format!("equals {v}"))
                .or_else(|| m.equals_or_missing.as_ref().map(|v| format!("equals {v} or is missing")))
                .or_else(|| m.contains.as_ref().map(|c| format!("contains '{c}'")))
                .or_else(|| m.matches.as_ref().map(|r| format!("matches '{r}'")))
                .or_else(|| m.near.map(|n| format!("near {n}")))
                .unwrap_or_default();
            match target(&m.path) {
                Some(("header", name)) => format!("header '{name}': mismatch"), // SRV-66: no expected header values
                Some((kind, "")) if kind == "path" || kind == "method" => format!("{kind}: {want}"),
                Some((kind, name)) => format!("{kind} '{name}': {want}"),
                None => format!("invalid matcher target '{}'", m.path),
            }
        });
    }
    e
}

/// Whether the request meets every matcher; they must be compiled.
pub(crate) fn all_hold(matchers: &[Matcher], req: &Request) -> bool {
    matchers.iter().all(|m| holds(m, req))
}

fn cookie<'a>(req: &'a Request, name: &str) -> Option<&'a str> {
    req.headers.get("cookie")?.split(';').filter_map(|c| c.trim().split_once('=')).find(|c| c.0 == name).map(|c| c.1)
}

/// Parses a matcher target. An empty or `/`-leading path addresses the body.
pub(crate) fn target(path: &str) -> Option<(&str, &str)> {
    if path.is_empty() || path.starts_with('/') {
        return Some(("body", path));
    }
    if matches!(path, "path" | "method" | "text") {
        return Some((path, ""));
    }
    path.split_once(':').filter(|(kind, name)| matches!(*kind, "header" | "query" | "cookie") && !name.is_empty())
}

/// The values a matcher's target selects from the request.
fn values<'a>(path: &str, req: &'a Request) -> Vec<Cow<'a, Value>> {
    let text = |s: &str| Cow::Owned(Value::String(s.to_owned()));
    match target(path) {
        Some(("header", name)) => req.headers.get(&name.to_ascii_lowercase()).map(|v| text(v)).into_iter().collect(),
        Some(("query", name)) => form_urlencoded::parse(req.query.as_deref().unwrap_or("").as_bytes())
            .filter(|(n, _)| n == name)
            .map(|(_, v)| text(&v))
            .collect(),
        Some(("cookie", name)) => cookie(req, name).map(text).into_iter().collect(),
        Some(("path", _)) => vec![text(&req.path)],
        Some(("method", _)) => vec![text(&req.method)],
        Some(("body", pointer)) => resolve(pointer, req.value()).into_iter().map(Cow::Borrowed).collect(),
        _ => Vec::new(),
    }
}

fn holds(m: &Matcher, req: &Request) -> bool {
    if m.path == "text" {
        let actual = req.body.raw().as_bytes();
        let is = |v: &Value| v.as_str().is_some_and(|s| s.as_bytes() == actual);
        if let Some(expected) = &m.equals_or_missing {
            return is(expected);
        }
        return m.equals.as_ref().is_none_or(is)
            && m.contains.as_ref().is_none_or(|c| contains(actual, c.as_bytes()))
            && m.regex.as_ref().is_none_or(|r| r.is_match(actual))
            && m.near.is_none();
    }
    let values = values(&m.path, req);
    let equals = |actual: &Value, expected: &Value| match (m.path.as_str(), actual.as_str(), expected.as_str()) {
        ("method", Some(actual), Some(expected)) => actual.eq_ignore_ascii_case(expected),
        _ => json_eq(actual, expected),
    };
    if let Some(expected) = &m.equals_or_missing {
        return values.is_empty() || values.iter().any(|v| equals(v, expected));
    }
    values.iter().any(|v| {
        m.equals.as_ref().is_none_or(|e| equals(v, e))
            && m.contains.as_ref().is_none_or(|c| leaf_contains(v, c))
            && m.regex.as_ref().is_none_or(|r| v.as_str().is_some_and(|s| r.is_match(s.as_bytes())))
            && m.near.is_none_or(|n| v.as_f64().is_some_and(|x| (x - n).abs() <= m.epsilon.unwrap_or(1e-6)))
    })
}

fn contains(haystack: &[u8], needle: &[u8]) -> bool {
    memchr::memmem::find(haystack, needle).is_some()
}

fn json_eq(a: &Value, b: &Value) -> bool {
    match (a, b) {
        (Value::Number(x), Value::Number(y)) => x.as_f64() == y.as_f64(),
        _ => a == b,
    }
}

/// True if any string leaf under `v` (object values, array items) contains `needle`; scalars match by their text.
fn leaf_contains(v: &Value, needle: &str) -> bool {
    match v {
        Value::String(s) => s.contains(needle),
        Value::Array(a) => a.iter().any(|e| leaf_contains(e, needle)),
        Value::Object(o) => o.values().any(|e| leaf_contains(e, needle)),
        Value::Null => false,
        other => other.to_string().contains(needle),
    }
}

pub fn resolve<'a>(path: &str, root: &'a Value) -> Vec<&'a Value> {
    let mut cur = vec![root];
    for seg in path.split('/').skip(1) {
        let mut next = Vec::new();
        let mut seen = HashSet::new();
        for v in cur {
            match (seg, v) {
                ("*", Value::Array(a)) => next.extend(a.iter()),
                (s, Value::Array(a)) if s.starts_with('[') && s.ends_with(']') => {
                    if let Some((k, want)) = s[1..s.len() - 1].split_once('=') {
                        next.extend(a.iter().filter(|e| e.get(k).and_then(Value::as_str) == Some(want)));
                    }
                }
                ("**", _) => {
                    let mut stack = vec![v];
                    while let Some(v) = stack.pop() {
                        // already walked from an ancestor, and so were its descendants
                        if !seen.insert(std::ptr::from_ref(v)) {
                            continue;
                        }
                        next.push(v);
                        match v {
                            Value::Array(a) => stack.extend(a),
                            Value::Object(o) => stack.extend(o.values()),
                            _ => {}
                        }
                    }
                }
                (s, Value::Object(o)) => {
                    match s.strip_prefix('{').and_then(|s| s.strip_suffix('}')).filter(|k| k.contains(',')) {
                        Some(keys) => next.extend(keys.split(',').filter_map(|k| o.get(k))),
                        None => next.extend(o.get(s)),
                    }
                }
                (s, Value::Array(a)) => next.extend(s.parse::<usize>().ok().and_then(|i| a.get(i))),
                _ => {}
            }
        }
        // `{a,a}` names a value twice; keeping each once stops the set from multiplying
        if seg.starts_with('{') {
            next.retain(|v| seen.insert(std::ptr::from_ref(*v)));
        }
        cur = next;
    }
    cur
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::registry::Registry;
    use crate::request::RequestBody;
    use crate::stub::StubSpec;
    use serde_json::json;

    fn request(body: Value) -> Request {
        Request {
            method: "GET".into(),
            path: "/p".into(),
            headers: [("x-tenant".to_string(), "acme".to_string())].into(),
            query: Some("page=2&tag=a&tag=b".into()),
            body: RequestBody::new("", Some(body)),
            scope: None,
            stream: None,
        }
    }

    fn holds(m: &Matcher, body: &Value) -> bool {
        super::holds(m, &request(body.clone()))
    }

    #[test]
    fn a_value_is_selected_once_however_many_ways_lead_to_it() {
        // [SRV-47]
        let body = json!({"a": {"b": 1}});
        assert_eq!(resolve("/**/**", &body).len(), 3);
        assert_eq!(resolve("/{a,a}/{b,b}", &body).len(), 1);
    }

    #[test]
    fn http_conditions_are_scored_and_explained() {
        // [SRV-41, SRV-43, SRV-44, SRV-45, SRV-46]
        let spec: StubSpec = serde_json::from_value(json!({
            "path": "/things/\\d+", "pathIsRegex": true, "query": {"q": "a b"},
            "cookies": {"id": "1"}, "cookiePatterns": {"session": "sess-.*"}, "absentCookies": ["admin"],
            "bodyContains": ["hello"], "respond": {"kind": "raw"}
        }))
        .unwrap();
        let stub = Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).unwrap();
        let mut req = Request {
            method: "GET".into(),
            path: "/things/42".into(),
            headers: [("cookie".to_string(), "id=1; session=sess-9".to_string())].into(),
            query: Some("q=a+b".into()),
            body: "say hello".into(),
            scope: None,
            stream: None,
        };
        assert_eq!(score(&stub, &req), Some(6));

        req.path = "/things/42/x".into();
        req.headers.insert("cookie".into(), "id=2; admin=y".into());
        req.query = None;
        req.body = "".into();
        let e = evaluate(&stub, &req);
        assert_eq!((e.score, e.failed.len()), (0, 6), "{:?}", e.failed);
    }

    #[test]
    fn pointer_with_filter_and_wildcard() {
        // [SRV-47, SRV-48, SRV-50]
        let b = json!({"messages":[{"role":"system","content":"s"},{"role":"user","content":"hello world"}]});
        let m = |path: &str, c: &str| Matcher {
            path: path.into(),
            equals: None,
            equals_or_missing: None,
            contains: Some(c.into()),
            near: None,
            matches: None,
            regex: None,
            epsilon: None,
        };
        assert!(holds(&m("/messages/[role=user]/content", "hello"), &b));
        assert!(!holds(
            &m("/messages/[role=user]/content", "s"),
            &json!({"messages":[{"role":"system","content":"s"}]})
        ));
        assert!(holds(&m("/messages/*/content", "s"), &b));
        // content-part arrays and quotes must not break substring matching
        let parts = json!({"messages":[{"role":"user","content":[{"type":"text","text":"say \"hi\"\nnow"}]}]});
        assert!(holds(&m("/messages/[role=user]/content", "say \"hi\"\nnow"), &parts));
        assert!(holds(&m("", "now"), &parts));
        let eq: Matcher = serde_json::from_value(json!({"path": "/t", "equals": 0.5})).unwrap();
        assert!(holds(&eq, &json!({"t": 0.5})));
    }

    #[test]
    fn near_tolerates_f32_rounding() {
        // [SRV-51]
        let near = |n: f64| serde_json::from_value(json!({"path": "/t", "near": n})).unwrap();
        let body = json!({"t": 0.5559474f32 as f64});
        assert!(holds(&near(0.5559474303093578), &body));
        assert!(!holds(&near(0.56), &body));
    }

    #[test]
    fn one_failing_condition_prevents_a_match() {
        // [SRV-40]
        let spec: StubSpec = serde_json::from_value(json!({
            "method": "POST", "path": "/m", "headers": {"x-k": "v"}, "query": {"q": "1"}, "cookies": {"id": "1"},
            "bodyContains": ["needle"], "match": [{"path": "/n", "equals": 1}], "respond": {"kind": "raw"}
        }))
        .unwrap();
        let stub = Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).unwrap();
        let ok = || Request {
            method: "POST".into(),
            path: "/m".into(),
            headers: [("x-k".to_string(), "v".to_string()), ("cookie".to_string(), "id=1".to_string())].into(),
            query: Some("q=1".into()),
            body: RequestBody::new("needle", Some(json!({"n": 1}))),
            scope: None,
            stream: None,
        };
        assert_eq!(score(&stub, &ok()), Some(7));
        let breakers: [fn(&mut Request); 7] = [
            |r| r.method = "GET".into(),
            |r| r.path = "/other".into(),
            |r| r.headers.insert("x-k".into(), "w".into()).map(drop).unwrap(),
            |r| r.query = Some("q=2".into()),
            |r| r.headers.insert("cookie".into(), "id=2".into()).map(drop).unwrap(),
            |r| r.body = RequestBody::new("hay", Some(json!({"n": 1}))),
            |r| r.body = RequestBody::new("needle", Some(json!({"n": 2}))),
        ];
        for (i, breaker) in breakers.iter().enumerate() {
            let mut req = ok();
            breaker(&mut req);
            assert_eq!(score(&stub, &req), None, "breaker {i}");
        }
    }

    #[test]
    fn equals_compares_numbers_by_value() {
        // [SRV-49]
        let eq = |want: Value| serde_json::from_value(json!({"path": "/t", "equals": want})).unwrap();
        let body: Value = serde_json::from_str(r#"{"t": 1.0}"#).unwrap();
        assert!(holds(&eq(json!(1)), &body));
        assert!(holds(&eq(serde_json::from_str("1e0").unwrap()), &body));
        assert!(!holds(&eq(json!(2)), &body));
        assert!(holds(&eq(json!(1.0)), &json!({"t": 1})));
    }

    #[test]
    fn equals_or_missing_distinguishes_omission_from_null() {
        let m = serde_json::from_value(json!({"path": "/stream", "equalsOrMissing": false})).unwrap();
        assert!(holds(&m, &json!({})));
        assert!(holds(&m, &json!({"stream": false})));
        assert!(!holds(&m, &json!({"stream": true})));
        assert!(!holds(&m, &json!({"stream": null})));
    }

    #[test]
    fn matcher_targets_select_request_parts() {
        // [SRV-42, SRV-138, SRV-139]
        let compiled = |v: Value| {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": "/p", "match": [v], "respond": {"kind": "raw"}})).unwrap();
            Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).unwrap()
        };
        let req = request(Value::Null);
        let hit = |m: Value| score(&compiled(m), &req).is_some();
        assert!(hit(json!({"path": "text", "equals": ""})));
        assert!(!hit(json!({"path": "text", "equals": "different"})));
        assert!(hit(json!({"path": "header:X-Tenant", "equals": "acme"})));
        assert!(!hit(json!({"path": "header:x-tenant", "equals": "ACME"})));
        assert!(hit(json!({"path": "header:x-tenant", "matches": "ac.*"})));
        assert!(hit(json!({"path": "header:x-tenant", "matches": "(?x) acme # tenant"})));
        assert!(!hit(json!({"path": "header:x-tenant", "matches": "ac"})));
        assert!(!hit(json!({"path": "header:x-tenant", "equals": "other"})));
        assert!(hit(json!({"path": "header:x-absent", "equalsOrMissing": "v"})));
        assert!(!hit(json!({"path": "header:x-absent", "equals": "v"})));
        assert!(hit(json!({"path": "query:page", "equals": "2"})));
        assert!(hit(json!({"path": "query:tag", "equals": "b"})));
        assert!(!hit(json!({"path": "query:tag", "equals": "c"})));
        assert!(hit(json!({"path": "path", "matches": "/[a-z]"})));
        assert!(hit(json!({"path": "method", "equals": "GET"})));
        assert!(hit(json!({"path": "method", "equals": "get"})));
        assert!(hit(json!({"path": "method", "equalsOrMissing": "get"})));
        assert!(!hit(json!({"path": "method", "near": 1})));
        let mut req = req;
        req.headers.insert("cookie".into(), "sid=abc".into());
        assert!(score(&compiled(json!({"path": "cookie:sid", "matches": "a.c"})), &req).is_some());
        assert!(score(&compiled(json!({"path": "cookie:other", "contains": "a"})), &req).is_none());
    }

    #[test]
    fn invalid_matcher_targets_and_patterns_are_rejected() {
        // [SRV-27, SRV-29]
        for matcher in [
            json!({"path": "body", "equals": 1}),
            json!({"path": "body:/field", "equals": 1}),
            json!({"path": "path:", "equals": "/p"}),
            json!({"path": "method:", "equals": "GET"}),
            json!({"path": "method", "matches": "GET)|(?:POST"}),
        ] {
            let spec: StubSpec =
                serde_json::from_value(json!({"path": "/p", "match": [matcher], "respond": {"kind": "raw"}})).unwrap();
            assert!(Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).is_err(), "{matcher}");
        }
    }

    #[test]
    fn header_miss_does_not_reveal_the_expected_value() {
        // [SRV-66]
        let spec: StubSpec = serde_json::from_value(json!({
            "path": "/p", "match": [{"path": "header:x-tenant", "matches": "zz.*"}], "respond": {"kind": "raw"}
        }))
        .unwrap();
        let stub = Stub::compile(spec, None, &Registry::core(), |_, _| Ok(())).unwrap();
        assert_eq!(evaluate(&stub, &request(Value::Null)).failed, ["header 'x-tenant': mismatch"]);
    }

    #[test]
    fn pointers_reach_any_depth_and_alternative_keys() {
        // [SRV-47]
        let body = json!({"a": {"task_type": "x"}, "b": [{"c": {"taskType": "y"}}], "taskType": "z"});
        let found = |path| {
            let mut all: Vec<_> = resolve(path, &body).iter().map(|v| v.as_str().unwrap()).collect();
            all.sort_unstable();
            all
        };
        assert_eq!(found("/**/{taskType,task_type}"), ["x", "y", "z"]);
        assert_eq!(found("/**/taskType"), ["y", "z"]);
        assert_eq!(found("/{a,b}/**/task_type"), ["x"]);
        assert_eq!(found("/**/missing"), Vec::<&str>::new());

        // braces without a comma are a literal key, as in OpenAPI path templates
        let templates = json!({"{id}": "literal", "id": "other"});
        assert_eq!(resolve("/{id}", &templates), [&json!("literal")]);
    }
}
