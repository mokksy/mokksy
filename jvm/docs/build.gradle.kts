import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    base
    kotlin("jvm")
    id("dokka-convention")
    alias(libs.plugins.knit)
}

kotlin {
    jvmToolchain(17)
    coreLibrariesVersion = libs.versions.kotlinStdlib.get()
    compilerOptions {
        jvmTarget = JvmTarget.JVM_17
        languageVersion = KotlinVersion.KOTLIN_2_2
        apiVersion = KotlinVersion.KOTLIN_2_2
    }
}

java {
    toolchain {
        languageVersion = JavaLanguageVersion.of(17)
    }
}

sourceSets {
    test {
        kotlin {
            srcDir("build/generated/knit/test/kotlin")
        }
    }
}

dependencies {
    dokka(project(":a2a-client"))
    dokka(project(":ai-mocks-a2a-models"))
    dokka(project(":mokksy-client"))
    dokka(project(":mokksy-client-kotlin"))
    dokka(project(":mokksy-server"))

    testImplementation(project(":a2a-client"))

    testImplementation(platform(libs.ktor.bom))
    testImplementation(libs.ktor.client.content.negotiation)
    testImplementation(libs.ktor.client.core)
    testImplementation(libs.ktor.client.java)
    testImplementation(libs.ktor.serialization.kotlinx.json)
    testImplementation(libs.ktor.sse)

    testImplementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.core.jvm)

    testImplementation(kotlin("test"))
    testImplementation(libs.kotest.assertions.core)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.assertj.core)

    implementation(libs.anthropic.java)
    implementation(libs.google.genai)
    implementation(libs.openai.java)

    testImplementation(platform(libs.langchain4j.bom))
    testImplementation(libs.langchain4j.anthropic)
    testImplementation(libs.langchain4j.gemini)
    testImplementation(libs.langchain4j.kotlin)
    testImplementation(libs.langchain4j.ollama)
    testImplementation(libs.langchain4j.openai)

    testImplementation(platform(libs.spring.ai.bom))
    testImplementation(platform(libs.spring.bom))
    testImplementation(libs.spring.ai.client.chat)
    testImplementation(libs.spring.ai.gemini)
    testImplementation(libs.spring.ai.ollama)
    testImplementation(libs.spring.ai.openai)

    testImplementation(libs.kotlinLogging)
    testRuntimeOnly(libs.slf4j.simple)
}

tasks.test {
    useJUnitPlatform()
}

// Generated knit sources must exist before test compilation.
tasks.named("compileTestKotlin").configure {
    dependsOn(tasks.named("knit"))
}

// Decouple knit tasks from the standard build lifecycle.
// Run on demand: ./gradlew :docs:knit  or  ./gradlew :docs:knitCheck
// afterEvaluate is required here because the knit plugin wires knitCheck -> check during its own afterEvaluate.
afterEvaluate {
    tasks.named("check").configure {
        setDependsOn(
            dependsOn.filterNot { dep ->
                (dep is TaskProvider<*> && dep.name == "knitCheck") ||
                    (dep is Task && dep.name == "knitCheck") ||
                    (dep is String && dep == "knitCheck")
            },
        )
    }
}

knit {
    val repoDir = project.rootDir.parentFile
    rootDir = repoDir
    files =
        fileTree(repoDir) {
            include("README.md")
            exclude("**/build/**")
        }
    siteRoot = "https://mokksy.dev/"
}

dokka {
    moduleName.set("Mokksy")

    pluginsConfiguration.html {
        homepageLink = "https://mokksy.github.io/mokksy/"
        footerMessage = "Copyright © 2025-2026 Konstantin Pavlov"
    }

    dokkaPublications.html {
        // the Hugo site lives in docs/ at the repository root
        outputDirectory = rootDir.parentFile.resolve("docs/public/apidocs")
    }
}
