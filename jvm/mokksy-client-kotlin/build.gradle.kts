import org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeTest

plugins {
    id("kotlin-convention")
    id("dokka-convention")
    id("publish-convention")
    alias(libs.plugins.kover)
    kotlin("plugin.serialization")
}

description = "Kotlin Multiplatform client and DSL for the Mokksy mock server"

kotlin {
    macosArm64()

    sourceSets {
        commonMain {
            dependencies {
                // A2A DSL serializes the 1.0.0 models; the Rust server itself is version-agnostic
                api(project(":a2a-models"))
                api(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.serialization.json)
                implementation(project.dependencies.platform(libs.ktor.bom))
                implementation(libs.ktor.client.core)
            }
        }
        commonTest {
            dependencies {
                implementation(kotlin("test"))
                implementation(libs.kotest.assertions.core)
                implementation(libs.kotlinx.coroutines.test)
            }
        }
        jvmMain {
            dependencies {
                // launches a local server for MokksyServer.start()
                api(project(":mokksy-server"))
                implementation(libs.ktor.client.java)
            }
        }
        jvmTest {
            dependencies {
                implementation(libs.openai.java)
                implementation(libs.anthropic.java)
                implementation(project(":a2a-client"))
                implementation(libs.google.genai)
                implementation(libs.kotlinLogging)
                implementation(libs.junit.jupiter.params)
                implementation(libs.kotest.assertions.json)
                implementation(libs.awaitility.kotlin)
                implementation(libs.kotlinx.coroutines.reactor)
                implementation(libs.langchain4j.kotlin)
                implementation(libs.langchain4j.openai)
                implementation(libs.langchain4j.ollama)
                implementation(libs.langchain4j.gemini)
                implementation(libs.langchain4j.anthropic)
                implementation(libs.spring.ai.client.chat)
                implementation(libs.spring.ai.openai)
                implementation(libs.spring.ai.ollama)
                implementation(project.dependencies.platform(libs.langchain4j.bom))
                implementation(project.dependencies.platform(libs.spring.ai.bom))
                implementation(project.dependencies.platform(libs.spring.bom))
                runtimeOnly(libs.slf4j.simple)
            }
        }
        macosMain {
            dependencies {
                implementation(libs.ktor.client.darwin)
            }
        }
    }
}

val testServerUrl = providers.environmentVariable("MOKKSY_URL")

tasks.named<Test>("jvmTest") {
    dependsOn(":mokksy-client:cargoBuild")
    // re-run tests when the Rust binary changes
    inputs.file(providers.environmentVariable("MOKKSY_BIN").orElse(rootDir.resolve("../rust/target/debug/mokksy").path))
    inputs.property("mokksyUrl", testServerUrl).optional(true)
    if (testServerUrl.isPresent) {
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("The remote Mokksy server can change independently") { true }
    }
}

// Native tests cannot launch a process, so the build runs a server for them.
abstract class MokksyTestServer : BuildService<MokksyTestServer.Params>, AutoCloseable {
    interface Params : BuildServiceParameters {
        val binary: RegularFileProperty
    }

    private var process: Process? = null

    val url: String by lazy {
        val started =
            ProcessBuilder(parameters.binary.get().asFile.path, "--port", "0", "--exit-on-stdin-eof")
                .redirectError(ProcessBuilder.Redirect.INHERIT)
                .start()
        process = started
        started.inputStream.bufferedReader().readLine().removePrefix("MOKKSY_LISTENING ")
    }

    override fun close() {
        process?.destroy()
    }
}

val nativeTestBinary =
    providers.environmentVariable("MOKKSY_BIN").map(::File).orElse(rootDir.resolve("../rust/target/debug/mokksy"))

val mokksyTestServer =
    gradle.sharedServices.registerIfAbsent("mokksyTestServer", MokksyTestServer::class) {
        parameters.binary.fileProvider(nativeTestBinary)
    }

tasks.withType<KotlinNativeTest>().configureEach {
    // [CLIENT-12, CLIENT-13]
    if (testServerUrl.isPresent) {
        val url = testServerUrl.get()
        inputs.property("mokksyUrl", url)
        // The server can change independently of the Gradle inputs.
        outputs.upToDateWhen { false }
        outputs.doNotCacheIf("The remote Mokksy server can change independently") { true }
        environment("MOKKSY_URL", url)
    } else {
        dependsOn(":mokksy-client:cargoBuild")
        inputs.file(nativeTestBinary)
        usesService(mokksyTestServer)
        val server = mokksyTestServer
        doFirst { (this as KotlinNativeTest).environment("MOKKSY_URL", server.get().url) }
    }
}

// published as dev.mokksy:mokksy-kotlin
mavenPublishing { coordinates(artifactId = "mokksy-kotlin") }
