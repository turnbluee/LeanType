/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.SocketTimeoutException
import java.net.UnknownHostException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiApiClientTest {

    private class FakeTransport(
        private val handler: suspend (Int, GeminiHttpRequest) -> GeminiHttpResponse
    ) : GeminiHttpTransport {
        val requests = mutableListOf<GeminiHttpRequest>()
        override suspend fun execute(request: GeminiHttpRequest): GeminiHttpResponse {
            requests.add(request)
            return handler(requests.size, request)
        }
    }

    private fun baseConfig(
        model: String = "gemini-helium",
        thinking: GeminiThinkingLevel? = GeminiThinkingLevel.MINIMAL,
        maxTokens: Int = 1024,
        temperature: Float? = null,
        topK: Int? = null,
        topP: Float? = null,
        timeoutSeconds: Int = 15,
        autoRetry: Boolean = false,
        diagnostics: Boolean = false
    ) = ResolvedGeminiConfig(
        model = model,
        requestedThinkingLevel = thinking ?: GeminiThinkingLevel.DEFAULT,
        effectiveThinkingLevel = thinking,
        maxOutputTokens = maxTokens,
        temperature = temperature,
        topK = topK,
        topP = topP,
        timeoutSeconds = timeoutSeconds,
        autoRetryEnabled = autoRetry,
        diagnosticsEnabled = diagnostics
    )

    @Test
    fun requestJsonIncludesThinkingLevelAndOmitsNullSamplingParams() {
        val cfg = baseConfig(model = "gemini-helium", thinking = GeminiThinkingLevel.MINIMAL, maxTokens = 512)
        val json = GeminiApiClient.buildGenerateContentRequestJson("исправь текст", cfg, showThinking = false)

        val gen = json.getJSONObject("generationConfig")
        assertEquals(512, gen.getInt("maxOutputTokens"))
        assertFalse(gen.has("temperature"))
        assertFalse(gen.has("topK"))
        assertFalse(gen.has("topP"))
        assertTrue(gen.has("thinkingConfig"))
        assertEquals("MINIMAL", gen.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertFalse(gen.getJSONObject("thinkingConfig").has("includeThoughts"))

        val xhighCfg = baseConfig(model = "gemini-helium", thinking = GeminiThinkingLevel.XHIGH, maxTokens = 2048)
        val xhighJson = GeminiApiClient.buildGenerateContentRequestJson("объясни", xhighCfg)
        assertEquals("XHIGH", xhighJson.getJSONObject("generationConfig").getJSONObject("thinkingConfig").getString("thinkingLevel"))

        val client = GeminiApiClient()
        val url = client.buildEndpointUrl("gemini-helium")
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-helium:generateContent", url)
        assertFalse(url.contains("key="))
    }

    @Test
    fun requestJsonOmitsThinkingConfigWhenDefault_andIncludesExplicitSamplingParams() {
        val cfg = baseConfig(
            model = "gemini-3.1-flash-lite",
            thinking = null,
            maxTokens = 1024,
            temperature = 0.2f,
            topK = 40,
            topP = 0.9f
        )
        val json = GeminiApiClient.buildGenerateContentRequestJson("проверь", cfg, showThinking = false)
        val gen = json.getJSONObject("generationConfig")

        assertFalse("thinkingConfig must be omitted for Default", gen.has("thinkingConfig"))
        assertEquals(0.2, gen.getDouble("temperature"), 0.001)
        assertEquals(40, gen.getInt("topK"))
        assertEquals(0.9, gen.getDouble("topP"), 0.001)
        assertEquals(1024, gen.getInt("maxOutputTokens"))
    }

    @Test
    fun responseExcludesThoughtPartsWhenShowThinkingFalse_andCapturesTokenStats() = runBlocking {
        val mockBody = """
            {
              "candidates": [{
                "content": {
                  "role": "model",
                  "parts": [
                    {"text": "Internal reasoning: check spelling of вряд ли", "thought": true},
                    {"text": "вряд ли"}
                  ]
                },
                "finishReason": "STOP"
              }],
              "usageMetadata": {
                "promptTokenCount": 110,
                "candidatesTokenCount": 6,
                "thoughtsTokenCount": 42
              }
            }
        """.trimIndent()

        var now = 1000L
        val transport = FakeTransport { _, req ->
            assertEquals("POST", req.method)
            assertEquals("secret-test-key-123", req.apiKey)
            assertFalse(req.url.contains("secret-test-key-123"))
            now += 430L
            GeminiHttpResponse(200, mockBody)
        }
        val client = GeminiApiClient(transport = transport, clockMs = { now })

        val result = client.generateContent("secret-test-key-123", "врядли", baseConfig(), showThinking = false)
        assertTrue(result.isSuccess)
        val value = result.getOrThrow()
        assertEquals("вряд ли", value.text)
        assertFalse(value.text.contains("Internal reasoning"))
        assertEquals("gemini-helium", value.stats.model)
        assertEquals("MINIMAL", value.stats.sentThinkingLevel)
        assertEquals(430L, value.stats.durationMs)
        assertEquals(200, value.stats.httpStatus)
        assertEquals(110, value.stats.promptTokens)
        assertEquals(6, value.stats.outputTokens)
        assertEquals(42, value.stats.thoughtsTokens)
        assertEquals("STOP", value.stats.finishReason)
        assertTrue(value.stats.isSuccess)
    }

    @Test
    fun showThinkingIncludesThoughtsIndependentlyOfThinkingLevel() = runBlocking {
        val mockBody = """
            {
              "candidates": [{
                "content": {
                  "parts": [
                    {"text": "Step 1: analyze rule", "thought": true},
                    {"text": "Пишется раздельно."}
                  ]
                },
                "finishReason": "STOP"
              }]
            }
        """.trimIndent()
        val transport = FakeTransport { _, _ -> GeminiHttpResponse(200, mockBody) }
        val client = GeminiApiClient(transport = transport)

        val result = client.generateContent("k", "врядли", baseConfig(thinking = null), showThinking = true)
        assertTrue(result.isSuccess)
        val text = result.getOrThrow().text
        assertTrue(text.contains("Step 1: analyze rule"))
        assertTrue(text.contains("Пишется раздельно."))
    }

    @Test
    fun confidentialTextMarkerNeverLeaksInMalformedJsonOrHttpErrors() = runBlocking {
        val marker = "CONFIDENTIAL_USER_CHAT_MARKER_88421"
        val badJsonClient = GeminiApiClient(FakeTransport { _, _ ->
            GeminiHttpResponse(200, """{"candidates": [{"content": {"parts": [{"text": "$marker""")
        })
        val badJsonEx = badJsonClient.generateContent("k", marker, baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.INVALID_JSON, badJsonEx.apiError.type)
        assertFalse(badJsonEx.apiError.userMessage.contains(marker))
        assertFalse((badJsonEx.apiError.technicalDetail ?: "").contains(marker))
        assertFalse((badJsonEx.message ?: "").contains(marker))
        assertNull(badJsonEx.cause)

        val http400Client = GeminiApiClient(FakeTransport { _, _ ->
            GeminiHttpResponse(400, """{"error":{"status":"INVALID_ARGUMENT","message":"Rejected input: $marker"}}""")
        })
        val http400Ex = http400Client.generateContent("k", marker, baseConfig()).exceptionOrNull() as GeminiApiException
        assertFalse(http400Ex.apiError.userMessage.contains(marker))
        assertFalse((http400Ex.apiError.technicalDetail ?: "").contains(marker))
        assertFalse((http400Ex.message ?: "").contains(marker))
    }

    @Test
    fun nonStopAndMissingFinishReasonsPreserveOriginalText() = runBlocking {
        val nonStopReasons = listOf(
            "MAX_TOKENS" to GeminiErrorType.MAX_TOKENS_TRUNCATED,
            "OTHER" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "LANGUAGE" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "CONTINUATION" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "MALFORMED_FUNCTION_CALL" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "UNEXPECTED_TOOL_CALL" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "UNKNOWN_FUTURE_REASON" to GeminiErrorType.INCOMPLETE_RESPONSE,
            "SAFETY" to GeminiErrorType.SAFETY_BLOCKED,
            "RECITATION" to GeminiErrorType.SAFETY_BLOCKED,
            "BLOCKLIST" to GeminiErrorType.SAFETY_BLOCKED,
            "PROHIBITED_CONTENT" to GeminiErrorType.SAFETY_BLOCKED,
            "SPII" to GeminiErrorType.SAFETY_BLOCKED
        )
        for ((reason, expectedType) in nonStopReasons) {
            val body = """{"candidates":[{"content":{"parts":[{"text":"partial"}]},"finishReason":"$reason"}]}"""
            val client = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, body) })
            val res = client.generateContent("k", "orig", baseConfig())
            assertTrue("Expected failure for $reason", res.isFailure)
            val ex = res.exceptionOrNull() as GeminiApiException
            assertEquals("Wrong error type for $reason", expectedType, ex.apiError.type)
            assertEquals(reason, ex.apiError.finishReason)
        }

        val missingBody = """{"candidates":[{"content":{"parts":[{"text":"partial"}]}}]}"""
        val missingClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, missingBody) })
        val missingEx = missingClient.generateContent("k", "orig", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.INCOMPLETE_RESPONSE, missingEx.apiError.type)
        assertEquals("MISSING", missingEx.apiError.finishReason)
    }

    @Test
    fun thoughtOnlyAndNonStringTextPartsNeverReplaceOriginalText() = runBlocking {
        val thoughtOnlyBody = """
            {"candidates":[{"content":{"parts":[{"text":"Only internal thought","thought":true}]},"finishReason":"STOP"}]}
        """.trimIndent()
        val thoughtClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, thoughtOnlyBody) })
        assertTrue(thoughtClient.generateContent("k", "orig", baseConfig(), showThinking = false).isFailure)
        assertTrue(thoughtClient.generateContent("k", "orig", baseConfig(), showThinking = true).isFailure)

        val nonStringBody = """
            {"candidates":[{"content":{"parts":[{"text":12345}]},"finishReason":"STOP"}]}
        """.trimIndent()
        val nonStringClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, nonStringBody) })
        val nonStringEx = nonStringClient.generateContent("k", "orig", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.EMPTY_RESPONSE, nonStringEx.apiError.type)
    }

    @Test
    fun quotaClassificationHandlesRealisticGoogleQuotaFailureAndNeverMisclassifiesBillingWord() {
        // 1. RPM limit whose message contains the word "billing" — MUST be RPM, NOT daily quota!
        val rpmWithBillingJson = """
            {
              "error": {
                "code": 429,
                "status": "RESOURCE_EXHAUSTED",
                "message": "You exceeded your current quota, please check your plan and billing details.",
                "details": [
                  {
                    "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                    "violations": [
                      {
                        "quotaMetric": "generativelanguage.googleapis.com/generate_content_requests",
                        "quotaId": "GenerateRequestsPerMinutePerProjectPerModel",
                        "quotaDimensions": {"location": "global", "model": "gemini-helium"},
                        "quotaValue": "60"
                      }
                    ]
                  },
                  {
                    "@type": "type.googleapis.com/google.rpc.RetryInfo",
                    "retryDelay": "2s"
                  }
                ]
              }
            }
        """.trimIndent()
        val rpmErr = GeminiApiClient.mapHttpError(429, rpmWithBillingJson)
        assertEquals(GeminiErrorType.RATE_LIMIT_429, rpmErr.type)
        assertEquals(GeminiQuotaCategory.RPM, rpmErr.quotaCategory)
        assertEquals(2000L, rpmErr.retryDelayMs)

        // 2. TPM limit
        val tpmJson = """
            {
              "error": {
                "status": "RESOURCE_EXHAUSTED",
                "details": [{
                  "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                  "violations": [{"quotaId": "GenerateContentInputTokensPerModelPerMinute", "quotaValue": "1000000"}]
                }]
              }
            }
        """.trimIndent()
        val tpmErr = GeminiApiClient.mapHttpError(429, tpmJson)
        assertEquals(GeminiErrorType.RATE_LIMIT_429, tpmErr.type)
        assertEquals(GeminiQuotaCategory.TPM, tpmErr.quotaCategory)

        // 3. RPD (daily) limit
        val rpdJson = """
            {
              "error": {
                "status": "RESOURCE_EXHAUSTED",
                "details": [{
                  "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                  "violations": [{"quotaId": "GenerateRequestsPerDayPerProjectPerModel-FreeTier", "quotaValue": "100"}]
                }]
              }
            }
        """.trimIndent()
        val rpdErr = GeminiApiClient.mapHttpError(429, rpdJson)
        assertEquals(GeminiErrorType.DAILY_QUOTA_EXHAUSTED, rpdErr.type)
        assertEquals(GeminiQuotaCategory.RPD, rpdErr.quotaCategory)

        // 4. Zero / unavailable quota (distinct from daily exhaustion)
        val zeroJson = """
            {
              "error": {
                "status": "RESOURCE_EXHAUSTED",
                "details": [{
                  "@type": "type.googleapis.com/google.rpc.QuotaFailure",
                  "violations": [{"quotaId": "GenerateRequestsPerMinutePerProjectPerModel-FreeTier", "quotaValue": "0"}]
                }]
              }
            }
        """.trimIndent()
        val zeroErr = GeminiApiClient.mapHttpError(429, zeroJson)
        assertEquals(GeminiErrorType.QUOTA_UNAVAILABLE, zeroErr.type)
        assertEquals(GeminiQuotaCategory.UNAVAILABLE_OR_ZERO, zeroErr.quotaCategory)

        // 5. Generic 429 with "billing" word and no QuotaFailure -> neutral UNSPECIFIED, never false RPD
        val genericBillingJson = """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Please check your billing plan."}}"""
        val genericErr = GeminiApiClient.mapHttpError(429, genericBillingJson)
        assertEquals(GeminiErrorType.RATE_LIMIT_429, genericErr.type)
        assertEquals(GeminiQuotaCategory.UNSPECIFIED, genericErr.quotaCategory)
    }

    @Test
    fun retryDelaysRespectServerMinimumsFor1_3_15_45_60SecondsAndHttpDate() = runBlocking {
        // Helper to test a single delay scenario
        suspend fun runWithDelay(header: String?, retryInfo: String?): Pair<Int, List<Long>> {
            val sleeps = mutableListOf<Long>()
            val body = if (retryInfo != null) {
                """{"error":{"status":"UNAVAILABLE","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"$retryInfo"}]}}"""
            } else {
                """{"error":{"status":"UNAVAILABLE"}}"""
            }
            val transport = FakeTransport { attempt, _ ->
                if (attempt == 1) GeminiHttpResponse(503, body, retryAfterHeader = header)
                else GeminiHttpResponse(200, """{"candidates":[{"content":{"parts":[{"text":"ок"}]},"finishReason":"STOP"}]}""")
            }
            val client = GeminiApiClient(transport = transport, sleeper = { sleeps.add(it) })
            client.generateContent("k", "test", baseConfig(autoRetry = true))
            return transport.requests.size to sleeps
        }

        // 1s -> auto-retries after exact 1000 ms
        assertEquals(2 to listOf(1000L), runWithDelay("1", null))
        // 3s -> boundary: auto-retries after exact 3000 ms
        assertEquals(2 to listOf(3000L), runWithDelay(null, "3s"))
        // 15s, 45s, 60s -> NEVER auto-retries earlier than server requested (> 3s cap)
        assertEquals(1 to emptyList<Long>(), runWithDelay("15", null))
        assertEquals(1 to emptyList<Long>(), runWithDelay("45", null))
        assertEquals(1 to emptyList<Long>(), runWithDelay("60", null))
        assertEquals(1 to emptyList<Long>(), runWithDelay(null, "45s"))

        // Multiple delays (header 2s, RetryInfo 45s): MUST take max (45s) and skip auto-retry!
        val combinedErr = GeminiApiClient.mapHttpError(
            429,
            """{"error":{"details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"45s"}]}}""",
            retryAfterHeader = "2"
        )
        assertEquals(45_000L, combinedErr.retryDelayMs)
        assertNull(GeminiApiClient.computeRetryDelayMs(combinedErr))

        // HTTP-date Retry-After format (Wed, 23 Dec 2026 12:00:45 GMT vs now = 12:00:00 GMT -> 45s)
        val nowUtcMs = 1798027200000L // 2026-12-23T12:00:00Z
        val httpDateDelay = GeminiApiClient.parseRetryAfterHeaderMs("Wed, 23 Dec 2026 12:00:45 GMT", nowUtcMs)
        assertEquals(45_000L, httpDateDelay)

        // Timeout must NOT be auto-retried (billing safety)
        val timeoutTransport = FakeTransport { _, _ -> throw SocketTimeoutException("read timed out") }
        val timeoutClient = GeminiApiClient(timeoutTransport)
        assertTrue(timeoutClient.generateContent("k", "test", baseConfig(autoRetry = true)).isFailure)
        assertEquals(1, timeoutTransport.requests.size)
    }

    @Test
    fun cancellationDuringRetryWaitAbortsImmediately() = runBlocking {
        val transport = FakeTransport { _, _ ->
            GeminiHttpResponse(503, """{"error":{"status":"UNAVAILABLE"}}""", retryAfterHeader = "2")
        }
        val client = GeminiApiClient(transport = transport, sleeper = { delay(it) })
        val deferred = async {
            client.generateContent("k", "test", baseConfig(autoRetry = true))
        }
        delay(50)
        deferred.cancel()
        val cancelled = try {
            deferred.await()
            false
        } catch (_: CancellationException) {
            true
        }
        assertTrue(cancelled)
        assertEquals(1, transport.requests.size)
    }

    @Test
    fun verifyApiKeyUsesFreeModelsEndpointAndDistinguishesAuthFromTransientErrors() = runBlocking {
        val transport200 = FakeTransport { _, req ->
            assertEquals("GET", req.method)
            assertTrue(req.url.endsWith("/models?pageSize=1"))
            assertEquals("my-key", req.apiKey)
            assertNull(req.body)
            GeminiHttpResponse(200, """{"models":[]}""")
        }
        assertEquals(GeminiKeyCheckStatus.VALID, GeminiApiClient(transport200).verifyApiKey("my-key").status)

        val transport401 = FakeTransport { _, _ -> GeminiHttpResponse(401, "{}") }
        assertEquals(GeminiKeyCheckStatus.INVALID_KEY, GeminiApiClient(transport401).verifyApiKey("bad").status)

        val transport429 = FakeTransport { _, _ -> GeminiHttpResponse(429, "{}") }
        assertEquals(GeminiKeyCheckStatus.QUOTA_OR_RATE_LIMIT, GeminiApiClient(transport429).verifyApiKey("my-key").status)

        val transport503 = FakeTransport { _, _ -> GeminiHttpResponse(503, "{}") }
        assertEquals(GeminiKeyCheckStatus.SERVER_UNAVAILABLE, GeminiApiClient(transport503).verifyApiKey("my-key").status)

        val transportNet = FakeTransport { _, _ -> throw UnknownHostException("offline") }
        assertEquals(GeminiKeyCheckStatus.NETWORK_OR_TIMEOUT, GeminiApiClient(transportNet).verifyApiKey("my-key").status)
    }

    @Test
    fun apiKeyIsNeverExposedInSanitizedLogsOrErrorMessages() = runBlocking {
        val secretKey = "AIzaSySecretTestKeyValue1234567890"
        val rawError = "Request failed for https://generativelanguage.googleapis.com/v1beta/models?key=$secretKey with $secretKey"
        val sanitized = GeminiApiClient.sanitizeForLog(rawError, secretKey)
        assertNotNull(sanitized)
        assertFalse(sanitized!!.contains(secretKey))
        assertFalse(sanitized.contains("AIzaSy"))

        val transport = FakeTransport { _, _ ->
            GeminiHttpResponse(401, """{"error":{"message":"API key not valid: $secretKey"}}""")
        }
        val client = GeminiApiClient(transport)
        val ex = client.generateContent(secretKey, "hello", baseConfig()).exceptionOrNull() as GeminiApiException
        assertFalse(ex.apiError.userMessage.contains(secretKey))
        assertFalse((ex.apiError.technicalDetail ?: "").contains(secretKey))
    }
}
