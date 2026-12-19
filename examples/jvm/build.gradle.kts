import dev.detekt.gradle.Detekt

// Java and Kotlin behind the code blocks of mokksy.dev. Not published.
plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

dependencies {
    testImplementation(project(":mokksy-client"))
    testImplementation(project(":mokksy-client-kotlin"))

    testImplementation(platform(libs.ktor.bom))
    testImplementation(libs.ktor.client.java)
    testImplementation(libs.ktor.server.core)
    testImplementation(libs.ktor.server.test.host)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.kotest.assertions.core)
}

tasks.test {
    useJUnitPlatform()
    // The clients find rust/target from the working directory upwards
    dependsOn(":mokksy-client:cargoBuild")
    inputs.file(providers.environmentVariable("MOKKSY_BIN").orElse(rootDir.resolve("../rust/target/debug/mokksy").path))
    val remoteUrl = providers.environmentVariable("MOKKSY_URL")
    inputs.property("mokksyUrl", remoteUrl).optional(true)
    if (remoteUrl.isPresent) {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("The remote Mokksy server can change independently") { true }
    }
}

// Snippet bodies are deliberately unindented: the docs show them verbatim
tasks.withType<Detekt>().configureEach {
    enabled = false
}
