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
        override suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse {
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
            """{"error":{"message":"Too many requests","details":[{"retryDelay":"2.5s"}]}}"""
        )
        assertEquals(GeminiErrorType.RATE_LIMIT_429, err429Transient.type)
        assertEquals(2500L, err429Transient.retryDelayMs)

        val err429Daily = GeminiApiClient.mapHttpError(
            429,
            """{"error":{"message":"Quota exceeded for GenerateRequestsPerDay"}}"""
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

        // Enabled: retries once on 503 using retryDelay, same model
        val delays = mutableListOf<Long>()
        val transportRetry = FakeTransport { attempt, _ ->
            if (attempt == 1) {
                GeminiHttpResponse(
                    503,
                    """{"error":{"message":"Overloaded","details":[{"retryDelay":"2s"}]}}"""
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
            GeminiHttpResponse(429, """{"error":{"message":"Quota exceeded per day"}}""")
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
            override suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse {
                throw SocketTimeoutException("read timed out")
            }
        })
        val timeoutErr = timeoutClient.generateContent("k", "test", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.TIMEOUT, timeoutErr.apiError.type)

        val offlineClient = GeminiApiClient(object : GeminiHttpTransport {
            override suspend fun post(request: GeminiHttpRequest): GeminiHttpResponse {
                throw UnknownHostException("generativelanguage.googleapis.com")
            }
        })
        val offlineErr = offlineClient.generateContent("k", "test", baseConfig()).exceptionOrNull() as GeminiApiException
        assertEquals(GeminiErrorType.NO_INTERNET, offlineErr.apiError.type)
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
