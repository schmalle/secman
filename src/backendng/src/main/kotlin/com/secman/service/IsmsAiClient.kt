package com.secman.service

import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.ObjectMapper
import com.secman.config.IsmsAiConfig
import com.secman.config.OpenRouterConfig
import jakarta.inject.Singleton
import org.slf4j.LoggerFactory
import java.io.IOException
import java.net.URI
import java.net.URISyntaxException
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.Base64

/** A PDF handed to the model as a `file` content part; OpenRouter parses it. */
class IsmsAiPdf(val filename: String, val bytes: ByteArray)

/** One chat completion. [json] asks the model for a JSON object. */
class IsmsAiChatRequest(
    val system: String,
    val user: String,
    val pdf: IsmsAiPdf? = null,
    val json: Boolean = false,
    val maxTokens: Int = 4000
)

/** The model's answer text with the model name and token counts for the log. */
class IsmsAiChatResult(val content: String, val model: String, val promptTokens: Int?, val completionTokens: Int?)

/** The only door to the model; tests replace it so no test ever reaches the network. */
interface IsmsAiChatClient {
    /** Sends one chat request and returns the answer text; failures surface as IsmsAiUpstreamException or IsmsAiOutputException. */
    fun complete(request: IsmsAiChatRequest): IsmsAiChatResult
}

/** Outbound URL rule of CLAUDE.md A10: the operator-configured base URL must be https. */
object IsmsAiEndpoint {
    fun chatCompletionsUri(baseUrl: String): URI {
        val uri = try {
            URI(baseUrl.trim().trimEnd('/') + "/chat/completions")
        } catch (e: URISyntaxException) {
            throw IsmsAiUpstreamException("The AI endpoint is invalid")
        }
        if (!"https".equals(uri.scheme, ignoreCase = true) || uri.host.isNullOrBlank() || uri.userInfo != null) {
            throw IsmsAiUpstreamException("The AI endpoint must be an https URL")
        }
        return uri
    }
}

/**
 * OpenRouter chat completions over the JDK HttpClient (redirects are never followed). The API key
 * and the document text are never logged; only model, status code and token counts are.
 */
@Singleton
open class OpenRouterIsmsAiClient(
    private val config: IsmsAiConfig,
    private val openRouterConfig: OpenRouterConfig,
    private val mapper: ObjectMapper
) : IsmsAiChatClient {
    private val log = LoggerFactory.getLogger(OpenRouterIsmsAiClient::class.java)

    private val httpClient: HttpClient = HttpClient.newBuilder()
        .connectTimeout(Duration.ofSeconds(10))
        .version(HttpClient.Version.HTTP_1_1)
        .followRedirects(HttpClient.Redirect.NEVER)
        .build()

    private companion object {
        const val MAX_ATTEMPTS = 3
        const val INITIAL_BACKOFF_MS = 1_000L
    }

    /** Sends one request after checking the endpoint is https; retries 408/429/5xx and I/O errors, then gives up with a generic error. */
    override fun complete(request: IsmsAiChatRequest): IsmsAiChatResult {
        val uri = IsmsAiEndpoint.chatCompletionsUri(openRouterConfig.baseUrl)
        val http = HttpRequest.newBuilder(uri)
            .timeout(Duration.ofSeconds(config.timeoutSeconds))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer ${openRouterConfig.apiKey}")
            .header("X-Title", "SecMan ISMS")
            .POST(HttpRequest.BodyPublishers.ofString(mapper.writeValueAsString(body(request))))
            .build()
        val response = sendWithRetry(http)
        return parse(response)
    }

    private fun sendWithRetry(http: HttpRequest): String {
        var delay = INITIAL_BACKOFF_MS
        for (attempt in 1..MAX_ATTEMPTS) {
            try {
                val response = httpClient.send(http, HttpResponse.BodyHandlers.ofString())
                val status = response.statusCode()
                log.info("OpenRouter ISMS call model={} status={} attempt={}", config.model, status, attempt)
                if (status in 200..299) return response.body() ?: throw IsmsAiUpstreamException("The AI service returned no content")
                val retryable = status == 408 || status == 429 || status in 500..599
                if (!retryable || attempt == MAX_ATTEMPTS) throw IsmsAiUpstreamException("The AI service answered with status $status")
            } catch (e: IOException) {
                log.warn("OpenRouter ISMS call failed attempt={}: {}", attempt, e.javaClass.simpleName)
                if (attempt == MAX_ATTEMPTS) throw IsmsAiUpstreamException("The AI service could not be reached", e)
            } catch (e: InterruptedException) {
                Thread.currentThread().interrupt()
                throw IsmsAiUpstreamException("The AI request was interrupted", e)
            }
            Thread.sleep(delay)
            delay *= 2
        }
        throw IsmsAiUpstreamException("The AI service could not be reached")
    }

    private fun body(request: IsmsAiChatRequest): Map<String, Any> {
        val userContent: Any = if (request.pdf == null) {
            request.user
        } else {
            val data = "data:application/pdf;base64," + Base64.getEncoder().encodeToString(request.pdf.bytes)
            listOf(
                mapOf("type" to "text", "text" to request.user),
                mapOf("type" to "file", "file" to mapOf("filename" to request.pdf.filename, "file_data" to data))
            )
        }
        val body = linkedMapOf<String, Any>(
            "model" to config.model,
            "temperature" to 0.2,
            "max_tokens" to request.maxTokens,
            "messages" to listOf(
                mapOf("role" to "system", "content" to request.system),
                mapOf("role" to "user", "content" to userContent)
            )
        )
        if (request.json) body["response_format"] = mapOf("type" to "json_object")
        if (request.pdf != null) body["plugins"] = listOf(mapOf("id" to "file-parser", "pdf" to mapOf("engine" to "pdf-text")))
        return body
    }

    private fun parse(raw: String): IsmsAiChatResult {
        try {
            val root = mapper.readTree(raw)
            val content = root.path("choices").path(0).path("message").path("content").asText("").trim()
            val usage = root.path("usage")
            val prompt = if (usage.has("prompt_tokens")) usage.get("prompt_tokens").asInt() else null
            val completion = if (usage.has("completion_tokens")) usage.get("completion_tokens").asInt() else null
            log.info("OpenRouter ISMS result model={} promptTokens={} completionTokens={}", config.model, prompt, completion)
            if (content.isEmpty()) throw IsmsAiOutputException("The AI service returned an empty answer")
            return IsmsAiChatResult(content, root.path("model").asText(config.model).ifBlank { config.model }, prompt, completion)
        } catch (e: JsonProcessingException) {
            throw IsmsAiOutputException("The AI service returned an unreadable answer")
        }
    }
}
