package dev.mokksy.kotlin.client

private val library = Stub::class.java.protectionDomain.codeSource?.location

internal actual fun callSite(created: Throwable): String =
    created.stackTrace
        .filterNot { it.className.startsWith("kotlin.") || it.className.startsWith("kotlinx.") }
        .firstOrNull {
            val frame = runCatching { Class.forName(it.className, false, Stub::class.java.classLoader) }.getOrNull()
            frame != null && frame.protectionDomain.codeSource?.location.let { from -> from != null && from != library }
        }?.toString() ?: "at an unknown line"
