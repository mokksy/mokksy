@file:OptIn(
    ExperimentalWasmDsl::class,
    ExperimentalAbiValidation::class,
)

import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.JvmDefaultMode
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion.KOTLIN_2_3
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation

plugins {
    kotlin("multiplatform")
}

kotlin {

    abiValidation()

    compilerOptions {
        languageVersion = KOTLIN_2_3
        apiVersion = KOTLIN_2_3
        allWarningsAsErrors = true
        extraWarnings = true
        freeCompilerArgs =
            listOf(
                "-Wextra",
            )
        optIn.add("kotlin.time.ExperimentalTime")
    }
    coreLibrariesVersion =
        versionCatalogs
            .named("libs")
            .findVersion("kotlinStdlib")
            .get()
            .requiredVersion

    jvmToolchain(17)

    explicitApi()

    withSourcesJar(publish = true)

    jvm {
        compilerOptions {
            javaParameters = true
            jvmDefault.set(JvmDefaultMode.ENABLE)
            jvmTarget = JvmTarget.JVM_17
            // Enable debug symbols and line number information
            freeCompilerArgs.addAll(
                "-Xdebug",
            )
        }
        testRuns["test"].executionTask.configure {
            useJUnitPlatform()
        }
    }
}

// Run tests in parallel to some degree.
private val defaultForks = (Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1)
tasks.withType<Test>().configureEach {
    maxParallelForks =
        providers
            .gradleProperty("test.maxParallelForks")
            .map {
                it.toIntOrNull() ?: defaultForks
            }.getOrElse(defaultForks)

    forkEvery = 100
    testLogging {
        showStandardStreams = true
        events("failed")
    }

    systemProperty("kotest.output.ansi", "true")
    reports {
        junitXml.required = true
        junitXml.includeSystemOutLog = true
        junitXml.includeSystemErrLog = true
    }
}

tasks.named("detekt").configure {
    dependsOn(
        "detektCommonMainSourceSet",
        "detektMainJvm",
        "detektCommonTestSourceSet",
        "detektTestJvm",
    )
}

// Gradle 9 compatibility: plugins (KGP, ABI validation) internally add artifacts to the deprecated
// 'archives' configuration. Wire them directly to 'assemble' as Gradle 9 requires.
afterEvaluate {
    val archives = configurations.findByName("archives") ?: return@afterEvaluate
    tasks.named("assemble") {
        dependsOn(archives.allArtifacts.buildDependencies)
    }
}

// Reproducible resolution: lock the JVM classpaths only (native/macOS ones differ per OS).
// Refresh after changing dependencies: ./gradlew resolveAndLockAll --write-locks
val lockedClasspaths = setOf("jvmCompileClasspath", "jvmRuntimeClasspath", "jvmTestCompileClasspath", "jvmTestRuntimeClasspath")
configurations
    .matching { it.name in lockedClasspaths }
    .configureEach { resolutionStrategy.activateDependencyLocking() }

tasks.register("resolveAndLockAll") {
    notCompatibleWithConfigurationCache("resolves configurations at execution time")
    doFirst { require(gradle.startParameter.isWriteDependencyLocks) { "Run with --write-locks" } }
    doLast { configurations.filter { it.name in lockedClasspaths }.forEach { it.resolve() } }
}
