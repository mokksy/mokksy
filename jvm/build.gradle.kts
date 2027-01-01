import dev.detekt.gradle.extensions.FailOnSeverity
import java.lang.module.ModuleDescriptor.Version

buildscript {
    val freemarkerFix by extra("2.3.35")

    // Kover's report library brings a vulnerable FreeMarker; the pins below do not reach the plugin classpath
    dependencies.constraints {
        classpath("org.freemarker:freemarker:$freemarkerFix")
    }
}

plugins {
    base
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
    alias(libs.plugins.openrewrite)
    alias(libs.plugins.spotless)
    alias(libs.plugins.kotlin.serialization) apply false
    id("dokka-convention")
    signing
}

allprojects {
    repositories {
        mavenCentral()
        mavenLocal()
    }

    // Minimum versions of transitive dependencies that fix published advisories; newer ones are kept.
    // Remove a minimum once the library that pulls it in has caught up.
    configurations.configureEach {
        resolutionStrategy {
            // org.lz4 has no fix; the maintained fork is a drop-in replacement
            dependencySubstitution {
                substitute(module("org.lz4:lz4-java")).using(module("at.yawk.lz4:lz4-java:1.17.1"))
            }
            eachDependency {
                val pinned =
                    when {
                        requested.group == "org.bouncycastle" && requested.name.endsWith("-jdk18on") -> "1.87"
                        requested.group == "org.springframework" -> "7.0.11"
                        requested.group == "io.netty" && requested.name.startsWith("netty-") &&
                            !requested.name.startsWith("netty-tcnative") -> "4.2.22.Final"
                        requested.group == "io.projectreactor" && requested.name == "reactor-core" -> "3.8.7"
                        requested.group == "com.fasterxml.jackson.core" &&
                            requested.name in setOf("jackson-core", "jackson-databind") -> "2.23.1"
                        requested.group == "tools.jackson.core" &&
                            requested.name in setOf("jackson-core", "jackson-databind") -> "3.3.1"
                        requested.group == "org.freemarker" && requested.name == "freemarker" -> rootProject.extra["freemarkerFix"] as String
                        requested.group == "org.jsoup" && requested.name == "jsoup" -> "1.24.1"
                        requested.group == "com.google.guava" && requested.name == "guava" -> "33.8.0-jre"
                        requested.group == "org.apache.httpcomponents.client5" && requested.name == "httpclient5" -> "5.6.6"
                        requested.group == "org.apache.httpcomponents.core5" &&
                            requested.name in setOf("httpcore5", "httpcore5-h2") -> "5.4.4"
                        requested.group == "org.json" && requested.name == "json" -> "20261213"
                        requested.group == "io.opentelemetry" && requested.name == "opentelemetry-api" -> "1.67.0"
                        else -> null
                    }
                // ranges and missing versions are not comparable, so they get the minimum too
                val version = requested.version.orEmpty()
                val isOlder =
                    version.firstOrNull()?.isDigit() != true ||
                        pinned != null && Version.parse(version) < Version.parse(pinned)
                if (pinned != null && isOlder) {
                    useVersion(pinned)
                    because("security advisory fix")
                }
            }
        }
    }
}

// Common configuration for subprojects
subprojects {
    apply(plugin = "org.jetbrains.dokka")
    apply(plugin = "dev.detekt")

    detekt {
        config.from(rootProject.file("detekt.yml"))
        buildUponDefaultConfig = true
        parallel = true
        debug = false
        failOnSeverity = FailOnSeverity.Warning
    }
}

dependencies {
    kover(project(":a2a-client"))
    kover(project(":mokksy-client-kotlin"))
    kover(project(":conformance"))
    kover(project(":test-utils"))
    kover(project(":a2a-models"))
}

kover {
    reports {
        filters {
            includes {
                classes("dev.mokksy.*")
            }
            excludes {
                classes("**.*StressTest*")
            }
        }

        total {
            xml
            html
        }

        verify {
            rule {
                bound {
                    minValue = 55 // the A2A model builders are exercised only through the client tests
                }
            }
        }
    }
}

// `make format` and `make lint`. The examples are left out: the docs show them verbatim.
spotless {
    // only files that differ from main, so old code is not reformatted wholesale
    ratchetFrom("origin/main")
    // `build` must not need origin/main, which a shallow CI checkout lacks
    isEnforceCheck = false
    java {
        target("*/src/**/*.java")
        googleJavaFormat()
    }
    kotlin {
        target("*/src/**/*.kt")
        ktlint().setEditorConfigPath(file("../.editorconfig"))
    }
}

rewrite {
    activeRecipe(
//        "org.openrewrite.kotlin.format.AutoFormat",
        "org.openrewrite.gradle.RemoveRedundantDependencyVersions",
        "org.openrewrite.kotlin.cleanup.RemoveLambdaArgumentParentheses",
        "org.openrewrite.kotlin.cleanup.UnnecessaryTypeParentheses",
    )
    isExportDatatables = true
}
