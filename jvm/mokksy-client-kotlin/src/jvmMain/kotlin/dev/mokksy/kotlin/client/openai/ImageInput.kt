package dev.mokksy.kotlin.client.openai

import java.net.URL
import java.util.Base64

/** Matches the image content as a URL-safe base64 data URL, like the legacy mock. */
public fun ResponsesSpec.containsInputImageWithUrl(url: URL) {
    val mime = if (url.path.endsWith(".png")) "image/png" else "image/jpeg"
    containsInputImageWithUrl("data:$mime;base64," + Base64.getUrlEncoder().encodeToString(url.readBytes()))
}
