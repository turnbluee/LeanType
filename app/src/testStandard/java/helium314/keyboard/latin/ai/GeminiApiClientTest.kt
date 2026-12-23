/*
 * Copyright (C) 2026 LeanBitLab
 * SPDX-License-Identifier: GPL-3.0-only
 */
package helium314.keyboard.latin.ai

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
        private val handler: (Int, GeminiHttpRequest) -> GeminiHttpResponse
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
        temperature: Float? = 0.1f,
        autoRetry: Boolean = false,
        diagnostics: Boolean = false
    ) = ResolvedGeminiConfig(
        model = model,
        requestedThinkingLevel = thinking ?: GeminiThinkingLevel.DEFAULT,
        effectiveThinkingLevel = thinking,
        maxOutputTokens = maxTokens,
        temperature = temperature,
        topK = 1,
        topP = 0.95f,
        autoRetryEnabled = autoRetry,
        diagnosticsEnabled = diagnostics
    )

    @Test
    fun requestJsonIncludesThinkingLevelAndUsesHeaderAuth() {
        val cfg = baseConfig(model = "gemini-helium", thinking = GeminiThinkingLevel.MINIMAL, maxTokens = 512, temperature = 0.1f)
        val json = GeminiApiClient.buildGenerateContentRequestJson("исправь текст", cfg, showThinking = false)

        val gen = json.getJSONObject("generationConfig")
        assertEquals(512, gen.getInt("maxOutputTokens"))
        assertEquals(0.1, gen.getDouble("temperature"), 0.001)
        assertEquals(1, gen.getInt("topK"))
        assertEquals(0.95, gen.getDouble("topP"), 0.001)
        assertTrue(gen.has("thinkingConfig"))
        assertEquals("MINIMAL", gen.getJSONObject("thinkingConfig").getString("thinkingLevel"))
        assertFalse(gen.getJSONObject("thinkingConfig").has("includeThoughts"))

        val client = GeminiApiClient()
        val url = client.buildEndpointUrl("gemini-helium")
        assertEquals("https://generativelanguage.googleapis.com/v1beta/models/gemini-helium:generateContent", url)
        assertFalse(url.contains("key="))
    }

    @Test
    fun requestJsonOmitsThinkingConfigWhenDefaultAndOmitsTemperatureWhenApiDefault() {
        val cfg = baseConfig(
            model = "gemini-helium",
            thinking = null,
            maxTokens = 1024,
            temperature = null
        )
        val json = GeminiApiClient.buildGenerateContentRequestJson("проверь", cfg, showThinking = false)
        val gen = json.getJSONObject("generationConfig")

        assertFalse("thinkingConfig must be omitted for Default", gen.has("thinkingConfig"))
        assertFalse("temperature must be omitted for API default", gen.has("temperature"))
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
            assertEquals("secret-test-key-123", req.apiKey)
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
    fun truncatedMaxTokensResponseReturnsFailureInsteadOfPartialText() = runBlocking {
        val mockBody = """
            {
              "candidates": [{
                "content": {
                  "parts": [{"text": "Неполный обрезан"}]
                },
                "finishReason": "MAX_TOKENS"
              }]
            }
        """.trimIndent()
        val transport = FakeTransport { _, _ -> GeminiHttpResponse(200, mockBody) }
        val client = GeminiApiClient(transport = transport)

        val result = client.generateContent("k", "исходный текст", baseConfig())
        assertTrue(result.isFailure)
        val ex = result.exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.MAX_TOKENS_TRUNCATED, ex.apiError.type)
    }

    @Test
    fun emptyAndInvalidJsonAndSafetyBlockedResponsesFailSafely() = runBlocking {
        val emptyClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, """{"candidates": []}""") })
        val emptyErr = emptyClient.generateContent("k", "hi", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.EMPTY_RESPONSE, emptyErr.apiError.type)

        val badJsonClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, "<html>not json</html>") })
        val badJsonErr = badJsonClient.generateContent("k", "hi", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.INVALID_JSON, badJsonErr.apiError.type)

        val safetyBody = """{"candidates": [{"finishReason": "SAFETY"}]}"""
        val safetyClient = GeminiApiClient(FakeTransport { _, _ -> GeminiHttpResponse(200, safetyBody) })
        val safetyErr = safetyClient.generateContent("k", "hi", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.SAFETY_BLOCKED, safetyErr.apiError.type)
    }

    @Test
    fun http400_429_503AreMappedCorrectlyAndNeverCrashOnUnexpectedBody() = runBlocking {
        val err400 = GeminiApiClient.mapHttpError(400, """{"error":{"message":"Invalid thinkingLevel"}}""")
        assertEquals(GeminiErrorType.BAD_REQUEST_400, err400.type)
        assertEquals(400, err400.httpStatus)

        val err429Transient = GeminiApiClient.mapHttpError(
            429,
            """{"error":{"status":"RESOURCE_EXHAUSTED","message":"Too many requests","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"2.5s"}]}}"""
        )
        assertEquals(GeminiErrorType.RATE_LIMIT_429, err429Transient.type)
        assertEquals(2500L, err429Transient.retryDelayMs)

        val err429Daily = GeminiApiClient.mapHttpError(
            429,
            """{"error":{"status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel"}]}]}}"""
        )
        assertEquals(GeminiErrorType.DAILY_QUOTA_EXHAUSTED, err429Daily.type)

        val err503Html = GeminiApiClient.mapHttpError(503, "<html>503 Service Unavailable</html>", retryAfterHeader = "3")
        assertEquals(GeminiErrorType.SERVER_ERROR_5XX, err503Html.type)
        assertEquals(3000L, err503Html.retryDelayMs)
    }

    @Test
    fun retryIsDisabledByDefault_andWhenEnabledRetriesOnceRespectingRetryDelay() = runBlocking {
        // Default: autoRetryEnabled = false -> no retry on 503
        val transportNoRetry = FakeTransport { _, _ ->
            GeminiHttpResponse(503, """{"error":{"message":"Overloaded"}}""")
        }
        val clientNoRetry = GeminiApiClient(transportNoRetry)
        val resNoRetry = clientNoRetry.generateContent("k", "test", baseConfig(autoRetry = false))
        assertTrue(resNoRetry.isFailure)
        assertEquals(1, transportNoRetry.requests.size)

        // Enabled: retries once on 503 using retryDelay <= 3s, same model
        val delays = mutableListOf<Long>()
        val transportRetry = FakeTransport { attempt, _ ->
            if (attempt == 1) {
                GeminiHttpResponse(
                    503,
                    """{"error":{"status":"UNAVAILABLE","details":[{"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"2s"}]}}"""
                )
            } else {
                GeminiHttpResponse(
                    200,
                    """{"candidates":[{"content":{"parts":[{"text":"ок"}]},"finishReason":"STOP"}]}"""
                )
            }
        }
        val clientRetry = GeminiApiClient(transportRetry, sleeper = { delays.add(it) })
        val resRetry = clientRetry.generateContent("k", "test", baseConfig(autoRetry = true))
        assertTrue(resRetry.isSuccess)
        assertEquals("ок", resRetry.getOrThrow().text)
        assertEquals(2, transportRetry.requests.size)
        assertEquals(transportRetry.requests[0].url, transportRetry.requests[1].url)
        assertEquals(listOf(2000L), delays)

        // Daily quota or HTTP 400 must NEVER be retried even when autoRetryEnabled = true
        val transportDaily = FakeTransport { _, _ ->
            GeminiHttpResponse(
                429,
                """{"error":{"status":"RESOURCE_EXHAUSTED","details":[{"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"GenerateRequestsPerDay"}]}]}}"""
            )
        }
        val clientDaily = GeminiApiClient(transportDaily, sleeper = { delays.add(it) })
        assertTrue(clientDaily.generateContent("k", "test", baseConfig(autoRetry = true)).isFailure)
        assertEquals(1, transportDaily.requests.size)

        val transport400 = FakeTransport { _, _ ->
            GeminiHttpResponse(400, """{"error":{"message":"Bad argument"}}""")
        }
        val client400 = GeminiApiClient(transport400, sleeper = { delays.add(it) })
        assertTrue(client400.generateContent("k", "test", baseConfig(autoRetry = true)).isFailure)
        assertEquals(1, transport400.requests.size)
    }

    @Test
    fun networkErrorsTimeoutAndNoInternetAreHandledCleanly() = runBlocking {
        val timeoutClient = GeminiApiClient(object : GeminiHttpTransport {
            override suspend fun execute(request: GeminiHttpRequest): GeminiHttpResponse {
                throw SocketTimeoutException("read timed out")
            }
        })
        val timeoutErr = timeoutClient.generateContent("k", "test", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.TIMEOUT, timeoutErr.apiError.type)

        val offlineClient = GeminiApiClient(object : GeminiHttpTransport {
            override suspend fun execute(request: GeminiHttpRequest): GeminiHttpResponse {
                throw UnknownHostException("generativelanguage.googleapis.com")
            }
        })
        val offlineErr = offlineClient.generateContent("k", "test", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.NO_INTERNET, offlineErr.apiError.type)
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

        // Missing finishReason must also fail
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
