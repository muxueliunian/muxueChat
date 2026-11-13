package com.muxuechat.domain.model

import com.muxuechat.data.remote.OpenAiCompatibleRequestFactory
import com.muxuechat.domain.context.ContextCapacitySource
import com.muxuechat.domain.context.ModelContextCatalog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Vertex 已核实上限表：只认 Google 供应商与完整模型 ID；上下文预算与请求体同一口径。 */
class VertexModelLimitsCatalogTest {
    private val google = CustomProvider(
        id = "g",
        name = "Google Vertex",
        baseUrl = "",
        googleProjectId = "test-project-01",
        models = listOf(ARGON),
        selectedModel = ARGON,
        authKind = ProviderAuthKind.GOOGLE_OAUTH,
    )
    private val apiKeyProvider = CustomProvider(
        id = "k",
        name = "中转",
        baseUrl = "https://example.com/v1",
        models = listOf(ARGON),
        selectedModel = ARGON,
    )

    private fun settings(
        provider: CustomProvider,
        maxTokens: Int = 65_536,
        stream: Boolean = true,
    ) = ChatSettings(
        provider = ChatProviderId.CUSTOM_OPENAI,
        customProviders = listOf(provider),
        activeCustomProviderId = provider.id,
        maxTokens = maxTokens,
        streamEnabled = stream,
    ).normalized()

    @Test
    fun limitsFor_matchesOnlyFullIdsUnderGoogleProvider() {
        assertEquals(1_048_576L, VertexModelLimitsCatalog.limitsFor(google, ARGON)?.contextWindowTokens)
        assertEquals(1_048_576L, VertexModelLimitsCatalog.limitsFor(google, "gemini-4-argon")?.contextWindowTokens)
        assertEquals(65_536, VertexModelLimitsCatalog.limitsFor(google, "google/gemini-3.8-flash")?.maxOutputTokens(false))

        // 不按名字猜：非 Google 供应商、其他命名空间、变体与前缀一律不认。
        assertNull(VertexModelLimitsCatalog.limitsFor(apiKeyProvider, ARGON))
        assertNull(VertexModelLimitsCatalog.limitsFor(null, ARGON))
        assertNull(VertexModelLimitsCatalog.limitsFor(google, "other/gemini-4-argon"))
        assertNull(VertexModelLimitsCatalog.limitsFor(google, "google/gemini-4-argon-cyber-permissive"))
        assertNull(VertexModelLimitsCatalog.limitsFor(google, "google/gemini-4"))
        assertNull(VertexModelLimitsCatalog.limitsFor(google, "google/gemini-2.5-pro"))
    }

    @Test
    fun argonOutputCap_differsBetweenStreamingAndNonStreaming() {
        val limits = VertexModelLimitsCatalog.limitsFor(google, ARGON)!!
        assertEquals(65_536, limits.maxOutputTokens(stream = true))
        assertEquals(32_768, limits.maxOutputTokens(stream = false))
        assertEquals(32_768, VertexModelLimitsCatalog.limitsFor(google, "google/gemini-4-carbon")!!.maxOutputTokens(false))
        assertEquals(65_536, VertexModelLimitsCatalog.limitsFor(google, "google/gemini-4-hydrogen")!!.maxOutputTokens(false))
    }

    @Test
    fun contextSpec_usesBuiltInWindowAndClampedOutputReserve() {
        val spec = ModelContextCatalog.resolve(settings(google, stream = false))

        assertEquals(ContextCapacitySource.BUILT_IN, spec.source)
        assertEquals(1_048_576L, spec.contextWindowTokens)
        assertEquals(32_768L, spec.maxOutputTokens)
        assertEquals(65_536L, spec.configuredMaxOutputTokens)
        assertEquals(true, spec.isOutputClampedByModel)
    }

    @Test
    fun contextSpec_userOverrideStillWins() {
        val spec = ModelContextCatalog.resolve(
            settings(google.copy(modelContextWindows = mapOf(ARGON to 200_000L))),
        )

        assertEquals(ContextCapacitySource.USER_CONFIGURED, spec.source)
        assertEquals(200_000L, spec.contextWindowTokens)
    }

    @Test
    fun contextSpec_apiKeyProviderWithSameModelName_staysOnFallback() {
        val spec = ModelContextCatalog.resolve(settings(apiKeyProvider, stream = false))

        assertEquals(ContextCapacitySource.FALLBACK, spec.source)
        assertEquals(65_536L, spec.maxOutputTokens)
    }

    @Test
    fun requestFactory_clampsOutputOnlyAboveModelCap() {
        fun sent(provider: CustomProvider, maxTokens: Int, stream: Boolean) =
            OpenAiCompatibleRequestFactory.build(
                settings = settings(provider, maxTokens = maxTokens, stream = stream),
                model = ARGON,
                messages = emptyList(),
                purpose = OpenAiCompatibleRequestFactory.Purpose.CHAT,
            )

        assertEquals(32_768, sent(google, 65_536, stream = false).maxTokens)
        assertEquals(65_536, sent(google, 65_536, stream = true).maxTokens)
        assertEquals(4_096, sent(google, 4_096, stream = false).maxTokens)
        assertEquals(65_536, sent(apiKeyProvider, 65_536, stream = false).maxTokens)

        val completionField = google.copy(outputTokenField = OpenAiOutputTokenField.MAX_COMPLETION_TOKENS)
        val request = sent(completionField, 65_536, stream = false)
        assertNull(request.maxTokens)
        assertEquals(32_768, request.maxCompletionTokens)
    }

    private companion object {
        const val ARGON = "google/gemini-4-argon"
    }
}
