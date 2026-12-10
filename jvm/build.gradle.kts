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
    kover(project(":ai-mocks-a2a-models"))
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
