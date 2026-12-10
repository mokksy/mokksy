import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    kotlin("jvm")
    kotlin("plugin.serialization")
    alias(libs.plugins.kover)
}

// Conformance suite: the original ai-mocks integration tests, run against the Rust mokksy.
// A thin shim (src/test/.../Mock*.kt) maps the legacy Mock* DSL onto the control clients.
kotlin {
    jvmToolchain(17)
    coreLibrariesVersion = libs.versions.kotlinStdlib.get()
    compilerOptions.languageVersion = KotlinVersion.KOTLIN_2_2
    compilerOptions.apiVersion = KotlinVersion.KOTLIN_2_2
    compilerOptions.optIn.add("kotlin.time.ExperimentalTime")
}

dependencies {
    testImplementation(project(":mokksy-client"))
    testImplementation(project(":mokksy-client-kotlin"))
    testImplementation(project(":a2a-client"))
    testImplementation(kotlin("test"))
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.assertj.core)
    testImplementation(libs.assertk)
    testImplementation(libs.awaitility.kotlin)
    testImplementation(libs.finchly)
    testImplementation(libs.junit.jupiter.params)
    testImplementation(libs.kotlinLogging)
    testImplementation(libs.kotlinx.coroutines.reactor)
    testImplementation(libs.openai.java)
    testImplementation(libs.google.genai)
    testImplementation(libs.langchain4j.gemini)
    testImplementation(libs.mokksy)
    testImplementation(libs.kotlinx.schema.json)
    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.datetime)
    testImplementation(libs.ktor.client.java)
    testImplementation(libs.ktor.client.logging)
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.serialization.kotlinx.json)
    testImplementation(libs.langchain4j.ollama)
    testImplementation(libs.spring.ai.ollama)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.anthropic.java)
    testImplementation(libs.langchain4j.anthropic)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.langchain4j.kotlin)
    testImplementation(libs.langchain4j.openai)
    testImplementation(libs.spring.ai.client.chat)
    testImplementation(libs.spring.ai.openai)
    testImplementation(platform(libs.ktor.bom))
    testImplementation(platform(libs.langchain4j.bom))
    testImplementation(platform(libs.spring.ai.bom))
    testImplementation(platform(libs.spring.bom))
    testRuntimeOnly(libs.slf4j.simple)
}

tasks.test {
    useJUnitPlatform()
    testLogging.showStandardStreams = true
    dependsOn(":mokksy-client:cargoBuild")
    inputs.file(providers.environmentVariable("MOKKSY_BIN").orElse(rootDir.resolve("../rust/target/debug/mokksy").path))
}
