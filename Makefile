# the Gradle build lives in jvm/
GRADLE = ./jvm/gradlew -p jvm

# Clients test against this server. A MOKKSY_BIN passed in (CI) is used as is; otherwise cargo builds it.
MOKKSY_BIN ?= $(CURDIR)/rust/target/debug/mokksy
SERVER_DEP := $(if $(filter environment command,$(firstword $(origin MOKKSY_BIN))),,rust-build)
# recipes change directory, so a relative path is made absolute; a bare name stays a PATH lookup
SERVER_BIN = $(if $(findstring /,$(MOKKSY_BIN)),$(abspath $(MOKKSY_BIN)),$(MOKKSY_BIN))
# extra Gradle arguments, e.g. a private Maven local repository on CI
GRADLE_ARGS ?=

.PHONY: build
build:
	$(GRADLE) checkKotlinAbi build && \
	$(GRADLE) koverHtmlReport koverVerify publishToMavenLocal

.PHONY: clean
clean:
	@echo "🧽 Cleaning..."
	@$(GRADLE) clean
	@cd rust && cargo clean

.PHONY: apidump
apidump:
	@echo "🪏 API dump..."
	@$(GRADLE) updateKotlinAbi

.PHONY: test
test:
	$(GRADLE) check koverXmlReport koverVerify koverLog

.PHONY: apidocs
apidocs:
	rm -rf docs/public/apidocs && \
	$(GRADLE) :docs:dokkaGenerate && \
	mkdir -p docs/public/apidocs/api && \
	cp rust/crates/mokksy-client/openapi.yaml docs/public/apidocs/api/mokksy.oas3.yaml

.PHONY: lint
lint:
	@$(GRADLE) spotlessCheck detekt

# Formats the Java and Kotlin files that differ from origin/main
.PHONY: format
format:
	@$(GRADLE) spotlessApply

# --- Rust server (rust/) -------------------------------------------------

.PHONY: rust-build
rust-build:
	@echo "🦀 Building Rust server..."
	@cd rust && cargo build --workspace

# Run by hand; compare with another server binary: make bench BASELINE=/path/to/mokksy
.PHONY: bench
bench:
	@cd rust && cargo build --release -p mokksy
	@python3 scripts/bench.py rust/target/release/mokksy $(BASELINE)

.PHONY: rust-fmt
rust-fmt:
	@cd rust && cargo fmt --all

.PHONY: py-models
py-models:
	@cd python && uv run --group generate python scripts/generate_models.py

.PHONY: py-models-check
py-models-check:
	@cd python && uv run python scripts/generate_models.py --check

.PHONY: py-test
py-test: $(SERVER_DEP)
	@cd python && MOKKSY_BIN="$(SERVER_BIN)" uv run --group examples pytest tests examples -q -n 2 --cov --cov-report=term --cov-report=xml

# builds the wheel with maturin and checks it in a fresh venv; needs network and cargo
.PHONY: py-package-test
py-package-test:
	@cd python && MOKKSY_PACKAGE_TEST=1 uv run pytest tests/test_package.py -q

# Build native packages and exercise clean Python and npm consumer installs.
.PHONY: package-smoke
package-smoke:
	@python3 scripts/package-smoke.py

.PHONY: macos-release
macos-release:
	@bash scripts/macos-release.sh $(if $(UPLOAD),upload,build)

# Build the npm package with all four server binaries; PUBLISH=1 also publishes it (asks for NPM_TOKEN).
.PHONY: npm-release
npm-release:
	@bash scripts/npm-release.sh $(if $(PUBLISH),publish,build)

.PHONY: py-lint
py-lint:
	@cd python && uv run ruff check . && uv run ruff format --check .

.PHONY: py-format
py-format:
	@cd python && uv run ruff format . && uv run ruff check --fix .

.PHONY: py-typecheck
py-typecheck:
	@cd python && uv run --group examples pyright

.PHONY: rust-lint
rust-lint:
	@cd rust && cargo fmt --all --check && cargo clippy --workspace --all-targets -- -D warnings

.PHONY: rust-test
rust-test:
	@cd rust && cargo test --workspace

# --- Clients, run against the real Rust binary --------------------------------

.PHONY: ts-test
ts-test: $(SERVER_DEP)
	@cd typescript && npm ci --no-audit --no-fund && MOKKSY_BIN="$(SERVER_BIN)" npm test

# Packs the TypeScript package and tests it from a clean install
.PHONY: ts-package-test
ts-package-test:
	@cd typescript && npm run test:package -w mokksy

# The full JVM build with tests, against MOKKSY_BIN
.PHONY: jvm-build
jvm-build: $(SERVER_DEP)
	MOKKSY_BIN="$(SERVER_BIN)" $(GRADLE) $(GRADLE_ARGS) clean checkKotlinAbi build publishToMavenLocal koverXmlReport koverLog

# Runs the mokksy-server jar outside the repository, so the binary packed in the jar is used
.PHONY: jar-smoke
jar-smoke:
	@jar=$$(ls $(CURDIR)/jvm/mokksy-server/build/libs/*.jar | grep -vE -- '-(sources|javadoc)\.jar') && \
		cd "$${TMPDIR:-/tmp}" && env -u MOKKSY_BIN java -jar "$$jar" --version

.PHONY: jvm-it
jvm-it:
	@$(GRADLE) :mokksy-client:test :mokksy-client-kotlin:allTests :conformance:test

# The code behind the mokksy.dev documentation, see examples/README.md
.PHONY: examples-test
examples-test: $(SERVER_DEP)
	MOKKSY_BIN="$(SERVER_BIN)" $(GRADLE) $(GRADLE_ARGS) :examples:test :examples:springAiTest
	@cd examples/python && MOKKSY_BIN="$(SERVER_BIN)" uv run pyright && MOKKSY_BIN="$(SERVER_BIN)" uv run pytest -q
	@cd examples/typescript && npm install --no-audit --no-fund && MOKKSY_BIN="$(SERVER_BIN)" npm test

# Everything that talks to the Rust server over HTTP: Java, Kotlin, TypeScript and Python clients
.PHONY: integration-test
integration-test: rust-build jvm-it ts-test py-test examples-test

# needs: rustup component add llvm-tools-preview && cargo install cargo-llvm-cov --locked
.PHONY: rust-coverage
rust-coverage:
	@cd rust && cargo llvm-cov --workspace --lcov --output-path target/lcov.info && cargo llvm-cov report

# needs: cargo install cargo-deny --locked
.PHONY: rust-deny
rust-deny:
	@cd rust && cargo deny check

# Installs the cargo plugins that rust-coverage and rust-deny need
.PHONY: rust-tools
rust-tools:
	rustup component add llvm-tools-preview
	cargo install cargo-deny cargo-llvm-cov --locked

# Fails fast, before the long Gradle build, if a cargo plugin is missing
.PHONY: rust-tools-check
rust-tools-check:
	@for t in cargo-deny cargo-llvm-cov; do \
		command -v $$t >/dev/null || { echo "$$t not found; run: make rust-tools"; exit 1; }; \
	done

.PHONY: rust-verify
rust-verify: rust-lint rust-test

# --- Dependency upgrades --------------------------------------------------

.PHONY: rust-upgrade
rust-upgrade:
	@echo "🦀 Upgrading Rust dependencies..."
	@command -v cargo-upgrade >/dev/null || { echo "cargo-upgrade not found; install it with: cargo install cargo-edit --locked"; exit 1; }
	@cd rust && cargo upgrade --incompatible
	@cd rust && cargo update

# package.json versions are pinned, so npm-check-updates rewrites them before the lockfile is refreshed
.PHONY: ts-upgrade
ts-upgrade:
	@echo "🟦 Upgrading TypeScript dependencies..."
	@cd typescript && npx --yes npm-check-updates --workspaces --root -u && npm install --no-audit --no-fund

.PHONY: py-upgrade
py-upgrade:
	@echo "🐍 Upgrading Python dependencies..."
	@cd python && uv lock --upgrade
	@$(MAKE) py-models

# Upgrades Rust, TypeScript and Python dependencies (JVM is left to Renovate); review the diff and run `make all` afterwards
.PHONY: upgrade
upgrade: rust-upgrade ts-upgrade py-upgrade

.PHONY: all
all: clean format lint rust-fmt py-format ci py-package-test apidocs

# Same checks as the jobs in .github/workflows/build.yml, except the jar smoke test (binaries/ is empty locally).
# All clients get a release binary and no debug one exists, as on a fresh runner.
# needs: cargo-llvm-cov, cargo-deny (`make rust-tools`), uv
.PHONY: ci
ci: rust-tools-check
	@cd rust && cargo build --release --locked -p mokksy
	@rm -f rust/target/debug/mokksy
	@$(MAKE) MOKKSY_BIN=$(CURDIR)/rust/target/release/mokksy jvm-build rust-lint rust-deny rust-coverage \
		ts-test ts-package-test py-lint py-test py-typecheck py-models-check

.PHONY: pom
pom:
	@$(GRADLE) generatePomFileForKotlinMultiplatformPublication

.PHONY: publish
publish:
	rm -rf ~/.m2/repository/me/kpavlov/aimocks  ~/.m2/repository/me/kpavlov/mokksy
	$(GRADLE) --rerun-tasks clean build check sourcesJar publishToMavenLocal
	echo "Publishing 📢"
	## https://vanniktech.github.io/gradle-maven-publish-plugin/central/#configuring-maven-central
	# ./jvm/gradlew -p jvm publishToMavenCentral \
	# -PmavenCentralUsername="$SONATYPE_USERNAME" \
  # -PmavenCentralPassword="$SONATYPE_PASSWORD"
