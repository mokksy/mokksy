# Documentation examples

The code behind the code blocks of [mokksy.dev](https://mokksy.dev/). The pages live in the
[`mokksy.dev`](https://github.com/mokksy/mokksy.dev) repository, which copies named regions from these files with
[snips](https://crates.io/crates/snips). Renaming a file, or a `snips-start` region, breaks the site build.
After changing an example, run `make docs-sync` in `mokksy.dev`.

| Folder        | What                                                          |
|---------------|---------------------------------------------------------------|
| `jvm/`        | Java and Kotlin, the Gradle module `:examples` of `jvm/`; Spring AI has its own source set |
| `python/`     | pytest examples against `python/src`                          |
| `typescript/` | `node --test` examples against `typescript/mokksy`; `scripts/` holds whole programs. |
| `config/`     | YAML stub files, loaded by a Python test                      |

Run them all with `make examples-test`. Snippet bodies are not indented: the pages show them verbatim.

SDK conformance tests are separate, in `python/examples` and `typescript/examples`.
