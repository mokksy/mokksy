plugins {
    `java-library`
    jacoco
    id("dokka-convention")
    id("publish-convention")
}

description = "Java client for the Mokksy mock server"

java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }

// Builds the Rust server that tests talk to over HTTP.
tasks.register<Exec>("cargoBuild") {
    // MOKKSY_BIN supplies a prebuilt server
    val prebuilt = providers.environmentVariable("MOKKSY_BIN")
    onlyIf { !prebuilt.isPresent }
    workingDir = rootDir.resolve("../rust")
    // An IDE started from the desktop does not get the shell's PATH, so also look where cargo is usually installed.
    val path = System.getenv("PATH").orEmpty()
    val home = System.getProperty("user.home")
    val dirs = path.split(File.pathSeparator) + listOf("$home/.cargo/bin", "/opt/homebrew/bin", "/usr/local/bin")
    val cargo = dirs.map { File(it, "cargo") }.firstOrNull { it.canExecute() }
    // cargo needs rustc from the same directory on PATH
    cargo?.let { environment("PATH", it.parent + File.pathSeparator + path) }
    commandLine(cargo?.path ?: "cargo", "build", "--workspace")
}

dependencies {
    implementation(libs.gson)
    // the Server interface and the native server that start() launches
    api(project(":mokksy-server"))
    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.openai.java)
    testImplementation(libs.anthropic.java)
    testImplementation(libs.google.adk)
    testImplementation(libs.google.genai)
    testImplementation(libs.langchain4j.anthropic)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(platform(libs.langchain4j.bom))
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
    // shows the mokksy request log in the console
    testLogging.showStandardStreams = true
    dependsOn("cargoBuild")
    // re-run tests when the Rust binary changes
    inputs.file(providers.environmentVariable("MOKKSY_BIN").orElse(rootDir.resolve("../rust/target/debug/mokksy").path))
    val remoteUrl = providers.environmentVariable("MOKKSY_URL")
    inputs.property("mokksyUrl", remoteUrl).optional(true)
    if (remoteUrl.isPresent) {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("The remote Mokksy server can change independently") { true }
    }
}

// Kover measures only Kotlin modules
tasks.jacocoTestReport { reports { xml.required = true } }

// The fluent builders are self-describing; keep doclint's other checks (broken tags, bad HTML), drop "missing @param/@return/comment".
tasks.javadoc {
    (options as StandardJavadocDocletOptions).addStringOption("Xdoclint:all,-missing", "-quiet")
}
