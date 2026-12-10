//! Generates the admin API types and client from `openapi.yaml`; the spec is the contract.
fn main() {
    println!("cargo:rerun-if-changed=openapi.yaml");
    let spec: openapiv3::OpenAPI =
        serde_yaml::from_str(&std::fs::read_to_string("openapi.yaml").unwrap()).expect("openapi.yaml");
    let mut generator = progenitor::Generator::default();
    let tokens = generator.generate_tokens(&spec).expect("generate admin API");
    let file = syn::parse2(tokens).expect("generated code parses");
    let out = std::path::Path::new(&std::env::var("OUT_DIR").unwrap()).join("admin.rs");
    std::fs::write(out, prettyplease::unparse(&file)).unwrap();
}
