/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import android.content.Context
import helium314.keyboard.latin.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStreamWriter
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class GeminiErrorType {
    BAD_REQUEST_400,
    AUTH_401_403,
    MODEL_NOT_FOUND_404,
    RATE_LIMIT_429,
    DAILY_QUOTA_EXHAUSTED,
    QUOTA_UNAVAILABLE,
    SERVER_ERROR_5XX,
    TIMEOUT,
    NO_INTERNET,
    EMPTY_RESPONSE,
    INVALID_JSON,
    SAFETY_BLOCKED,
    MAX_TOKENS_TRUNCATED,
    INCOMPLETE_RESPONSE,
    UNKNOWN
}

enum class GeminiQuotaCategory {
    RPM,
    TPM,
    RPD,
    UNAVAILABLE_OR_ZERO,
    UNSPECIFIED
}

/**
 * Structured, privacy-safe Gemini API error.
 * Never contains user input text, prompts, model outputs, raw HTTP bodies, raw JSONException messages,
 * arbitrary server messages, or API keys.
 */
data class GeminiApiError(
    val type: GeminiErrorType,
    val userMessage: String,
    /** Safe structured diagnostic code only (e.g. gRPC status or error category), never raw payloads. */
    val technicalDetail: String?,
    val httpStatus: Int? = null,
    val retryDelayMs: Long? = null,
    val finishReason: String? = null,
    val blockReason: String? = null,
    val quotaCategory: GeminiQuotaCategory? = null,
    val errorCode: String? = null,
    val attempts: Int = 1
)

/**
 * Exception carrying only privacy-safe [GeminiApiError] metadata (never chains raw JSON/HTTP causes
 * that could leak user text or model outputs into stack traces or Logcat).
 */
class GeminiApiException(val apiError: GeminiApiError) : Exception(apiError.userMessage)

object GeminiErrorFormatter {
    fun format(context: Context, error: GeminiApiError): String {
        val waitSec = error.retryDelayMs?.let { ((it + 999L) / 1000L).coerceAtLeast(1L) }
        return when (error.type) {
            GeminiErrorType.BAD_REQUEST_400 -> context.getString(R.string.gemini_err_bad_request)
            GeminiErrorType.AUTH_401_403 -> context.getString(R.string.gemini_err_auth)
            GeminiErrorType.MODEL_NOT_FOUND_404 -> context.getString(R.string.gemini_err_model_not_found)
            GeminiErrorType.DAILY_QUOTA_EXHAUSTED -> context.getString(R.string.gemini_err_quota_rpd)
            GeminiErrorType.QUOTA_UNAVAILABLE -> context.getString(R.string.gemini_err_quota_unavailable)
            GeminiErrorType.RATE_LIMIT_429 -> when (error.quotaCategory) {
                GeminiQuotaCategory.RPM -> if (waitSec != null) {
                    context.getString(R.string.gemini_err_quota_rpm_wait, waitSec)
                } else {
                    context.getString(R.string.gemini_err_quota_rpm)
                }
                GeminiQuotaCategory.TPM -> if (waitSec != null) {
                    context.getString(R.string.gemini_err_quota_tpm_wait, waitSec)
                } else {
                    context.getString(R.string.gemini_err_quota_tpm)
                }
                else -> if (waitSec != null) {
                    context.getString(R.string.gemini_err_quota_generic_wait, waitSec)
                } else {
                    context.getString(R.string.gemini_err_quota_generic)
                }
            }
            GeminiErrorType.SERVER_ERROR_5XX -> if (waitSec != null) {
                context.getString(R.string.gemini_err_server_wait, error.httpStatus ?: 503, waitSec)
            } else {
                context.getString(R.string.gemini_err_server, error.httpStatus ?: 503)
            }
            GeminiErrorType.TIMEOUT -> context.getString(R.string.gemini_err_timeout)
            GeminiErrorType.NO_INTERNET -> context.getString(R.string.gemini_err_no_internet)
            GeminiErrorType.EMPTY_RESPONSE -> context.getString(R.string.gemini_err_empty_response)
            GeminiErrorType.INVALID_JSON -> context.getString(R.string.gemini_err_invalid_json)
            GeminiErrorType.SAFETY_BLOCKED -> context.getString(
                R.string.gemini_err_safety_blocked,
                error.blockReason ?: error.finishReason ?: "SAFETY"
            )
            GeminiErrorType.MAX_TOKENS_TRUNCATED -> context.getString(R.string.gemini_err_max_tokens)
            GeminiErrorType.INCOMPLETE_RESPONSE -> context.getString(
                R.string.gemini_err_incomplete_response,
                error.finishReason ?: "UNKNOWN"
            )
            GeminiErrorType.UNKNOWN -> context.getString(
                R.string.gemini_err_unknown,
                error.httpStatus?.toString() ?: "error"
            )
        }
    }
}

data class GeminiHttpRequest(
    val method: String = "POST",
    val url: String,
    val apiKey: String,
    val body: String? = null,
    val connectTimeoutMs: Int = 10_000,
    val readTimeoutMs: Int = 15_000
)

data class GeminiHttpResponse(
    val statusCode: Int,
    val body: String,
    val retryAfterHeader: String? = null
)

interface GeminiHttpTransport {
    suspend fun execute(request: GeminiHttpRequest): GeminiHttpResponse

    suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse =
        execute(request.copy(method = "POST"))
}

/**
 * Default transport backed by Android's [HttpURLConnection] (which uses persistent HTTP keep-alive
 * connection pooling) with cooperative coroutine cancellation, guaranteed disconnect on error,
 * and bounded response reading.
 */
class UrlConnectionGeminiTransport(
    private val maxResponseBytes: Int = DEFAULT_MAX_RESPONSE_BYTES
) : GeminiHttpTransport {

    override suspend fun execute(request: GeminiHttpRequest): GeminiHttpResponse = withContext(Dispatchers.IO) {
        suspendCancellableCoroutine { continuation ->
            val url = URL(request.url)
            val connection = url.openConnection() as HttpURLConnection
            continuation.invokeOnCancellation {
                runCatching { connection.disconnect() }
            }
            var shouldDisconnect = false
            try {
                connection.requestMethod = request.method
                connection.doInput = true
                connection.doOutput = request.body != null
                connection.connectTimeout = request.connectTimeoutMs.coerceAtLeast(1_000)
                connection.readTimeout = request.readTimeoutMs.coerceAtLeast(1_000)
                connection.setRequestProperty("x-goog-api-key", request.apiKey)
                connection.setRequestProperty("Connection", "keep-alive")
                connection.setRequestProperty("User-Agent", "LeanType/1.0")
                if (request.body != null) {
                    connection.setRequestProperty("Content-Type", "application/json; charset=utf-8")
                    OutputStreamWriter(connection.outputStream, Charsets.UTF_8).use { writer ->
                        writer.write(request.body)
                        writer.flush()
                    }
                }

                val statusCode = connection.responseCode
                val retryAfter = connection.getHeaderField("Retry-After")
                val stream = if (statusCode in 200..299) connection.inputStream else connection.errorStream
                val body = stream?.use { readBoundedUtf8(it, maxResponseBytes) }.orEmpty()

                if (continuation.isActive) {
                    continuation.resume(GeminiHttpResponse(statusCode, body, retryAfter))
                }
            } catch (t: Throwable) {
                shouldDisconnect = true
                if (continuation.isActive) {
                    continuation.resumeWithException(t)
                }
            } finally {
                if (shouldDisconnect || !continuation.isActive) {
                    runCatching { connection.disconnect() }
                }
            }
        }
    }

    private fun readBoundedUtf8(stream: InputStream, maxBytes: Int): String {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8192)
        var total = 0
        while (true) {
            val n = stream.read(buf)
            if (n <= 0) break
            val allowed = (maxBytes - total).coerceAtMost(n)
            if (allowed > 0) {
                out.write(buf, 0, allowed)
                total += allowed
            }
            if (total >= maxBytes) break
        }
        return out.toString(Charsets.UTF_8.name())
    }

    companion object {
        const val DEFAULT_MAX_RESPONSE_BYTES = 2 * 1024 * 1024 // 2 MiB safety cap
    }
}

data class GeminiGenerateResult(
    val text: String,
    val thoughts: String? = null,
    val stats: GeminiRequestStats
)

enum class GeminiKeyCheckStatus {
    VALID,
    INVALID_KEY,
    QUOTA_OR_RATE_LIMIT,
    SERVER_UNAVAILABLE,
    NETWORK_OR_TIMEOUT,
    UNKNOWN_ERROR
}

data class GeminiKeyCheckResult(
    val status: GeminiKeyCheckStatus,
    val httpStatus: Int? = null
)

/**
 * Direct REST API client for Google Gemini (`v1beta/models/{model}:generateContent`).
 * Supports `thinkingConfig.thinkingLevel`, custom `maxOutputTokens` and sampling controls,
 * strict finishReason == STOP enforcement, privacy-safe structured error handling,
 * RFC-compliant Retry-After / RetryInfo handling, free API key verification, and total deadline enforcement.
 */
class GeminiApiClient(
    private val transport: GeminiHttpTransport = UrlConnectionGeminiTransport(),
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val sleeper: suspend (Long) -> Unit = { delay(it) },
    private val baseEndpoint: String = DEFAULT_BASE_ENDPOINT
) {
    /**
     * Verifies API key validity via the non-billed `GET /v1beta/models?pageSize=1` endpoint.
     * Never misclassifies temporary 429, 5xx, or timeout failures as an invalid API key.
     */
    suspend fun verifyApiKey(
        apiKey: String,
        timeoutMs: Long = 10_000L
    ): GeminiKeyCheckResult {
        val url = "${baseEndpoint.trimEnd('/')}/models?pageSize=1"
        val budgetMs = timeoutMs.coerceIn(3_000L, 60_000L)
        return try {
            withTimeout(budgetMs) {
                val response = transport.execute(
                    GeminiHttpRequest(
                        method = "GET",
                        url = url,
                        apiKey = apiKey,
                        body = null,
                        connectTimeoutMs = budgetMs.toInt().coerceAtMost(10_000),
                        readTimeoutMs = budgetMs.toInt()
                    )
                )
                when (response.statusCode) {
                    in 200..299 -> GeminiKeyCheckResult(GeminiKeyCheckStatus.VALID, response.statusCode)
                    401, 403 -> GeminiKeyCheckResult(GeminiKeyCheckStatus.INVALID_KEY, response.statusCode)
                    429 -> GeminiKeyCheckResult(GeminiKeyCheckStatus.QUOTA_OR_RATE_LIMIT, response.statusCode)
                    in 500..599 -> GeminiKeyCheckResult(GeminiKeyCheckStatus.SERVER_UNAVAILABLE, response.statusCode)
                    else -> GeminiKeyCheckResult(GeminiKeyCheckStatus.UNKNOWN_ERROR, response.statusCode)
                }
            }
        } catch (ce: CancellationException) {
            if (ce is TimeoutCancellationException) {
                GeminiKeyCheckResult(GeminiKeyCheckStatus.NETWORK_OR_TIMEOUT, null)
            } else {
                throw ce
            }
        } catch (_: IOException) {
            GeminiKeyCheckResult(GeminiKeyCheckStatus.NETWORK_OR_TIMEOUT, null)
        } catch (_: Throwable) {
            GeminiKeyCheckResult(GeminiKeyCheckStatus.UNKNOWN_ERROR, null)
        }
    }

    /**
     * Tests generation on the selected model independently from API key authentication.
     * Uses safe minimal thinking (when supported) and an ample token cap so thinking overhead
     * does not cause spurious MAX_TOKENS failures.
     */
    suspend fun testModelGeneration(
        apiKey: String,
        config: ResolvedGeminiConfig
    ): Result<GeminiGenerateResult> {
        val caps = GeminiModelCapabilities.forModel(config.model)
        val safeThinking = if (caps.supportsThinkingLevel(GeminiThinkingLevel.MINIMAL)) {
            GeminiThinkingLevel.MINIMAL
        } else {
            null
        }
        val testConfig = config.copy(
            requestedThinkingLevel = safeThinking ?: GeminiThinkingLevel.DEFAULT,
            effectiveThinkingLevel = safeThinking,
            maxOutputTokens = maxOf(config.maxOutputTokens, 256),
            autoRetryEnabled = false
        )
        return generateContent(
            apiKey = apiKey,
            prompt = "Reply with only: OK",
            config = testConfig,
            showThinking = false
        )
    }

    suspend fun generateContent(
        apiKey: String,
        prompt: String,
        config: ResolvedGeminiConfig,
        showThinking: Boolean = false
    ): Result<GeminiGenerateResult> {
        val startMs = clockMs()
        val totalTimeoutMs = (config.timeoutSeconds.coerceIn(5, 60)) * 1000L
        val deadlineMs = startMs + totalTimeoutMs
        val requestJson = buildGenerateContentRequestJson(prompt, config, showThinking)
        val url = buildEndpointUrl(config.model)

        var attempt = 0
        val maxAttempts = if (config.autoRetryEnabled) 2 else 1

        return try {
            withTimeout(totalTimeoutMs) {
                while (true) {
                    attempt++
                    val remainingBeforeCall = (deadlineMs - clockMs()).coerceAtLeast(1L)
                    if (remainingBeforeCall <= 0L) {
                        return@withTimeout Result.failure(
                            GeminiApiException(
                                GeminiApiError(
                                    type = GeminiErrorType.TIMEOUT,
                                    userMessage = "Gemini request timed out. Original text preserved.",
                                    technicalDetail = "deadline_exceeded",
                                    attempts = attempt
                                )
                            )
                        )
                    }
                    val connectTimeout = remainingBeforeCall.toInt().coerceIn(1_000, 10_000)
                    val readTimeout = remainingBeforeCall.toInt().coerceAtLeast(1_000)
                    val httpRequest = GeminiHttpRequest(
                        method = "POST",
                        url = url,
                        apiKey = apiKey,
                        body = requestJson.toString(),
                        connectTimeoutMs = connectTimeout,
                        readTimeoutMs = readTimeout
                    )
                    val response = try {
                        transport.execute(httpRequest)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: SocketTimeoutException) {
                        val error = GeminiApiError(
                            type = GeminiErrorType.TIMEOUT,
                            userMessage = "Gemini request timed out. Original text preserved.",
                            technicalDetail = "socket_timeout",
                            attempts = attempt
                        )
                        // Do not auto-retry after network timeout to avoid potential double-billing.
                        return@withTimeout Result.failure(GeminiApiException(error))
                    } catch (_: UnknownHostException) {
                        return@withTimeout Result.failure(
                            GeminiApiException(
                                GeminiApiError(
                                    type = GeminiErrorType.NO_INTERNET,
                                    userMessage = "No internet connection or unable to reach Google Gemini.",
                                    technicalDetail = "unknown_host",
                                    attempts = attempt
                                )
                            )
                        )
                    } catch (_: ConnectException) {
                        return@withTimeout Result.failure(
                            GeminiApiException(
                                GeminiApiError(
                                    type = GeminiErrorType.NO_INTERNET,
                                    userMessage = "Unable to connect to Google Gemini.",
                                    technicalDetail = "connect_failed",
                                    attempts = attempt
                                )
                            )
                        )
                    } catch (_: IOException) {
                        return@withTimeout Result.failure(
                            GeminiApiException(
                                GeminiApiError(
                                    type = GeminiErrorType.NO_INTERNET,
                                    userMessage = "Network error while contacting Gemini.",
                                    technicalDetail = "io_error",
                                    attempts = attempt
                                )
                            )
                        )
                    } catch (_: Throwable) {
                        return@withTimeout Result.failure(
                            GeminiApiException(
                                GeminiApiError(
                                    type = GeminiErrorType.UNKNOWN,
                                    userMessage = "Unexpected Gemini error.",
                                    technicalDetail = "unexpected_transport_error",
                                    attempts = attempt
                                )
                            )
                        )
                    }

                    if (response.statusCode in 200..299) {
                        val durationMs = (clockMs() - startMs).coerceAtLeast(0L)
                        return@withTimeout parseSuccessResponse(
                            responseBody = response.body,
                            httpStatus = response.statusCode,
                            config = config,
                            showThinking = showThinking,
                            durationMs = durationMs,
                            timestampMs = clockMs(),
                            attempts = attempt
                        )
                    }

                    val apiError = mapHttpError(
                        statusCode = response.statusCode,
                        responseBody = response.body,
                        retryAfterHeader = response.retryAfterHeader,
                        nowMs = clockMs(),
                        attempts = attempt
                    )
                    if (attempt < maxAttempts && shouldRetry(apiError)) {
                        val retryDelay = computeRetryDelayMs(apiError)
                        val remainingForRetry = deadlineMs - clockMs()
                        // Only retry if delay <= 3s AND enough time remains for the retry call itself.
                        if (retryDelay != null && retryDelay + MIN_RETRY_CALL_BUDGET_MS <= remainingForRetry) {
                            sleeper(retryDelay)
                            continue
                        }
                    }
                    return@withTimeout Result.failure(GeminiApiException(apiError))
                }
                @Suppress("UNREACHABLE_CODE")
                Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.UNKNOWN,
                            userMessage = "Unexpected Gemini error.",
                            technicalDetail = "loop_exit",
                            attempts = attempt
                        )
                    )
                )
            }
        } catch (_: TimeoutCancellationException) {
            Result.failure(
                GeminiApiException(
                    GeminiApiError(
                        type = GeminiErrorType.TIMEOUT,
                        userMessage = "Gemini request timed out. Original text preserved.",
                        technicalDetail = "total_timeout_exceeded",
                        attempts = attempt.coerceAtLeast(1)
                    )
                )
            )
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
        customKeyIndex = config.customKeyIndex,
        model = config.model,
        requestedThinkingLevel = config.requestedThinkingLevel.apiValue ?: "DEFAULT",
        sentThinkingLevel = config.effectiveThinkingLevel?.apiValue,
        durationMs = durationMs.coerceAtLeast(0L),
        httpStatus = error.httpStatus,
        promptTokens = null,
        outputTokens = null,
        thoughtsTokens = null,
        totalTokens = null,
        finishReason = error.finishReason,
        attempts = error.attempts,
        errorCategory = error.type.name,
        isSuccess = false
    )

    companion object {
        const val DEFAULT_BASE_ENDPOINT = "https://generativelanguage.googleapis.com/v1beta"
        private const val DEFAULT_RETRY_DELAY_MS = 1_000L
        const val MAX_AUTO_RETRY_DELAY_MS = 3_000L
        private const val MIN_RETRY_CALL_BUDGET_MS = 1_500L

        private val SAFE_ENUM_TOKEN = Regex("^[A-Z][A-Z0-9_]{0,39}$")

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

        private val KNOWN_GRPC_STATUSES = setOf(
            "INVALID_ARGUMENT",
            "UNAUTHENTICATED",
            "PERMISSION_DENIED",
            "NOT_FOUND",
            "RESOURCE_EXHAUSTED",
            "FAILED_PRECONDITION",
            "ABORTED",
            "INTERNAL",
            "UNAVAILABLE",
            "DEADLINE_EXCEEDED"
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
            attempts: Int = 1
        ): Result<GeminiGenerateResult> {
            val root = try {
                JSONObject(responseBody)
            } catch (_: JSONException) {
                // Never include JSONException.message because Android's JSONTokener can embed raw payload text.
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.INVALID_JSON,
                            userMessage = "Invalid JSON response from Gemini API.",
                            technicalDetail = "response_json_parse_error",
                            httpStatus = httpStatus,
                            attempts = attempts
                        )
                    )
                )
            }

            val usage = root.optJSONObject("usageMetadata")
            val promptTokens = usage?.optIntOrNull("promptTokenCount")
            val outputTokens = usage?.optIntOrNull("candidatesTokenCount")
            val thoughtsTokens = usage?.optIntOrNull("thoughtsTokenCount")
            val totalTokens = usage?.optIntOrNull("totalTokenCount")

            val promptFeedback = root.optJSONObject("promptFeedback")
            val rawBlockReason = promptFeedback?.optStringOrNull("blockReason")
            val blockReason = sanitizeEnumToken(rawBlockReason)
            if (blockReason != null && blockReason != "BLOCK_REASON_UNSPECIFIED") {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.SAFETY_BLOCKED,
                            userMessage = "Response blocked by Gemini safety filters ($blockReason).",
                            technicalDetail = "prompt_blocked:$blockReason",
                            httpStatus = httpStatus,
                            blockReason = blockReason,
                            attempts = attempts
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
                            technicalDetail = "no_candidates",
                            httpStatus = httpStatus,
                            attempts = attempts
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
                            technicalDetail = "invalid_candidate_0",
                            httpStatus = httpStatus,
                            attempts = attempts
                        )
                    )
                )

            val rawFinishReason = firstCandidate.optStringOrNull("finishReason")
            val finishReason = sanitizeEnumToken(rawFinishReason)

            if (finishReason == null) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.INCOMPLETE_RESPONSE,
                            userMessage = "Gemini response did not finish normally (missing finishReason). Original text preserved.",
                            technicalDetail = "finish_reason_missing",
                            httpStatus = httpStatus,
                            finishReason = "MISSING",
                            attempts = attempts
                        )
                    )
                )
            }

            if (finishReason in SAFETY_FINISH_REASONS) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.SAFETY_BLOCKED,
                            userMessage = "Response blocked by Gemini safety filters ($finishReason).",
                            technicalDetail = "finish_reason:$finishReason",
                            httpStatus = httpStatus,
                            finishReason = finishReason,
                            attempts = attempts
                        )
                    )
                )
            }

            if (finishReason == "MAX_TOKENS") {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.MAX_TOKENS_TRUNCATED,
                            userMessage = "Response truncated (max output tokens reached). Original text preserved.",
                            technicalDetail = "finish_reason:MAX_TOKENS",
                            httpStatus = httpStatus,
                            finishReason = finishReason,
                            attempts = attempts
                        )
                    )
                )
            }

            // Strictly accept only complete STOP responses so partial/incomplete text never overwrites user input.
            if (finishReason != "STOP") {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.INCOMPLETE_RESPONSE,
                            userMessage = "Gemini response stopped unexpectedly ($finishReason). Original text preserved.",
                            technicalDetail = "finish_reason:$finishReason",
                            httpStatus = httpStatus,
                            finishReason = finishReason,
                            attempts = attempts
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
                    val partText = part.optStringOrNull("text") ?: continue
                    if (partText.isEmpty()) continue
                    val isThought = part.optBoolean("thought", false)
                    if (isThought) {
                        thoughtParts.add(partText)
                    } else {
                        answerParts.add(partText)
                    }
                }
            }

            var answerText = answerParts.joinToString("").trim()
            if (!showThinking && answerText.isNotEmpty()) {
                answerText = stripStrayThinkingTags(answerText)
            }

            // Never allow thought-only output to replace original text, even when showThinking == true.
            if (answerText.isBlank()) {
                return Result.failure(
                    GeminiApiException(
                        GeminiApiError(
                            type = GeminiErrorType.EMPTY_RESPONSE,
                            userMessage = "Empty response from Gemini API.",
                            technicalDetail = if (thoughtParts.isNotEmpty()) "thought_only_response" else "empty_parts",
                            httpStatus = httpStatus,
                            finishReason = finishReason,
                            attempts = attempts
                        )
                    )
                )
            }

            val thoughtsText = thoughtParts.joinToString("").trim().ifEmpty { null }
            val finalOutput = if (showThinking && thoughtsText != null) {
                "$thoughtsText\n\n$answerText"
            } else {
                answerText
            }

            val stats = GeminiRequestStats(
                timestampMs = timestampMs,
                customKeyIndex = config.customKeyIndex,
                model = config.model,
                requestedThinkingLevel = config.requestedThinkingLevel.apiValue ?: "DEFAULT",
                sentThinkingLevel = config.effectiveThinkingLevel?.apiValue,
                durationMs = durationMs,
                httpStatus = httpStatus,
                promptTokens = promptTokens,
                outputTokens = outputTokens,
                thoughtsTokens = thoughtsTokens,
                totalTokens = totalTokens,
                finishReason = finishReason,
                attempts = attempts,
                errorCategory = null,
                isSuccess = true
            )

            return Result.success(
                GeminiGenerateResult(
                    text = finalOutput,
                    thoughts = thoughtsText,
                    stats = stats
                )
            )
        }

        internal fun mapHttpError(
            statusCode: Int,
            responseBody: String,
            retryAfterHeader: String? = null,
            nowMs: Long = System.currentTimeMillis(),
            attempts: Int = 1
        ): GeminiApiError {
            val parsed = parseStructuredErrorMetadata(responseBody)
            val headerDelayMs = parseRetryAfterHeaderMs(retryAfterHeader, nowMs)
            val retryDelayMs = maxOfNullable(headerDelayMs, parsed.retryDelayMs)
            val safeDetail = buildString {
                append("http_").append(statusCode)
                if (parsed.grpcStatus != null) append(":").append(parsed.grpcStatus)
                if (parsed.quotaCategory != null) append(":").append(parsed.quotaCategory.name)
            }

            return when (statusCode) {
                400 -> GeminiApiError(
                    type = GeminiErrorType.BAD_REQUEST_400,
                    userMessage = "Invalid request or unsupported Gemini parameter (HTTP 400).",
                    technicalDetail = safeDetail,
                    httpStatus = statusCode,
                    errorCode = parsed.grpcStatus,
                    attempts = attempts
                )
                401, 403 -> GeminiApiError(
                    type = GeminiErrorType.AUTH_401_403,
                    userMessage = "Gemini API key invalid or access denied (HTTP $statusCode).",
                    technicalDetail = safeDetail,
                    httpStatus = statusCode,
                    errorCode = parsed.grpcStatus,
                    attempts = attempts
                )
                404 -> GeminiApiError(
                    type = GeminiErrorType.MODEL_NOT_FOUND_404,
                    userMessage = "Gemini model not found or unavailable (HTTP 404).",
                    technicalDetail = safeDetail,
                    httpStatus = statusCode,
                    errorCode = parsed.grpcStatus,
                    attempts = attempts
                )
                429 -> {
                    val category = parsed.quotaCategory ?: GeminiQuotaCategory.UNSPECIFIED
                    val waitSuffix = retryDelayMs?.let { " Retry after ${(it + 999L) / 1000L}s." }.orEmpty()
                    when (category) {
                        GeminiQuotaCategory.RPD -> GeminiApiError(
                            type = GeminiErrorType.DAILY_QUOTA_EXHAUSTED,
                            userMessage = "Daily Gemini API quota exhausted (HTTP 429).$waitSuffix",
                            technicalDetail = safeDetail,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs,
                            quotaCategory = category,
                            errorCode = parsed.grpcStatus,
                            attempts = attempts
                        )
                        GeminiQuotaCategory.UNAVAILABLE_OR_ZERO -> GeminiApiError(
                            type = GeminiErrorType.QUOTA_UNAVAILABLE,
                            userMessage = "Gemini API quota unavailable or disabled for this model (HTTP 429).",
                            technicalDetail = safeDetail,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs,
                            quotaCategory = category,
                            errorCode = parsed.grpcStatus,
                            attempts = attempts
                        )
                        GeminiQuotaCategory.RPM -> GeminiApiError(
                            type = GeminiErrorType.RATE_LIMIT_429,
                            userMessage = "Gemini requests-per-minute limit reached (HTTP 429).$waitSuffix",
                            technicalDetail = safeDetail,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs,
                            quotaCategory = category,
                            errorCode = parsed.grpcStatus,
                            attempts = attempts
                        )
                        GeminiQuotaCategory.TPM -> GeminiApiError(
                            type = GeminiErrorType.RATE_LIMIT_429,
                            userMessage = "Gemini tokens-per-minute limit reached (HTTP 429).$waitSuffix",
                            technicalDetail = safeDetail,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs,
                            quotaCategory = category,
                            errorCode = parsed.grpcStatus,
                            attempts = attempts
                        )
                        GeminiQuotaCategory.UNSPECIFIED -> GeminiApiError(
                            type = GeminiErrorType.RATE_LIMIT_429,
                            userMessage = "Gemini API rate or quota limit exceeded (HTTP 429).$waitSuffix",
                            technicalDetail = safeDetail,
                            httpStatus = statusCode,
                            retryDelayMs = retryDelayMs,
                            quotaCategory = category,
                            errorCode = parsed.grpcStatus,
                            attempts = attempts
                        )
                    }
                }
                in 500..599 -> {
                    val waitSuffix = retryDelayMs?.let { " Retry after ${(it + 999L) / 1000L}s." }.orEmpty()
                    GeminiApiError(
                        type = GeminiErrorType.SERVER_ERROR_5XX,
                        userMessage = "Gemini server temporarily unavailable (HTTP $statusCode).$waitSuffix",
                        technicalDetail = safeDetail,
                        httpStatus = statusCode,
                        retryDelayMs = retryDelayMs,
                        errorCode = parsed.grpcStatus,
                        attempts = attempts
                    )
                }
                else -> GeminiApiError(
                    type = GeminiErrorType.UNKNOWN,
                    userMessage = "Gemini API error (HTTP $statusCode).",
                    technicalDetail = safeDetail,
                    httpStatus = statusCode,
                    retryDelayMs = retryDelayMs,
                    errorCode = parsed.grpcStatus,
                    attempts = attempts
                )
            }
        }

        internal fun shouldRetry(error: GeminiApiError): Boolean = when (error.type) {
            GeminiErrorType.SERVER_ERROR_5XX -> error.httpStatus in setOf(500, 502, 503, 504)
            GeminiErrorType.RATE_LIMIT_429 -> error.quotaCategory != GeminiQuotaCategory.RPD &&
                error.quotaCategory != GeminiQuotaCategory.UNAVAILABLE_OR_ZERO
            GeminiErrorType.DAILY_QUOTA_EXHAUSTED,
            GeminiErrorType.QUOTA_UNAVAILABLE,
            GeminiErrorType.TIMEOUT,
            GeminiErrorType.BAD_REQUEST_400,
            GeminiErrorType.AUTH_401_403,
            GeminiErrorType.MODEL_NOT_FOUND_404,
            GeminiErrorType.NO_INTERNET,
            GeminiErrorType.EMPTY_RESPONSE,
            GeminiErrorType.INVALID_JSON,
            GeminiErrorType.SAFETY_BLOCKED,
            GeminiErrorType.MAX_TOKENS_TRUNCATED,
            GeminiErrorType.INCOMPLETE_RESPONSE,
            GeminiErrorType.UNKNOWN -> false
        }

        /**
         * Returns the exact delay to sleep before retrying, or null when auto-retry must be skipped
         * because the server requested waiting longer than [MAX_AUTO_RETRY_DELAY_MS] (3 seconds).
         * Never retries earlier than the server's required delay.
         */
        internal fun computeRetryDelayMs(error: GeminiApiError): Long? {
            val serverDelay = error.retryDelayMs ?: return DEFAULT_RETRY_DELAY_MS
            if (serverDelay > MAX_AUTO_RETRY_DELAY_MS) return null
            return serverDelay.coerceAtLeast(0L)
        }

        internal fun sanitizeForLog(text: String?, apiKey: String): String? {
            if (text.isNullOrBlank()) return null
            var cleaned = text.trim()
            if (apiKey.isNotBlank()) {
                cleaned = cleaned.replace(apiKey, "[REDACTED]")
            }
            cleaned = cleaned.replace(Regex("AIza[0-9A-Za-z\\-_]{20,}"), "[REDACTED]")
            cleaned = cleaned.replace(Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
            return cleaned.take(120)
        }

        internal fun sanitizeEnumToken(raw: String?): String? {
            val upper = raw?.trim()?.uppercase(Locale.US) ?: return null
            return upper.takeIf { SAFE_ENUM_TOKEN.matches(it) }
        }

        private data class StructuredErrorMetadata(
            val grpcStatus: String?,
            val retryDelayMs: Long?,
            val quotaCategory: GeminiQuotaCategory?
        )

        private fun parseStructuredErrorMetadata(body: String): StructuredErrorMetadata {
            if (body.isBlank()) return StructuredErrorMetadata(null, null, null)
            return try {
                val root = JSONObject(body)
                val errObj = root.optJSONObject("error") ?: return StructuredErrorMetadata(null, null, null)
                val rawStatus = errObj.optStringOrNull("status")?.uppercase(Locale.US)
                val grpcStatus = rawStatus?.takeIf { it in KNOWN_GRPC_STATUSES }

                var maxRetryDelayMs: Long? = null
                var quotaCategory: GeminiQuotaCategory? = null

                val details = errObj.optJSONArray("details")
                if (details != null) {
                    for (i in 0 until details.length()) {
                        val item = details.optJSONObject(i) ?: continue
                        val type = item.optStringOrNull("@type").orEmpty()

                        if (type.endsWith("google.rpc.RetryInfo")) {
                            val delayMs = parseProtoDurationMs(item.optStringOrNull("retryDelay"))
                            maxRetryDelayMs = maxOfNullable(maxRetryDelayMs, delayMs)
                        } else if (type.endsWith("google.rpc.QuotaFailure")) {
                            val detected = classifyQuotaFailure(item)
                            quotaCategory = mergeQuotaCategory(quotaCategory, detected)
                        }
                    }
                }

                // Only if no structured QuotaFailure was present, inspect safe structural quota tokens in error.message
                // without ever storing or re-emitting error.message and without relying on the word "billing".
                if (quotaCategory == null) {
                    val msg = errObj.optStringOrNull("message")
                    quotaCategory = classifyFromFallbackMessage(msg)
                }

                StructuredErrorMetadata(grpcStatus, maxRetryDelayMs, quotaCategory)
            } catch (_: Throwable) {
                StructuredErrorMetadata(null, null, null)
            }
        }

        private fun classifyQuotaFailure(quotaFailureObj: JSONObject): GeminiQuotaCategory? {
            val violations = quotaFailureObj.optJSONArray("violations") ?: return null
            var result: GeminiQuotaCategory? = null
            for (i in 0 until violations.length()) {
                val v = violations.optJSONObject(i) ?: continue
                val quotaId = v.optStringOrNull("quotaId").orEmpty().lowercase(Locale.US)
                val quotaMetric = v.optStringOrNull("quotaMetric").orEmpty().lowercase(Locale.US)
                val description = v.optStringOrNull("description").orEmpty().lowercase(Locale.US)
                val quotaValue = v.optStringOrNull("quotaValue")?.trim()
                val dims = v.optJSONObject("quotaDimensions")
                val dimsText = dims?.toString()?.lowercase(Locale.US).orEmpty()
                val combined = "$quotaId $quotaMetric $description $dimsText"

                val category = when {
                    quotaValue == "0" || combined.contains("limit: 0") || combined.contains("limit=0") ->
                        GeminiQuotaCategory.UNAVAILABLE_OR_ZERO
                    combined.contains("perday") || combined.contains("per_day") || combined.contains("per day") ||
                        combined.contains("requestsperday") || combined.contains("rpd") ->
                        GeminiQuotaCategory.RPD
                    (combined.contains("token") && (combined.contains("perminute") || combined.contains("per_minute") || combined.contains("per minute"))) ||
                        combined.contains("tokensperminute") || combined.contains("tpm") ->
                        GeminiQuotaCategory.TPM
                    combined.contains("perminute") || combined.contains("per_minute") || combined.contains("per minute") ||
                        combined.contains("requestsperminute") || combined.contains("rpm") ->
                        GeminiQuotaCategory.RPM
                    else -> GeminiQuotaCategory.UNSPECIFIED
                }
                result = mergeQuotaCategory(result, category)
            }
            return result
        }

        private fun classifyFromFallbackMessage(message: String?): GeminiQuotaCategory? {
            if (message.isNullOrBlank()) return null
            val lower = message.lowercase(Locale.US)
            return when {
                lower.contains("generate_requests_per_model_per_day") ||
                    lower.contains("generaterequestsperday") ||
                    lower.contains("requests per day") -> GeminiQuotaCategory.RPD
                lower.contains("tokens per minute") || lower.contains("input_token_count") ||
                    lower.contains("tokensperminute") -> GeminiQuotaCategory.TPM
                lower.contains("requests per minute") || lower.contains("requestsperminute") ->
                    GeminiQuotaCategory.RPM
                else -> null
            }
        }

        private fun mergeQuotaCategory(a: GeminiQuotaCategory?, b: GeminiQuotaCategory?): GeminiQuotaCategory? {
            if (a == null) return b
            if (b == null) return a
            // Priority: RPD / UNAVAILABLE_OR_ZERO > TPM / RPM > UNSPECIFIED
            fun rank(c: GeminiQuotaCategory) = when (c) {
                GeminiQuotaCategory.RPD -> 4
                GeminiQuotaCategory.UNAVAILABLE_OR_ZERO -> 3
                GeminiQuotaCategory.TPM -> 2
                GeminiQuotaCategory.RPM -> 2
                GeminiQuotaCategory.UNSPECIFIED -> 1
            }
            return if (rank(b) > rank(a)) b else a
        }

        internal fun parseRetryAfterHeaderMs(header: String?, nowMs: Long = System.currentTimeMillis()): Long? {
            val trimmed = header?.trim() ?: return null
            if (trimmed.isEmpty()) return null
            // 1. Delta-seconds format (e.g. "45" or "2.5")
            trimmed.toDoubleOrNull()?.let { seconds ->
                if (seconds >= 0.0 && !seconds.isNaN() && !seconds.isInfinite()) {
                    return (seconds * 1000.0).toLong()
                }
                return null
            }
            // 2. HTTP-date format (RFC 9110 IMF-fixdate / RFC 850 / asctime)
            val patterns = listOf(
                "EEE, dd MMM yyyy HH:mm:ss zzz",
                "EEEE, dd-MMM-yy HH:mm:ss zzz",
                "EEE MMM d HH:mm:ss yyyy"
            )
            for (pattern in patterns) {
                val parsed = runCatching {
                    val sdf = SimpleDateFormat(pattern, Locale.US)
                    sdf.timeZone = TimeZone.getTimeZone("GMT")
                    sdf.isLenient = false
                    sdf.parse(trimmed)?.time
                }.getOrNull()
                if (parsed != null) {
                    return (parsed - nowMs).coerceAtLeast(0L)
                }
            }
            return null
        }

        internal fun parseProtoDurationMs(duration: String?): Long? {
            val trimmed = duration?.trim() ?: return null
            if (!trimmed.endsWith("s")) return null
            val seconds = trimmed.removeSuffix("s").toDoubleOrNull() ?: return null
            if (seconds < 0.0 || seconds.isNaN() || seconds.isInfinite()) return null
            return (seconds * 1000.0).toLong()
        }

        private fun maxOfNullable(a: Long?, b: Long?): Long? = when {
            a == null -> b
            b == null -> a
            else -> maxOf(a, b)
        }

        private fun stripStrayThinkingTags(text: String): String = text
            .replace(Regex("<think>[\\s\\S]*?(?:</think>|$)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<thinking>[\\s\\S]*?(?:</thinking>|$)", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<thought>[\\s\\S]*?(?:</thought>|$)", RegexOption.IGNORE_CASE), "")
            .trim()

        private fun JSONObject.optIntOrNull(key: String): Int? =
            if (has(key) && !isNull(key)) (opt(key) as? Number)?.toInt() else null

        private fun JSONObject.optStringOrNull(key: String): String? =
            if (has(key) && !isNull(key)) opt(key) as? String else null
    }
}
