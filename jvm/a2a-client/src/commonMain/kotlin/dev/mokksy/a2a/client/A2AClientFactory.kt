package dev.mokksy.a2a.client

import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.DefaultRequest
import io.ktor.client.plugins.contentnegotiation.ContentNegotiation
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.plugins.logging.DEFAULT
import io.ktor.client.plugins.logging.LogLevel
import io.ktor.client.plugins.logging.Logger
import io.ktor.client.plugins.logging.Logging
import io.ktor.client.plugins.sse.SSE
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.http.HttpHeaders
import io.ktor.serialization.kotlinx.json.json
import kotlinx.serialization.json.Json

/**
 * Factory for creating instances of the A2AClient.
 */
public object A2AClientFactory {
    /**
     * Creates a new instance of the A2AClient.
     *
     * @param baseUrl The base URL of the A2A server.
     * @param httpClient An optional HttpClient to build on. The settings A2A needs (JSON, SSE, default request)
     * are added to a copy of it. If not provided, a new one is created that logs request lines and statuses.
     * @param json An optional Json serializer/deserializer to use. If not provided, a new one will be created.
     * @param defaultRequestConfigurer An optional function to configure the default request.
     * @param requestConfigurer An optional function to configure each request.
     * @return A new instance of the A2AClient.
     */
    @JvmStatic
    @JvmOverloads
    public fun create(
        baseUrl: String,
        httpClient: HttpClient? = null,
        json: Json =
            Json {
                ignoreUnknownKeys = true
                isLenient = true
                prettyPrint = true
            },
        defaultRequestConfigurer: DefaultRequest.DefaultRequestBuilder.() -> Unit = { },
        requestConfigurer: HttpRequestBuilder.() -> Unit = { },
    ): A2AClient {
        val setup: HttpClientConfig<*>.() -> Unit = {
            install(ContentNegotiation) {
                json(json)
            }
            install(SSE)
            defaultRequest {
                url(baseUrl)
                headers.append(HttpHeaders.UserAgent, "mokksy-a2a-client")
                defaultRequestConfigurer.invoke(this)
            }
        }
        // a client passed in keeps its own settings (including logging) and gets what A2A needs on top
        val client =
            httpClient?.config(setup) ?: HttpClient {
                setup()
                install(Logging) {
                    logger = Logger.DEFAULT
                    // method, URL and status only: headers and bodies can carry secrets
                    level = LogLevel.INFO
                    sanitizeHeader { header -> header.equals(HttpHeaders.Authorization, ignoreCase = true) }
                }
            }

        return DefaultA2AClient(
            httpClient = client,
            baseUrl = baseUrl,
            json = json,
            requestConfigurer = requestConfigurer,
        )
    }
}
