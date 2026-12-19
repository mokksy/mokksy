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
        languageVersion = KotlinVersion.KOTLIN_2_3
        apiVersion = KotlinVersion.KOTLIN_2_3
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
    dokka(project(":a2a-models"))
    dokka(project(":mokksy-client"))
    dokka(project(":mokksy-client-kotlin"))
    dokka(project(":mokksy-server"))

    testImplementation(kotlin("test"))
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
