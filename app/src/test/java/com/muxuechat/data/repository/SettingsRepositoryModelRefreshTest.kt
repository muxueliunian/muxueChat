package com.muxuechat.data.repository

import com.muxuechat.data.local.DeepSeekCredentialStore
import com.muxuechat.data.local.LegacyCliProxyCredentialStore
import com.muxuechat.data.local.MemoryPreferencesDataStore
import com.muxuechat.data.local.ProviderCredentialStore
import com.muxuechat.data.local.SettingsDataStore
import com.muxuechat.data.remote.DeepSeekApiClient
import com.muxuechat.data.remote.OpenAiCompatibleClient
import com.muxuechat.data.remote.RemoteClientLogger
import com.muxuechat.domain.model.ChatProviderId
import com.muxuechat.domain.model.ChatSettings
import com.muxuechat.domain.model.CustomProvider
import com.muxuechat.domain.model.DeepSeekModels
import com.muxuechat.domain.model.ProviderAuthKind
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SettingsRepositoryModelRefreshTest {
    private lateinit var settingsDataStore: SettingsDataStore
    private lateinit var deepSeekKeys: MemoryDeepSeekKeys
    private lateinit var providerKeys: MemoryProviderKeys

    @Before
    fun setUp() {
        settingsDataStore = SettingsDataStore(MemoryPreferencesDataStore())
        deepSeekKeys = MemoryDeepSeekKeys("deepseek-key")
        providerKeys = MemoryProviderKeys()
    }

    @Test
    fun deepSeekRefresh_cachesTrimmedDistinctIdsAndKeepsCurrentSelection() = runBlocking {
        seedDeepSeek(model = DeepSeekModels.V4_PRO)
        val repository = repository(
            deepSeekClient = deepSeekClient(
                """{"data":[
                    {"id":" deepseek-v4-flash "},
                    {"id":"deepseek-v4-flash"},
                    {"id":"future-id"},
                    {"id":"  "}
                ]}""",
            ),
        )

        val models = repository.refreshDeepSeekModels()
        val settings = settingsDataStore.settings.first()

        assertEquals(listOf("deepseek-v4-flash", "future-id"), models)
        assertEquals(listOf("deepseek-v4-flash", "future-id"), settings.deepSeekCachedModelIds)
        assertEquals(DeepSeekModels.V4_PRO, settings.model)
        assertTrue(settings.deepSeekModelsUpdatedAtMillis > 0L)
        assertTrue(settings.deepSeekModelDirectory.selectedMissingFromCatalog)
    }

    @Test
    fun deepSeekRefresh_failureEmptyOrInvalid_keepsOldCacheAndSelection() = runBlocking {
        seedDeepSeek(
            model = "kept-selection",
            cached = listOf("cached-a", "cached-b"),
            updatedAt = 11L,
        )

        listOf(
            500 to """{"data":[{"id":"should-not-cache"}]}""",
            200 to """{"data":[]}""",
            200 to "{not-json",
        ).forEach { (code, body) ->
            val repository = repository(deepSeekClient = deepSeekClient(body, statusCode = code))
            val error = runCatching { repository.refreshDeepSeekModels() }.exceptionOrNull()
            assertTrue("status=$code", error != null)
            val settings = settingsDataStore.settings.first()
            assertEquals(listOf("cached-a", "cached-b"), settings.deepSeekCachedModelIds)
            assertEquals("kept-selection", settings.model)
            assertEquals(11L, settings.deepSeekModelsUpdatedAtMillis)
        }
    }

    @Test
    fun deepSeekRefresh_staleSnapshot_doesNotWriteOldResultAfterKeyOrUrlChange() = runBlocking {
        seedDeepSeek(model = DeepSeekModels.FLASH, cached = listOf("old-cache"))
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val repository = repository(
            deepSeekClient = DeepSeekApiClient(
                delayedClient(started, release, SUCCESS_BODY),
                NO_OP_LOGGER,
            ),
        )

        val refresh = async(Dispatchers.IO) { runCatching { repository.refreshDeepSeekModels() } }
        withTimeout(5_000) {
            while (started.count > 0L) delay(1)
        }
        repository.saveApiKey("new-key")
        repository.updateSettings { it.copy(baseUrl = "https://api.deepseek.com/v2") }
        release.countDown()

        val result = refresh.await()
        assertTrue(result.exceptionOrNull()?.message.orEmpty().contains("已变化"))
        val settings = settingsDataStore.settings.first()
        assertEquals(listOf("old-cache"), settings.deepSeekCachedModelIds)
        assertEquals("https://api.deepseek.com/v2", settings.baseUrl)
        assertEquals("new-key", deepSeekKeys.value)
        assertEquals(DeepSeekModels.FLASH, settings.model)
    }

    @Test
    fun customProviderRefresh_stillReplacesModelsAndFallsBackSelectedWhenMissing() = runBlocking {
        val provider = CustomProvider(
            id = "p1",
            name = "自建",
            baseUrl = "https://example.test/v1",
            models = listOf("old-a", "old-b"),
            selectedModel = "old-b",
        )
        settingsDataStore.updateSettings {
            ChatSettings(
                provider = ChatProviderId.CUSTOM_OPENAI,
                customProviders = listOf(provider),
                activeCustomProviderId = "p1",
            )
        }
        providerKeys.saveApiKey("p1", "provider-key")
        val repository = repository(
            openAiClient = OpenAiCompatibleClient(
                clientReturning("""{"data":[{"id":"new-a"},{"id":"new-c"}]}"""),
                NO_OP_LOGGER,
            ),
        )

        val models = repository.refreshProviderModels("p1")
        val updated = settingsDataStore.settings.first().customProviders.single()

        assertEquals(listOf("new-a", "new-c"), models)
        assertEquals(listOf("new-a", "new-c"), updated.models)
        assertEquals("new-a", updated.selectedModel)
    }

    // ---------- xAI 订阅（models-v2） ----------

    /** xAI 供应商走目录来源而不是 API Key 通道；原选择不在新目录里时退回首项。 */
    @Test
    fun xaiRefresh_usesCatalogWithoutAnyApiKey() = runBlocking {
        seedXai(selectedModel = "grok-old")
        val repository = repository(xaiCatalog = FakeXaiCatalog { listOf("grok-4.5", "grok-4.7") })

        val models = repository.refreshProviderModels(XAI_ID)
        val updated = settingsDataStore.settings.first().customProviders.single()

        assertEquals(listOf("grok-4.5", "grok-4.7"), models)
        assertEquals(listOf("grok-4.5", "grok-4.7"), updated.models)
        assertEquals("grok-4.5", updated.selectedModel)
        assertTrue(updated.modelsUpdatedAtMillis > 0L)
        assertFalse(providerKeys.hasApiKey(XAI_ID))
    }

    @Test
    fun xaiRefresh_keepsSelectionThatIsStillListed() = runBlocking {
        seedXai(selectedModel = "grok-4.7")
        val repository = repository(xaiCatalog = FakeXaiCatalog { listOf("grok-4.5", "grok-4.7") })

        repository.refreshProviderModels(XAI_ID)

        assertEquals("grok-4.7", settingsDataStore.settings.first().customProviders.single().selectedModel)
    }

    /** 请求期间供应商被删：结果丢弃，不能把目录写回一个已不存在的供应商。 */
    @Test
    fun xaiRefresh_providerDeletedDuringRequest_discardsResult() = runBlocking {
        seedXai(selectedModel = "")
        lateinit var repository: SettingsRepositoryImpl
        repository = repository(
            xaiCatalog = FakeXaiCatalog {
                repository.deleteCustomProvider(XAI_ID)
                listOf("grok-4.7")
            },
        )

        val error = runCatching { repository.refreshProviderModels(XAI_ID) }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("已被删除"))
        assertTrue(settingsDataStore.settings.first().customProviders.isEmpty())
    }

    /** 目录拉取失败：旧目录与当前选择原样保留。 */
    @Test
    fun xaiRefresh_failureKeepsOldCatalog() = runBlocking {
        seedXai(selectedModel = "grok-4.7", models = listOf("grok-4.7"))
        val repository = repository(xaiCatalog = FakeXaiCatalog { error("请先登录 xAI") })

        val error = runCatching { repository.refreshProviderModels(XAI_ID) }.exceptionOrNull()

        assertEquals("请先登录 xAI", error?.message)
        val provider = settingsDataStore.settings.first().customProviders.single()
        assertEquals(listOf("grok-4.7"), provider.models)
        assertEquals("grok-4.7", provider.selectedModel)
    }

    // ---------- Google Vertex（Model Garden） ----------

    /** Google 供应商走目录来源，不碰任何 API Key；原选择仍在目录里就保留。 */
    @Test
    fun googleRefresh_usesCatalogAndKeepsListedSelection() = runBlocking {
        seedGoogle(selectedModel = CustomProvider.GOOGLE_DEFAULT_MODEL)
        val catalog = FakeGoogleCatalog { listOf("google/gemini-3.8-flash", CustomProvider.GOOGLE_DEFAULT_MODEL) }
        val repository = repository(googleCatalog = catalog)

        val models = repository.refreshProviderModels(GOOGLE_ID)
        val updated = settingsDataStore.settings.first().customProviders.single()

        assertEquals(listOf("google/gemini-3.8-flash", CustomProvider.GOOGLE_DEFAULT_MODEL), models)
        assertEquals(models, updated.models)
        assertEquals(CustomProvider.GOOGLE_DEFAULT_MODEL, updated.selectedModel)
        assertTrue(updated.modelsUpdatedAtMillis > 0L)
        assertFalse(providerKeys.hasApiKey(GOOGLE_ID))
        // 项目 ID 交给目录来源，供 403 兜底时作配额项目。
        assertEquals(listOf("test-project-01"), catalog.projectIds)
    }

    /** 目录按字母序最前的是已下线旧模型；不在目录里的手填选择必须保留，而不是换成首项。 */
    @Test
    fun googleRefresh_keepsUnlistedSelection() = runBlocking {
        seedGoogle(selectedModel = "google/my-tuned-model")
        val repository = repository(
            googleCatalog = FakeGoogleCatalog { listOf("google/gemini-1.5-pro-002", CustomProvider.GOOGLE_DEFAULT_MODEL) },
        )

        repository.refreshProviderModels(GOOGLE_ID)

        assertEquals("google/my-tuned-model", settingsDataStore.settings.first().customProviders.single().selectedModel)
    }

    /** 配置与使用分开：新建的供应商还没有 Key 与模型，不能接管聊天路由。 */
    @Test
    fun addingProvider_doesNotSwitchChatAwayFromCurrentService() = runBlocking {
        val repository = repository()
        val before = settingsDataStore.settings.first()

        repository.upsertCustomProvider(
            CustomProvider(id = "new-one", name = "新服务", baseUrl = "https://example.test/v1").normalized(),
        )

        val after = settingsDataStore.settings.first()
        assertEquals(before.provider, after.provider)
        assertEquals(before.activeModel, after.activeModel)
        assertTrue(after.customProviders.any { it.id == "new-one" })
    }

    /** 常用模型只由用户勾选：刷新既不清掉、也不按名字自动补勾，哪怕上游这次没列出它。 */
    @Test
    fun refresh_keepsUserEnabledModelsUntouched() = runBlocking {
        seedGoogle(selectedModel = CustomProvider.GOOGLE_DEFAULT_MODEL)
        settingsDataStore.updateSettings { settings ->
            settings.copy(
                customProviders = settings.customProviders.map {
                    it.copy(enabledModels = listOf(CustomProvider.GOOGLE_DEFAULT_MODEL, "google/gemini-4-carbon"))
                },
            )
        }
        val repository = repository(
            googleCatalog = FakeGoogleCatalog { listOf("google/gemini-3.8-flash", CustomProvider.GOOGLE_DEFAULT_MODEL) },
        )

        repository.refreshProviderModels(GOOGLE_ID)

        assertEquals(
            listOf(CustomProvider.GOOGLE_DEFAULT_MODEL, "google/gemini-4-carbon"),
            settingsDataStore.settings.first().customProviders.single().enabledModels,
        )
    }

    @Test
    fun googleRefresh_providerDeletedDuringRequest_discardsResult() = runBlocking {
        seedGoogle(selectedModel = CustomProvider.GOOGLE_DEFAULT_MODEL)
        lateinit var repository: SettingsRepositoryImpl
        repository = repository(
            googleCatalog = FakeGoogleCatalog {
                repository.deleteCustomProvider(GOOGLE_ID)
                listOf(CustomProvider.GOOGLE_DEFAULT_MODEL)
            },
        )

        val error = runCatching { repository.refreshProviderModels(GOOGLE_ID) }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("已被删除"))
        assertTrue(settingsDataStore.settings.first().customProviders.isEmpty())
    }

    @Test
    fun googleRefresh_failureKeepsOldCatalog() = runBlocking {
        seedGoogle(selectedModel = CustomProvider.GOOGLE_DEFAULT_MODEL, models = listOf(CustomProvider.GOOGLE_DEFAULT_MODEL))
        val repository = repository(googleCatalog = FakeGoogleCatalog { error("请先在设置中登录 Google") })

        val error = runCatching { repository.refreshProviderModels(GOOGLE_ID) }.exceptionOrNull()

        assertEquals("请先在设置中登录 Google", error?.message)
        val provider = settingsDataStore.settings.first().customProviders.single()
        assertEquals(listOf(CustomProvider.GOOGLE_DEFAULT_MODEL), provider.models)
        assertEquals(CustomProvider.GOOGLE_DEFAULT_MODEL, provider.selectedModel)
    }

    /** 没有接入目录来源（旧构造路径）时给出可读失败，绝不退回 API Key 通道。 */
    @Test
    fun googleRefresh_withoutCatalog_failsReadably() = runBlocking {
        seedGoogle(selectedModel = CustomProvider.GOOGLE_DEFAULT_MODEL)

        val error = runCatching { repository().refreshProviderModels(GOOGLE_ID) }.exceptionOrNull()

        assertTrue(error?.message.orEmpty().contains("Google Vertex"))
    }

    private suspend fun seedGoogle(selectedModel: String, models: List<String> = emptyList()) {
        settingsDataStore.updateSettings {
            ChatSettings(
                provider = ChatProviderId.CUSTOM_OPENAI,
                customProviders = listOf(
                    CustomProvider(
                        id = GOOGLE_ID,
                        name = CustomProvider.GOOGLE_DEFAULT_NAME,
                        baseUrl = "",
                        googleProjectId = "test-project-01",
                        models = models,
                        selectedModel = selectedModel,
                        authKind = ProviderAuthKind.GOOGLE_OAUTH,
                    ),
                ),
                activeCustomProviderId = GOOGLE_ID,
            )
        }
    }

    private class FakeGoogleCatalog(private val block: suspend () -> List<String>) : GoogleVertexModelCatalogSource {
        val projectIds = mutableListOf<String>()

        override suspend fun listModels(projectId: String): List<String> {
            projectIds += projectId
            return block()
        }
    }

    private suspend fun seedXai(selectedModel: String, models: List<String> = emptyList()) {
        settingsDataStore.updateSettings {
            ChatSettings(
                provider = ChatProviderId.CUSTOM_OPENAI,
                customProviders = listOf(
                    CustomProvider(
                        id = XAI_ID,
                        name = CustomProvider.XAI_DEFAULT_NAME,
                        baseUrl = CustomProvider.XAI_SUBSCRIPTION_BASE_URL,
                        models = models,
                        selectedModel = selectedModel,
                        authKind = ProviderAuthKind.XAI_OAUTH,
                    ),
                ),
                activeCustomProviderId = XAI_ID,
            )
        }
    }

    private class FakeXaiCatalog(private val block: suspend () -> List<String>) : XaiModelCatalogSource {
        override suspend fun listModels(): List<String> = block()
    }

    private suspend fun seedDeepSeek(
        model: String,
        cached: List<String> = emptyList(),
        updatedAt: Long = 0L,
    ) {
        settingsDataStore.updateSettings {
            ChatSettings(
                model = model,
                deepSeekCachedModelIds = cached,
                deepSeekModelsUpdatedAtMillis = updatedAt,
            )
        }
    }

    private fun repository(
        deepSeekClient: DeepSeekApiClient = DeepSeekApiClient(clientReturning(SUCCESS_BODY), NO_OP_LOGGER),
        openAiClient: OpenAiCompatibleClient = OpenAiCompatibleClient(clientReturning(SUCCESS_BODY), NO_OP_LOGGER),
        xaiCatalog: XaiModelCatalogSource? = null,
        googleCatalog: GoogleVertexModelCatalogSource? = null,
    ) = SettingsRepositoryImpl(
        settingsDataStore = settingsDataStore,
        apiKeyStore = deepSeekKeys,
        providerKeyStore = providerKeys,
        openAiCompatibleClient = openAiClient,
        deepSeekApiClient = deepSeekClient,
        legacyCliProxyApiKeyStore = UnusedLegacyKeys(),
        xaiModelCatalog = xaiCatalog,
        googleModelCatalog = googleCatalog,
    )

    private fun deepSeekClient(body: String, statusCode: Int = 200) =
        DeepSeekApiClient(clientReturning(body, statusCode), NO_OP_LOGGER)

    private fun clientReturning(body: String, statusCode: Int = 200): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(statusCode)
                    .message("test")
                    .body(body.toResponseBody(JSON_MEDIA_TYPE))
                    .build()
            }
            .build()

    private fun delayedClient(
        started: CountDownLatch,
        release: CountDownLatch,
        body: String,
    ): OkHttpClient = OkHttpClient.Builder()
        .addInterceptor { chain ->
            started.countDown()
            check(release.await(5, TimeUnit.SECONDS))
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("test")
                .body(body.toResponseBody(JSON_MEDIA_TYPE))
                .build()
        }
        .build()

    private class MemoryDeepSeekKeys(initial: String? = null) : DeepSeekCredentialStore {
        @Volatile var value: String? = initial
        override suspend fun getApiKey(): String? = value
        override suspend fun saveApiKey(apiKey: String) {
            value = apiKey
        }
        override suspend fun clearApiKey() {
            value = null
        }
    }

    private class MemoryProviderKeys : ProviderCredentialStore {
        private val keys = ConcurrentHashMap<String, String>()
        override suspend fun getApiKey(providerId: String): String? = keys[providerId]
        override suspend fun saveApiKey(providerId: String, apiKey: String) {
            keys[providerId] = apiKey
        }
        override suspend fun clearApiKey(providerId: String) {
            keys.remove(providerId)
        }
        override fun hasApiKey(providerId: String): Boolean = keys.containsKey(providerId)
    }

    private class UnusedLegacyKeys : LegacyCliProxyCredentialStore {
        override suspend fun getApiKey(): String? = error("legacy unused")
        override suspend fun saveApiKey(apiKey: String) = error("legacy unused")
        override suspend fun clearApiKey() = error("legacy unused")
    }

    private companion object {
        const val XAI_ID = "xai"
        const val GOOGLE_ID = "google"
        const val SUCCESS_BODY =
            """{"data":[{"id":"deepseek-v4-flash"},{"id":"deepseek-v4-pro"}]}"""
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        val NO_OP_LOGGER = object : RemoteClientLogger {
            override fun debug(message: String) = Unit
            override fun info(message: String) = Unit
            override fun warn(message: String) = Unit
        }
    }
}
