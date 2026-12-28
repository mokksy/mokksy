plugins {
    `java-library`
    jacoco
    id("dokka-convention")
    id("publish-convention")
}

description = "Mokksy mock server: native binaries for Linux, macOS and Windows with a Java launcher"

java { toolchain { languageVersion = JavaLanguageVersion.of(17) } }

dependencies {
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.jupiter.params)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

// Kover measures only Kotlin modules
tasks.jacocoTestReport { reports { xml.required = true } }

// The release workflow puts one binary per platform here: binaries/<platform>/mokksy[.exe].
// Local builds may leave it empty; the client then uses the cargo build.
val binaries = layout.projectDirectory.dir("binaries")

tasks.processResources { from(binaries) { into("dev/mokksy/bin") } }

tasks.jar { manifest { attributes("Main-Class" to "dev.mokksy.server.ServerBinary") } }

val checkBinaries = tasks.register("checkBinaries") {
    val required =
        listOf("linux-x86_64", "linux-aarch64", "macos-aarch64")
            .map { binaries.file("$it/mokksy").asFile } +
            listOf("windows-x86_64")
                .map { binaries.file("$it/mokksy.exe").asFile }
    doLast {
        val missing = required.filterNot { it.isFile }
        require(missing.isEmpty()) { "Not publishing mokksy-server without these binaries: $missing" }
    }
}

// Remote repositories only: publishToMavenLocal works without them.
tasks.withType<PublishToMavenRepository>().configureEach { dependsOn(checkBinaries) }
