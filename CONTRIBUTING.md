Thank you for investing your time and effort in contributing to my project, I appreciate it a lot! 🤗

# General Guidelines

- **Open an Issue**: If you want to contribute a bug fix or a new feature that isn't listed in the [issues](https://github.com/kpavlov/awesome-kotlin-maven-template/issues) yet, please open a new issue for it. We will prioritize it shortly.
- **Follow Best Practices**: Adhere to [Google's Best Practices for Java Libraries](https://jlbp.dev/) and [Google Engineering Practices](https://google.github.io/eng-practices/).
- **Java Compatibility**: Ensure the code is compatible with Java 17.
- **Dependency Management**: Avoid adding new dependencies wherever possible (new dependencies with test scope are OK).
- Adhere to [S.O.L.I.D. Principles](https://en.wikipedia.org/wiki/SOLID) principles in your code.
- **Testing**: Write unit and/or integration tests for your code. This is critical: no tests, no review! Tests should be designed in a way to run in parallel.
- **Run All Tests**: Make sure you run all tests on all modules with `make build`.
- **Maintain Backward Compatibility**: Avoid making breaking changes. Always keep backward compatibility in mind. For example, instead of removing fields/methods/etc, mark them `@Deprecated` and make sure they still work as before.
- **Naming Conventions**: Follow existing naming conventions.
- **Documentation**: Add KDoc where necessary, but the code should be self-documenting.
- **Code Style**: Follow the official Kotlin code style. Use `make format` for automatic code formatting.
- **Discuss Large Features**: Large features should be discussed with maintainers before implementation.
- **Thread Safety**: Ensure that the code you write is thread-safe.

## Using the Makefile

The [`Makefile`](Makefile) includes several helpful targets to make your development process more efficient:

- **`build`**:
  - Runs all tests, verifies the project, and generates site documentation.

- **`apidocs`**:
  - Generates API documentation using Dokka and places it in `docs/public/apidocs`.

- **`lint`**:
  - Prepares the environment and checks code style using `ktlint` and Maven `spotless:check`.

- **`format`**:
  - Formats the code using `ktlint --format` and applies `spotless` and OpenRewrite best practices.

- **`prepare`**:
  - Installs `ktlint` via Homebrew if not already installed.

- **`all`**:
  - Executes `format`, `lint`, and `build` sequentially.

## Releases

The tag is `v<version>` (for example `v1.0.0` or `v1.0.0-alpha.1`), where `<version>` is the one in `rust/Cargo.toml`.
Set it in these files and merge to `main`:

- `rust/Cargo.toml` (then `cargo build` to update `Cargo.lock`); the Python wheel takes this version
- `typescript/mokksy/package.json` (then `npm install` in `typescript/`)

`jvm/gradle.properties` stays `1.0.0-SNAPSHOT`: the Maven artifacts get the version from the release tag, without the `v`.

Create the prerelease yourself. Publishing it starts `publish.yml` to upload the JVM artifacts to Maven Central for review.
Check the deployment's validation in the Central Portal and publish it there yourself.
Then build the server archives:

```sh
git tag v1.0.0
git push origin v1.0.0
gh release create v1.0.0 --prerelease --generate-notes --title 1.0.0 --verify-tag
gh workflow run prerelease.yml --ref v1.0.0
```

When it succeeds, update the Homebrew formula. The workflow commits `Formula/mokksy.rb` to the default branch.

```sh
gh workflow run tap.yml -f tag=v1.0.0
```

If `publish.yml` fails, rerun it with `gh workflow run publish.yml --ref v1.0.0 -f dry-run=false`. For a stable release, promote the
prerelease when the formula is updated:

```sh
gh release edit v1.0.0 --prerelease=false --latest
```

To try the build without releasing anything, run `gh workflow run binaries.yml --ref <branch>`. It builds only
linux-x86_64 unless you add platforms, e.g. `-f linux-aarch64=true -f windows=true -f macos=true`.
`gh workflow run publish.yml --ref <branch or tag>` is a dry run of the Maven release: it builds the jars with all
four server binaries and publishes them to Maven Local only. Pull requests build and test only linux-x86_64; the release workflows build server binaries for every platform.
`python-wheels.yml` takes the same flags, but no release workflow runs it: dispatch it with the flags for the other
wheels, e.g. `gh workflow run python-wheels.yml --ref v1.0.0 -f linux-aarch64=true -f windows=true -f macos=true`.
`npm-package.yml` builds an npm tarball without publishing it; select all three optional platforms for a complete package.

Run `make package-smoke` to build the host Python wheel and npm package, install them in temporary projects, and test their bundled servers. It needs Rust, uv, Python 3.13, Node, and the TypeScript workspace dependencies (`npm ci` in `typescript/`).

## Contribution terms

Mokksy is source-available under the [Elastic License 2.0](LICENSE), and contributions need broader rights than that
license gives. By submitting a change, patch, or pull request to the licensor (Konstantin Pavlov, IT Staff OÜ), you:

1. confirm that the contribution is your own work, or that you otherwise have the right to submit it under these
   terms, and that your employer, if it has rights to your work, has allowed it;
2. grant the licensor a perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable license to use,
   reproduce, change, publicly display, distribute, and sublicense your contribution under any terms, including
   commercial ones;
3. grant the licensor and its licensees a perpetual, worldwide, non-exclusive, no-charge, royalty-free, irrevocable
   patent license for any patent claims you can license that your contribution, alone or combined with the software,
   would infringe.
