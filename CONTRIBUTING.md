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

The tag is the version from `rust/Cargo.toml` (for example `1.0.0` or `1.0.0-alpha.1`).
Set it in these files and merge to `main`:

- `rust/Cargo.toml` (then `cargo build` to update `Cargo.lock`); the Python wheel takes this version
- `typescript/mokksy/package.json` (then `npm install` in `typescript/`)

`jvm/gradle.properties` stays `1.0.0-SNAPSHOT`: the Maven artifacts get the version from the release tag.

Build the macOS ARM64 archive and Python wheel locally on Apple Silicon. The upload checks that the current commit
is the release tag and tracked files are clean. Create a draft release first; nothing below publishes it or a package.
Replace the example version in every command for later releases.

```sh
git tag 1.0.0-alpha.1
git push origin 1.0.0-alpha.1
gh release create 1.0.0-alpha.1 --draft --prerelease --generate-notes --title 1.0.0-alpha.1 --verify-tag
make macos-release UPLOAD=1
gh workflow run prerelease.yml --ref 1.0.0-alpha.1
gh workflow run publish.yml --ref 1.0.0-alpha.1 -f dry-run=true
gh workflow run python-wheels.yml --ref 1.0.0-alpha.1 -f linux-aarch64=true -f windows=true
gh workflow run npm-package.yml --ref 1.0.0-alpha.1 -f linux-aarch64=true -f windows=true -f release-tag=1.0.0-alpha.1
```

Wait for all workflows and inspect the artifacts. The prerelease workflow uploads Linux and Windows archives to the
draft. The Maven and npm workflows verify the checksum and include the locally uploaded macOS archive; the Maven dry
run publishes to Maven Local only. The Python workflow builds Linux and Windows wheels; the macOS wheel is in the draft.
The optional macOS runner remains available for manual builds, but is not needed for this release process.

Download the packages using the workflow run IDs and inspect them before publishing. The Python wheel version for
`1.0.0-alpha.1` is `1.0.0a1`.

```sh
gh run download <python-run-id> -p 'wheel-*' -D dist/python
gh release download 1.0.0-alpha.1 -p 'mokksy-*-macosx_*_arm64.whl' -D dist/python/macos
gh run download <npm-run-id> -n npm-package -D dist/npm
python -m twine check dist/python/*/*.whl
tar -tzf dist/npm/*.tgz
```

Publish the verified Python artifacts yourself. The npm package publishes from CI: run `npm-package.yml` with
`-f publish=true` (and `-f npm-tag=alpha`), then approve the `npm` environment. The first release of a new npm package
must be published by hand, because trusted publishing can only be configured once the package exists. The `alpha` tag
keeps a prerelease from becoming the default `latest` version. PyPI users can install it with `pip install --pre mokksy` or an explicit version.

```sh
python -m twine upload dist/python/*/*.whl
npm publish dist/npm/*.tgz --tag alpha --access public   # first release only
```

Publish the GitHub draft as a prerelease yourself. This starts `publish.yml` to upload the JVM artifacts to Maven Central
for review. Check the deployment in the Central Portal and publish it there yourself. If needed, rerun it with
`gh workflow run publish.yml --ref 1.0.0-alpha.1 -f dry-run=false`.

After publishing the prerelease, `gh workflow run tap.yml -f tag=1.0.0-alpha.1` updates the Homebrew formula and
commits it to the default branch. For a stable release, promote the prerelease after the formula is updated with
`gh release edit <version> --prerelease=false --latest`.

To test the local macOS build without uploading, run `make macos-release`. To try Linux builds without a release, run
`gh workflow run binaries.yml --ref <branch>`; add `-f linux-aarch64=true -f windows=true` for the other CI platforms.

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
