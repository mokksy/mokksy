//! Request scoping: `/__scope/{id}/...` isolates the stubs and journal of parallel test suites.

pub(crate) const SCOPE_PREFIX: &str = "/__scope/";

/// `/__scope/{id}/v1/x` is a request for `/v1/x` in scope `id`.
pub(crate) fn split_scope(path: &str) -> (Option<&str>, &str) {
    let Some(rest) = path.strip_prefix(SCOPE_PREFIX) else { return (None, path) };
    match rest.find('/') {
        Some(slash) => (Some(&rest[..slash]), &rest[slash..]),
        None => (Some(rest), "/"),
    }
}
