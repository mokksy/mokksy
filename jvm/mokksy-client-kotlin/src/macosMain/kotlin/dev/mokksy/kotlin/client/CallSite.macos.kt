package dev.mokksy.kotlin.client

private const val FRAMES_SHOWN = 3
private val libraryDirs = listOf("commonMain", "macosMain").map { "/src/$it/kotlin/dev/mokksy/kotlin/client/" }

// a native frame reads `at 0 test.kexe 0x… kfun:package.Class#name(){} + 95 (/path/File.kt:28:37)`
private val foreign = listOf("kfun:kotlin.", "kfun:kotlinx.", "kfun:io.ktor.")

// native frames carry no code source: show the first ones with a source file outside this library and the runtime
internal actual fun callSite(created: Throwable): String =
    created
        .stackTraceToString()
        .lines()
        .map { it.trim() }
        .filter { line -> line.startsWith("at ") && ".kt:" in line && libraryDirs.none { it in line } }
        .filterNot { line -> foreign.any { it in line } }
        .take(FRAMES_SHOWN)
        .joinToString("\n  ")
