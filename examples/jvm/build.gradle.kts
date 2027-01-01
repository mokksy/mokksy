@file:OptIn(ExperimentalBuildToolsApi::class, ExperimentalKotlinGradlePluginApi::class)

import dev.detekt.gradle.Detekt
import org.jetbrains.kotlin.buildtools.api.ExperimentalBuildToolsApi
import org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi

// Java and Kotlin behind the code blocks of mokksy.dev. Not published.
plugins {
    kotlin("jvm")
}

// The oldest Kotlin the libraries support: compiling and running the examples with it proves they still work there
val oldestKotlin = libs.versions.kotlinStdlib.get()

kotlin {
    jvmToolchain(17)
    compilerVersion = oldestKotlin
    coreLibrariesVersion = oldestKotlin
}

// The compiler loads only plugins of its own version; kotlin-bom does not list them
configurations
    .matching { it.name.startsWith("kotlinCompilerPluginClasspath") }
    .configureEach {
        resolutionStrategy.eachDependency {
            if (requested.group == "org.jetbrains.kotlin") useVersion(oldestKotlin)
        }
    }

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

// Spring AI needs an older openai-java than the OpenAI page shows, so it gets a classpath of its own
val springAiTest: SourceSet = sourceSets.create("springAiTest")

dependencies {
    // Enforced, because the SDKs ask for a newer Kotlin
    val kotlinBom = enforcedPlatform(kotlin("bom", oldestKotlin))
    testImplementation(kotlinBom)
    springAiTest.implementationConfigurationName(kotlinBom)

    testImplementation(project(":mokksy-client"))
    testImplementation(project(":mokksy-client-kotlin"))

    testImplementation(project(":a2a-client"))

    testImplementation(platform(libs.ktor.bom))
    testImplementation(libs.ktor.client.java)
    testImplementation(libs.ktor.server.core)
    testImplementation(libs.ktor.server.test.host)

    // The official SDKs and frameworks of the AI pages
    testImplementation(libs.openai.java)
    testImplementation(libs.anthropic.java)
    testImplementation(libs.google.genai)
    testImplementation(platform(libs.langchain4j.bom))
    testImplementation(libs.langchain4j.openai)
    testImplementation(libs.langchain4j.anthropic)
    testImplementation(libs.langchain4j.gemini)
    testImplementation(libs.langchain4j.ollama)

    testImplementation(libs.junit.jupiter)
    testRuntimeOnly(libs.junit.platform.launcher)
    testImplementation(libs.assertj.core)
    testImplementation(libs.kotest.assertions.core)

    val springAiTestImplementation = springAiTest.implementationConfigurationName
    springAiTestImplementation(project(":mokksy-client"))
    springAiTestImplementation(project(":mokksy-client-kotlin"))
    springAiTestImplementation(platform(libs.spring.ai.bom))
    springAiTestImplementation(libs.spring.ai.client.chat)
    springAiTestImplementation(libs.spring.ai.openai)
    springAiTestImplementation(libs.junit.jupiter)
    springAiTest.runtimeOnlyConfigurationName(libs.junit.platform.launcher)
    springAiTestImplementation(libs.assertj.core)
    springAiTestImplementation(libs.kotest.assertions.core)
}

val springAiTestTask = tasks.register<Test>("springAiTest") {
    description = "Runs the Spring AI examples."
    group = LifecycleBasePlugin.VERIFICATION_GROUP
    testClassesDirs = springAiTest.output.classesDirs
    classpath = springAiTest.runtimeClasspath
}

tasks.check {
    dependsOn(springAiTestTask)
}

tasks.withType<Test>().configureEach {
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
