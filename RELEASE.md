# Releasing

For maintainers: this needs write access to the repository and the publishing credentials.

## Credentials

- Maven Central: the `MAVEN_CENTRAL_USERNAME`, `MAVEN_CENTRAL_PASSWORD`, `GPG_PRIVATE_KEY` and `GPG_PASSPHRASE` secrets.
- npm: no secret. `@mokksy/mokksy` trusts `npm-package.yml` in the `npm` environment (Trusted Publishing).
- The `npm` environment should have required reviewers. Without them `publish=true` publishes with no approval step.
- PyPI: no secret. The `mokksy` project trusts `pypi.yml` in the `pypi` environment (Trusted Publishing). The `pypi` environment should have required reviewers, like `npm`.
- Docker Hub: the `DOCKERHUB_USERNAME` and `DOCKERHUB_TOKEN` (an access token with read and write scope) organization secrets. `dockerhub.yml` runs in the `dockerhub` environment; without required reviewers there, publishing a release pushes the image with no approval step.
- Homebrew: the `TAP_DEPLOY_KEY` secret, the private half of a deploy key with write access. The `main` ruleset must list deploy keys as a bypass actor.

## Steps

The tag is the version from `rust/Cargo.toml` (for example `1.0.0` or `1.0.0-alpha.1`).
Set it in these files and merge to `main`:

- `rust/Cargo.toml` (then `cargo build` to update `Cargo.lock`); the Python wheel takes this version
- `typescript/mokksy/package.json` (then `npm install` in `typescript/`)

`jvm/gradle.properties` stays `1.0.0-SNAPSHOT`: the Maven artifacts get the version from the release tag.

GitHub Actions builds every release artifact, macOS included. Create a draft release first; nothing below publishes it
or a package. Replace the example version in every command for later releases.

```sh
git tag 1.0.0-alpha.1
git push origin 1.0.0-alpha.1
gh release create 1.0.0-alpha.1 --draft --prerelease --generate-notes --title 1.0.0-alpha.1 --verify-tag
gh workflow run prerelease.yml --ref 1.0.0-alpha.1
```

The prerelease workflow builds the server archives and Python wheels for all four platforms in one macOS job, runs
the Linux and Windows outputs on their own runners, and uploads everything to the draft. When it has finished, run the
other two. Both verify the checksums of the draft's archives and pack those binaries; the Maven dry run publishes to
Maven Local only.

```sh
gh workflow run publish.yml --ref 1.0.0-alpha.1 -f dry-run=true
gh workflow run npm-package.yml --ref 1.0.0-alpha.1
```

Wait for all workflows and inspect the artifacts. GitHub's macOS runners can queue for a long time; rerun the workflow
if the build job is cancelled while waiting.

Download the packages and inspect them before publishing. The Python wheel version for
`1.0.0-alpha.1` is `1.0.0a1`.

```sh
gh release download 1.0.0-alpha.1 -p '*.whl' -D dist/python
gh run download <npm-run-id> -n npm-package -D dist/npm
python -m twine check dist/python/*.whl
tar -tzf dist/npm/*.tgz
```

Publish the Python wheels with `pypi.yml`; without `-f publish=true` it only downloads and checks them. The npm package publishes from CI: run
`npm-package.yml` with `-f publish=true` (and `-f npm-tag=latest`), then approve the `npm` environment if it asks. Until the first stable release, prereleases
take the `latest` tag so that a plain `npm install` gets them. After it, publish them with `-f npm-tag=alpha`. PyPI has
no such tag: `pip install mokksy` picks a prerelease only while no stable version exists.

```sh
gh workflow run pypi.yml --ref 1.0.0-alpha.1 -f publish=true
gh workflow run npm-package.yml --ref 1.0.0-alpha.1 -f publish=true -f npm-tag=latest
```

To publish npm from your machine instead, run `make npm-release PUBLISH=1`. It cross-builds the server (Apple Silicon,
with rustup, uv and Node), tests the package, and asks for `NPM_TOKEN` if the variable is not set. Without
`PUBLISH=1` it only builds the package into `dist/npm-release/`.

Publish the GitHub draft as a prerelease yourself. This starts `publish.yml` to upload the JVM artifacts to Maven Central
for review. Check the deployment in the Central Portal and publish it there yourself. If needed, rerun it with
`gh workflow run publish.yml --ref 1.0.0-alpha.1 -f dry-run=false`.

Publishing the prerelease also starts `dockerhub.yml`, which packs the Linux archives into `mokksy/mokksy:<version>` on
Docker Hub. Promoting it to stable publishes it again, with the `latest` tag if it is GitHub's latest release. To
publish an existing release by hand, run `gh workflow run dockerhub.yml -f tag=1.0.0-alpha.1`; add `-f latest=true` to
move `latest` to it. Runs go one at a time, so approve or cancel a waiting run to let the next one start.

After publishing the prerelease, `gh workflow run tap.yml -f tag=1.0.0-alpha.1` updates the Homebrew formula and
commits it to the default branch. For a stable release, promote the prerelease after the formula is updated with
`gh release edit <version> --prerelease=false --latest`.

To test the local macOS build without uploading, run `make macos-release`. To try Linux builds without a release, run
`gh workflow run binaries.yml --ref <branch>`. To cross-build other targets, add `-f wheels=true` (maturin brings the
cross linkers) and `-f platforms='...'`; `macos-aarch64` also needs `-f runner=macos-latest`.
