//! Generates the admin API types and client from `openapi.yaml`; the spec is the contract.
fn main() {
    println!("cargo:rerun-if-changed=openapi.yaml");
    let spec: openapiv3::OpenAPI =
        serde_saphyr::from_str(&std::fs::read_to_string("openapi.yaml").unwrap()).expect("openapi.yaml");
    let generator =
        progenitor::Generator::build(&progenitor::GenerationSettings::default(), &spec).expect("generate admin API");
    let tokens = generator.generate_sdk().into_stream();
    let file = syn::parse2(tokens).expect("generated code parses");
    let out = std::path::Path::new(&std::env::var("OUT_DIR").unwrap()).join("admin.rs");
    // The generator serializes scalar fields that equal their `default:`; clients must omit them.
    let skip = "skip_serializing_if = \"crate::is_default\"";
    let mut code = prettyplease::unparse(&file);
    for (pattern, expected, replacement) in [
        (
            "#[serde(rename = \"chunkDelayMs\", default)]",
            1,
            format!("#[serde(rename = \"chunkDelayMs\", default, {skip})]"),
        ),
        ("#[serde(rename = \"delayMs\", default)]", 2, format!("#[serde(rename = \"delayMs\", default, {skip})]")),
        ("#[serde(rename = \"pathIsRegex\", default)]", 1, format!("#[serde(rename = \"pathIsRegex\", default, {skip})]")),
        ("#[serde(default)]\n        pub once:", 1, format!("#[serde(default, {skip})]\n        pub once:")),
        ("#[serde(default)]\n        pub priority:", 1, format!("#[serde(default, {skip})]\n        pub priority:")),
        (
            "#[serde(default = \"defaults::matcher_epsilon\")]\n        pub epsilon:",
            1,
            "#[serde(default = \"defaults::matcher_epsilon\", skip_serializing_if = \"crate::is_default_epsilon\")]\n        pub epsilon:".to_string(),
        ),
    ] {
        let n = code.matches(pattern).count();
        assert_eq!(n, expected, "build.rs post-processing: expected {expected} of {pattern:?} in the generated code, found {n}");
        code = code.replace(pattern, &replacement);
    }
    std::fs::write(out, code).unwrap();
}
