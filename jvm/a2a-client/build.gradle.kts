plugins {
    id("kotlin-convention")
    id("dokka-convention")
    id("publish-convention")
    alias(libs.plugins.kover) apply true
}

dokka {
    dokkaSourceSets.configureEach {
    }
}

kotlin {

    sourceSets {
        jvmMain {
            dependencies {
                implementation(libs.kotlinx.coroutines.jdk9)
            }
        }
        commonMain {
            dependencies {
                api(project(":ai-mocks-a2a-models"))
                api(libs.ktor.serialization.kotlinx.json)
                api(libs.ktor.client.core)
                api(libs.ktor.client.logging)
                api(libs.ktor.client.content.negotiation)
                api(project.dependencies.platform(libs.ktor.bom))
            }
        }
    }
}
