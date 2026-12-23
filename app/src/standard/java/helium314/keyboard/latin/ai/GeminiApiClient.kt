/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class GeminiErrorType {
    BAD_REQUEST_400,
    AUTH_401_403,
    MODEL_NOT_FOUND_404,
    RATE_LIMIT_429,
    DAILY_QUOTA_EXHAUSTED,
    SERVER_ERROR_5XX,
    TIMEOUT,
    NO_INTERNET,
    EMPTY_RESPONSE,
    INVALID_JSON,
    SAFETY_BLOCKED,
    MAX_TOKENS_TRUNCATED,
    UNKNOWN
}

data class GeminiApiError(
    val type: GeminiErrorType,
    val userMessage: String,
    val technicalDetail: String?,
    val httpStatus: Int? = null,
    val retryDelayMs: Long? = null
)

class GeminiApiException(val apiError: GeminiApiError, cause: Throwable? = null) :
    Exception(apiError.userMessage, cause)

data class GeminiHttpRequest(
    val url: String,
    val apiKey: String,
    val body: String,
    val connectTimeoutMs: Int = 15_000,
    val readTimeoutMs: Int = 45_000
)

data class GeminiHttpResponse(
    val statusCode: Int,
    val body: String,
    val retryAfterHeader: String? = null
)

interface GeminiHttpTransport {
    suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse
}

/**
 * Default transport backed by Android's [HttpURLConnection] (which uses persistent HTTP keep-alive
 * connection pooling) with cooperative coroutine cancellation.
 */
class UrlConnectionGeminiTransport : GeminiHttpTransport {
    override suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val url = URL(request.url)
            val connection = url.openConnection() as HttpURLConnection
            continuation.invokeOnCancellation {
                runCatching { connection.disconnect() }
            }
            try {
                connection.requestMethod = "POST"
                connection.doOutput = true
                connection.doInput = true
                connection.connectTimeout = request.connectTimeoutMs
                connection.readTimeout = request.readTimeoutMs
                connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                connection.setRequestProperty("x-goog-api-key", request.apiKey)
                connection.setRequestProperty("Connection", "keep-alive")
                connection.setRequestProperty("User-Agent", "LeanType/1.0")

                OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                    writer.write(request.body)
                    writer.flush()
                }

                val statusCode = connection.responseCode
                val retryAfter = connection.getHeaderField("Retry-After")
                val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()

                if (continuation.isActive) {
                    continuation.resume(GeminiHttpResponse(statusCode, body, retryAfter))
                }
            } catch (t: Throwable) {
                if (continuation.isActive) {
                    continuation.resumeWithException(t)
                }
            }
        }
    }
}

data class GeminiGenerateResult(
    val text: String,
    val stats: GeminiRequestStats
)

/**
 * Direct REST API client for Google Gemini (`v1beta/models/{model}:generateContent`).
 * Supports `thinkingConfig.thinkingLevel`, custom `maxOutputTokens` and `temperature`,
 * strict filtering of internal thought parts, structured error handling, optional safe retry,
 * and non-sensitive diagnostics.
 */
class GeminiApiClient(
    private val transport: GeminiHttpTransport = UrlConnectionGeminiTransport(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val baseEndpoint: String = DEFAULT_BASE_ENDPOINT
) {
    suspend fun generateContent(
        apiKey: String,
        prompt: String,
        config: ResolvedGeminiConfig,
        showThinking: Boolean = false
    ): Result<GeminiGenerateResult> {
        val startMs = clockMs()
        val requestJson = buildGenerateContentRequestJson(prompt, config, showThinking)
        val url = buildEndpointUrl(config.model)
        val httpRequest = GeminiHttpRequest(
            url = url,
            apiKey = apiKey,
            body = requestJson.toString()
        )

        var attempt = 0
        val maxAttempts = if (config.autoRetryEnabled) 2 else 1

        while (true) {
            attempt++
            val response = try {
                transport.post(httpRequest)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: SocketTimeoutException) {
                val error = GeminiApiError(
                    type = GeminiErrorType.TIMEOUT,
                    userMessage = "Gemini request timed out. Please try again.",
                    technicalDetail = sanitizeForLog(e.message, apiKey)
                )
                if (attempt < maxAttempts && shouldRetry(error)) {
                    sleeper(computeRetryDelayMs(error))
                    continue
                }
                return Result.failure(GeminiApiException(error, e))
            } catch (e: UnknownHostException) {
                val error = GeminiApiError(
                    type = GeminiErrorType.NO_INTERNET,
                    userMessage = "No internet connection or unable to reach Google Gemini.",
                    technicalDetail = sanitizeForLog(e.message, apiKey)
                )
                return Result.failure(GeminiApiException(error, e))
            } catch (e: ConnectException) {
                val error = GeminiApiError(
                    type = GeminiErrorType.NO_INTERNET,
                    userMessage = "Unable to connect to Google Gemini.",
                    technicalDetail = sanitizeForLog(e.message, apiKey)
                )
                return Result.failure(GeminiApiException(error, e))
            } catch (e: IOException) {
                val error = GeminiApiError(
                    type = GeminiErrorType.NO_INTERNET,
                    userMessage = "Network error while contacting Gemini.",
                    technicalDetail = sanitizeForLog(e.message, apiKey)
                )
                return Result.failure(GeminiApiException(error, e))
            } catch (t: Throwable) {
                val error = GeminiApiError(
                    type = GeminiErrorType.UNKNOWN,
                    userMessage = "Unexpected Gemini error.",
                    technicalDetail = sanitizeForLog(t.message, apiKey)
                )
                return Result.failure(GeminiApiException(error, t))
            }

            if (response.statusCode in 200..299) {
                val durationMs = (clockMs() - startMs).coerceAtLeast(0L)
                return parseSuccessResponse(
                    responseBody = response.body,
                    httpStatus = response.statusCode,
                    config = config,
                    showThinking = showThinking,
                    durationMs = durationMs,
                    timestampMs = clockMs(),
                    apiKey = apiKey
                )
            }

            val apiError = mapHttpError(
                statusCode = response.statusCode,
                responseBody = response.body,
                retryAfterHeader = response.retryAfterHeader,
                apiKey = apiKey
            )
            if (attempt < maxAttempts && shouldRetry(apiError)) {
                sleeper(computeRetryDelayMs(apiError))
                continue
            }
            return Result.failure(GeminiApiException(apiError))
        }
    }

    fun buildEndpointUrl(model: String): String {
        val cleanModel = model.trim().removePrefix("models/")
        return "${baseEndpoint.trimEnd('/')}/models/$cleanModel:generateContent"
    }

    fun buildStatsForFailure(
        config: ResolvedGeminiConfig,
        durationMs: Long,
        error: GeminiApiError
    ): GeminiRequestStats = GeminiRequestStats(
        timestampMs = clockMs(),
        model = config.model,
        sentThinkingLevel = config.effectiveThinkingLevel?.apiValue,
        durationMs = durationMs.coerceAtLeast(0L),
        httpStatus = error.httpStatus,
        promptTokens = null,
        outputTokens = null,
        thoughtsTokens = null,
        finishReason = null,
        errorCategory = error.type.name,
        isSuccess = false
    )

    companion object {
        const val DEFAULT_BASE_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta"
        private const val DEFAULT_RETRY_DELAY_MS = 1_500L
        private const val MIN_RETRY_DELAY_MS = 500L
        private const val MAX_RETRY_DELAY_MS = 15_000L

        private val SAFETY_CATEGORIES = listOf(
            "HARM_CATEGORY_HARASSMENT",
            "HARM_CATEGORY_HATE_SPEECH",
            "HARM_CATEGORY_SEXUALLY_EXPLICIT",
            "HARM_CATEGORY_DANGEROUS_CONTENT"
        )

        private val SAFETY_FINISH_REASONS = setOf(
            "SAFETY",
            "RECITATION",
            "BLOCKLIST",
            "PROHIBITED_CONTENT",
            "SPII",
            "IMAGE_SAFETY"
        )

        fun buildGenerateContentRequestJson(
            prompt: String,
            config: ResolvedGeminiConfig,
            showThinking: Boolean = false
        ): JSONObject {
            val generationConfig = JSONObject().apply {
                if (config.temperature != null) {
                    put("temperature", config.temperature.toDouble())
                }
                if (config.topK != null) {
                    put("topK", config.topK)
                }
                if (config.topP != null) {
                    put("topP", config.topP.toDouble())
                }
                put("maxOutputTokens", config.maxOutputTokens)

                val thinkingLevelApi = config.effectiveThinkingLevel?.apiValue
                if (thinkingLevelApi != null) {
                    put("thinkingConfig", JSONObject().apply {
                        put("thinkingLevel", thinkingLevelApi)
                        if (showThinking) {
                            put("includeThoughts", true)
                        }
                    })
                } else if (showThinking) {
                    val caps = GeminiModelCapabilities.forModel(config.model)
                    if (caps.thinkingMode != ThinkingSupportMode.NONE) {
                        put("thinkingConfig", JSONObject().apply {
                            put("includeThoughts", true)
                        })
                    }
                }
            }

            val safetySettings = JSONArray().apply {
                for (category in SAFETY_CATEGORIES) {
                    put(JSONObject().apply {
                        put("category", category)
                        put("threshold", "BLOCK_NONE")
                    })
                }
            }

            val contents = JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().apply {
                        put(JSONObject().apply {
                            put("text", prompt)
                        })
                    })
                })
            }

            return JSONObject().apply {
                put("contents", contents)
                put("generationConfig", generationConfig)
                put("safetySettings", safetySettings)
            }
        }

        internal fun parseSuccessResponse(
            responseBody: String,
            httpStatus: Int,
            config: ResolvedGeminiConfig,
            showThinking: Boolean,
            durationMs: Long,
            timestampMs: Long,
            apiKey: String
        ): Result<GeminiGenerateResult> {
            val root = try {
                JSONObject(responseBody)
            } catch (e: JSONException) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.INVALID_JSON,
                            userMessage = "Invalid JSON response from Gemini API.",
                            technicalDetail = sanitizeForLog(e.message, apiKey),
                            httpStatus = httpStatus
                        ),
                        e
                    )
                )
            }

            val usage = root.optJSONObject("usageMetadata")
            val promptTokens = usage?.optIntOrNull("promptTokenCount")
            val outputTokens = usage?.optIntOrNull("candidatesTokenCount")
            val thoughtsTokens = usage?.optIntOrNull("thoughtsTokenCount")

            val promptFeedback = root.optJSONObject("promptFeedback")
            val blockReason = promptFeedback?.optString("blockReason", "")?.trim().orEmpty()
            if (blockReason.isNotEmpty() && !blockReason.equals("BLOCK_REASON_UNSPECIFIED", ignoreCase = true)) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.SAFETY_BLOCKED,
                            userMessage = "Response blocked by Gemini safety filters ($blockReason).",
                            technicalDetail = "promptFeedback.blockReason=$blockReason",
                            httpStatus = httpStatus
                        )
                    )
                )
            }

            val candidates = root.optJSONArray("candidates")
            if (candidates == null || candidates.length() == 0) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.EMPTY_RESPONSE,
                            userMessage = "Empty response from Gemini API.",
                            technicalDetail = "No candidates in response",
                            httpStatus = httpStatus
                        )
                    )
                )
            }

            val firstCandidate = candidates.optJSONObject(0)
                ?: return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.INVALID_JSON,
                            userMessage = "Invalid candidate structure in Gemini response.",
                            technicalDetail = "candidates[0] is not an object",
                            httpStatus = httpStatus
                        )
                    )
                )

            val finishReason = firstCandidate.optString("finishReason", "").trim().ifEmpty { null }

            if (finishReason != null && finishReason.uppercase(Locale.US) in SAFETY_FINISH_REASONS) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.SAFETY_BLOCKED,
                            userMessage = "Response blocked by Gemini safety filters ($finishReason).",
                            technicalDetail = "finishReason=$finishReason",
                            httpStatus = httpStatus
                        )
                    )
                )
            }

            // Do not replace original text with an incomplete/truncated output
            if (finishReason != null && finishReason.equals("MAX_TOKENS", ignoreCase = true)) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.MAX_TOKENS_TRUNCATED,
                            userMessage = "Response truncated (max output tokens reached). Original text preserved.",
                            technicalDetail = "finishReason=MAX_TOKENS, maxOutputTokens=${config.maxOutputTokens}",
                            httpStatus = httpStatus
                        )
                    )
                )
            }

            val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
            val answerParts = mutableListOf<String>()
            val thoughtParts = mutableListOf<String>()

            if (parts != null) {
                for (i in 0 until parts.length()) {
                    val part = parts.optJSONObject(i) ?: continue
                    val partText = part.optString("text", "")
                    if (partText.isEmpty()) continue
                    val isThought = part.optBoolean("thought", false)
                    if (isThought) {
                        if (showThinking) {
                            thoughtParts.add(partText)
                        }
                    } else {
                        answerParts.add(partText)
                    }
                }
            }

            var answerText = answerParts.joinToString("").trim()
            if (!showThinking && answerText.isNotEmpty()) {
                answerText = stripStrayThinkingTags(answerText)
            }

            val finalOutput = if (showThinking && thoughtParts.isNotEmpty()) {
                val thoughts = thoughtParts.joinToString("").trim()
                if (answerText.isNotEmpty()) {
                    "$thoughts\n\n$answerText"
                } else {
                    thoughts
                }
            } else {
                answerText
            }

            if (finalOutput.isBlank()) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.EMPTY_RESPONSE,
                            userMessage = "Empty response from Gemini API.",
                            technicalDetail = "finishReason=${finishReason ?: "unknown"}",
                            httpStatus = httpStatus
                        )
                    )
                )
            }

            val stats = GeminiRequestStats(
                timestampMs = timestampMs,
                model = config.model,
                sentThinkingLevel = config.effectiveThinkingLevel?.apiValue,
                durationMs = durationMs,
                httpStatus = httpStatus,
                promptTokens = promptTokens,
                outputTokens = outputTokens,
                thoughtsTokens = thoughtsTokens,
                finishReason = finishReason,
                errorCategory = null,
                isSuccess = true
            )

            return Result.success(GeminiGenerateResult(text = finalOutput, stats = stats))
        }

        internal fun mapHttpError(
            statusCode: Int,
            responseBody: String,
            retryAfterHeader: String? = null,
            apiKey: String = ""
        ): GeminiApiError {
            val parsed = parseErrorBodySafely(responseBody)
            val safeMessage = sanitizeForLog(parsed.message, apiKey)
            val retryDelayMs = parseRetryAfterHeaderMs(retryAfterHeader) ?: parsed.retryDelayMs

            return when (statusCode) {
                400 -> GeminiApiError(
                    type = GeminiErrorType.BAD_REQUEST_400,
                    userMessage = buildUserMessage("Invalid request or unsupported Gemini parameter (HTTP 400)", safeMessage),
                    technicalDetail = safeMessage,
                    httpStatus = statusCode
                )
                401, 403 -> GeminiApiError(
                    type = GeminiErrorType.AUTH_401_403,
                    userMessage = buildUserMessage("Gemini API key invalid or access denied (HTTP $statusCode)", safeMessage),
                    technicalDetail = safeMessage,
                    httpStatus = statusCode
                )
                404 -> GeminiApiError(
                    type = GeminiErrorType.MODEL_NOT_FOUND_404,
                    userMessage = buildUserMessage("Gemini model not found or unavailable (HTTP 404)", safeMessage),
                    technicalDetail = safeMessage,
                    httpStatus = statusCode
                )
                429 -> {
                    val dailyExhausted = isDailyQuotaExhausted(parsed.message, responseBody)
                    if (dailyExhausted) {
                        GeminiApiError(
                            type = GeminiErrorType.DAILY_QUOTA_EXHAUSTED,
                            userMessage = buildUserMessage("Daily Gemini API quota exhausted (HTTP 429)", safeMessage),
                            technicalDetail = safeMessage,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs
                        )
                    } else {
                        GeminiApiError(
                            type = GeminiErrorType.RATE_LIMIT_429,
                            userMessage = buildUserMessage("Gemini rate limit exceeded (HTTP 429)", safeMessage),
                            technicalDetail = safeMessage,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs
                        )
                    }
                }
                500, 502, 503, 504 -> GeminiApiError(
                    type = GeminiErrorType.SERVER_ERROR_5XX,
                    userMessage = buildUserMessage("Gemini server temporarily unavailable (HTTP $statusCode)", safeMessage),
                    technicalDetail = safeMessage,
                    httpStatus = statusCode,
                    retryDelayMs = retryDelayMs
                )
                else -> GeminiApiError(
                    type = GeminiErrorType.UNKNOWN,
                    userMessage = buildUserMessage("Gemini API error (HTTP $statusCode)", safeMessage),
                    technicalDetail = safeMessage,
                    httpStatus = statusCode,
                    retryDelayMs = retryDelayMs
                )
            }
        }

        internal fun shouldRetry(error: GeminiApiError): Boolean = when (error.type) {
            GeminiErrorType.SERVER_ERROR_5XX,
            GeminiErrorType.RATE_LIMIT_429,
            GeminiErrorType.TIMEOUT -> true
            GeminiErrorType.DAILY_QUOTA_EXHAUSTED,
            GeminiErrorType.BAD_REQUEST_400,
            GeminiErrorType.AUTH_401_403,
            GeminiErrorType.MODEL_NOT_FOUND_404,
            GeminiErrorType.NO_INTERNET,
            GeminiErrorType.EMPTY_RESPONSE,
            GeminiErrorType.INVALID_JSON,
            GeminiErrorType.SAFETY_BLOCKED,
            GeminiErrorType.MAX_TOKENS_TRUNCATED,
            GeminiErrorType.UNKNOWN -> false
        }

        internal fun computeRetryDelayMs(error: GeminiApiError): Long =
            (error.retryDelayMs ?: DEFAULT_RETRY_DELAY_MS).coerceIn(MIN_RETRY_DELAY_MS, MAX_RETRY_DELAY_MS)

        internal fun sanitizeForLog(text: String?, apiKey: String): String? {
            if (text.isNullOrBlank()) return null
            var cleaned = text.trim()
            if (apiKey.isNotBlank()) {
                cleaned = cleaned.replace(apiKey, "[REDACTED]")
            }
            cleaned = cleaned.replace(Regex("AIza[0-9A-Za-z\\-_]{20,}"), "[REDACTED]")
            cleaned = cleaned.replace(Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            return cleaned.take(300)
        }

        private data class ParsedErrorBody(val message: String?, val retryDelayMs: Long?)

        private fun parseErrorBodySafely(body: String): ParsedErrorBody {
            if (body.isBlank()) return ParsedErrorBody(null, null)
            return try {
                val root = JSONObject(body)
                val errObj = root.optJSONObject("error")
                val message = errObj?.optString("message", "")?.trim()?.ifEmpty { null }
                    ?: root.optString("message", "").trim().ifEmpty { null }

                var retryDelayMs: Long? = null
                val details = errObj?.optJSONArray("details")
                if (details != null) {
                    for (i in 0 until details.length()) {
                        val item = details.optJSONObject(i) ?: continue
                        val delayStr = item.optString("retryDelay", "").trim()
                        if (delayStr.isNotEmpty()) {
                            retryDelayMs = parseProtoDurationMs(delayStr)
                            if (retryDelayMs != null) break
                        }
                    }
                }
                ParsedErrorBody(message, retryDelayMs)
            } catch (_: Throwable) {
                // Non-JSON error body (e.g., proxy HTML page): never crash
                val singleLine = body.replace(Regex("\\s+"), " ").trim().take(200)
                ParsedErrorBody(singleLine.ifEmpty { null }, null)
            }
        }

        internal fun parseRetryAfterHeaderMs(header: String?): Long? {
            val trimmed = header?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            val seconds = trimmed.toDoubleOrNull() ?: return null
            if (seconds < 0) return null
            return (seconds * 1000.0).toLong()
        }

        internal fun parseProtoDurationMs(duration: String?): Long? {
            val trimmed = duration?.trim() ?: return null
            if (!trimmed.endsWith("s")) return null
            val seconds = trimmed.removeSuffix("s").toDoubleOrNull() ?: return null
            if (seconds < 0) return null
            return (seconds * 1000.0).toLong()
        }

        private fun isDailyQuotaExhausted(message: String?, rawBody: String): Boolean {
            val combined = "${message.orEmpty()} $rawBody".lowercase(Locale.US)
            return combined.contains("perday") ||
                combined.contains("per_day") ||
                combined.contains("per day") ||
                combined.contains("daily") ||
                combined.contains("quota_limit_value\": \"0\"") ||
                combined.contains("limit: 0") ||
                combined.contains("billing")
        }

        private fun buildUserMessage(prefix: String, detail: String?): String {
            if (detail.isNullOrBlank()) return prefix
            val compactDetail = detail.take(140)
            return "$prefix: $compactDetail"
        }

        private fun stripStrayThinkingTags(text: String): String = text
            .replace(Regex("<think>[\\s\\S]*?(?:</think>|$)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<thinking>[\\s\\S]*?(?:</thinking>|$)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<thought>[\\s\\S]*?(?:</thought>|$)", RegexOption.IGNORE_CASE), "")
            .trim()

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (has(key) && !isNull(key)) optInt(key) else null
    }
}
