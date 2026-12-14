import dev.detekt.gradle.extensions.FailOnSeverity

plugins {
    base
    alias(libs.plugins.detekt)
    alias(libs.plugins.kover)
    alias(libs.plugins.openrewrite)
    alias(libs.plugins.kotlin.serialization) apply false
    id("dokka-convention")
    signing
}

allprojects {
    repositories {
        mavenCentral()
        mavenLocal()
    }

    // Pins transitive dependencies to versions that fix published advisories.
    // Remove a pin once the library that pulls it in has caught up.
    configurations.configureEach {
        resolutionStrategy {
            // org.lz4 has no fix; the maintained fork is a drop-in replacement
            dependencySubstitution {
                substitute(module("org.lz4:lz4-java")).using(module("at.yawk.lz4:lz4-java:1.16.0"))
            }
            eachDependency {
                val pinned =
                    when {
                        requested.group == "org.bouncycastle" && requested.name.endsWith("-jdk18on") -> "1.87"
                        requested.group == "org.springframework" -> "7.0.11"
                        requested.group == "io.netty" && requested.name.startsWith("netty-") &&
                            !requested.name.startsWith("netty-tcnative") -> "4.2.22.Final"
                        requested.group == "com.fasterxml.jackson.core" &&
                            requested.name in setOf("jackson-core", "jackson-databind") -> "2.23.1"
                        requested.group == "tools.jackson.core" &&
                            requested.name in setOf("jackson-core", "jackson-databind") -> "3.3.1"
                        requested.group == "org.freemarker" && requested.name == "freemarker" -> "2.3.35"
                        requested.group == "org.jsoup" && requested.name == "jsoup" -> "1.24.1"
                        requested.group == "com.google.guava" && requested.name == "guava" -> "33.8.0-jre"
                        else -> null
                    }
                if (pinned != null) {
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

rewrite {
    activeRecipe(
//        "org.openrewrite.kotlin.format.AutoFormat",
        "org.openrewrite.gradle.RemoveRedundantDependencyVersions",
        "org.openrewrite.kotlin.cleanup.RemoveLambdaArgumentParentheses",
        "org.openrewrite.kotlin.cleanup.UnnecessaryTypeParentheses",
    )
    isExportDatatables = true
}
