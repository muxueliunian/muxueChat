package com.muxuechat.data.remote

import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/**
 * Vertex Model Garden 目录：用 2026-11-14 实测采集的分页夹具（`vertex/publisher_models_*.json`）回放，
 * 不访问真实服务；token 为合成值。
 */
class VertexPublisherModelsClientTest {
    private val sentUrls: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val sentAuthorizations: MutableList<String?> = Collections.synchronizedList(mutableListOf())

    private fun fixture(name: String): String =
        checkNotNull(javaClass.classLoader!!.getResourceAsStream("vertex/$name")) {
            "missing fixture vertex/$name"
        }.bufferedReader(Charsets.UTF_8).use { it.readText() }

    /** 按顺序返回给定的 (状态码, 响应体)；超出后重复最后一项。 */
    private fun client(vararg responses: Pair<Int, String>): VertexPublisherModelsClient {
        var seen = 0
        val okHttp: OkHttpClient = OpenAiCompatibleClient.pinnedOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                sentUrls += request.url.toString()
                sentAuthorizations += request.header("Authorization")
                val (code, body) = responses[minOf(seen++, responses.lastIndex)]
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("synthetic")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return VertexPublisherModelsClient(okHttp, logger = RecordingAuthLogger())
    }

    @Test
    fun listModels_followsPagesAndMapsNamesToOpenApiIds() = runBlocking {
        val models = client(
            200 to fixture("publisher_models_page1.json"),
            200 to fixture("publisher_models_page2.json"),
        ).listModels(TOKEN)

        // 两页共 35 项，全部映射为 openapi 端点使用的 google/<id>，不按名字过滤。
        assertEquals(35, models.size)
        assertTrue(models.all { it.startsWith("google/") && it.count { c -> c == '/' } == 1 })
        assertTrue("google/gemini-4-argon" in models)
        assertTrue("google/gemini-2.5-flash-tts" in models)
        assertEquals(models.sorted(), models)

        assertEquals(2, sentUrls.size)
        sentUrls.forEach { url ->
            assertTrue(url, url.startsWith("https://aiplatform.googleapis.com/v1beta1/publishers/google/models?"))
            assertTrue(url, "pageSize=100" in url)
        }
        assertFalse(sentUrls[0].contains("pageToken="))
        assertTrue(sentUrls[1].contains("pageToken="))
        assertEquals(listOf("Bearer $TOKEN", "Bearer $TOKEN"), sentAuthorizations)
    }

    @Test
    fun listModels_401_isTypedForForcedRefresh() = runBlocking {
        val error = runCatching {
            client(401 to fixture("publisher_models_error_401.json")).listModels(TOKEN)
        }.exceptionOrNull()

        assertTrue(error is VertexPublisherModelsClient.UnauthorizedException)
    }

    @Test
    fun listModels_403_givesSafeReadableMessageWithoutUpstreamText() = runBlocking {
        val error = runCatching {
            client(403 to """{"error":{"code":403,"message":"secret upstream detail"}}""").listModels(TOKEN)
        }.exceptionOrNull()

        assertTrue(error is SafeUserFacingError)
        assertTrue(error?.message.orEmpty().contains("403"))
        assertFalse(error?.message.orEmpty().contains("secret upstream detail"))
    }

    @Test
    fun listModels_emptyOrUnparseable_failsReadably() = runBlocking {
        val empty = runCatching { client(200 to """{}""").listModels(TOKEN) }.exceptionOrNull()
        val broken = runCatching { client(200 to "<html>").listModels(TOKEN) }.exceptionOrNull()

        assertTrue(empty?.message.orEmpty().contains("为空"))
        assertTrue(broken?.message.orEmpty().contains("无法解析"))
    }

    @Test
    fun modelIdOf_onlyAcceptsGooglePublisherNames() {
        assertEquals("google/gemini-4-argon", VertexPublisherModelsClient.modelIdOf("publishers/google/models/gemini-4-argon"))
        assertNull(VertexPublisherModelsClient.modelIdOf("publishers/meta/models/llama"))
        assertNull(VertexPublisherModelsClient.modelIdOf("publishers/google/models/"))
        assertNull(VertexPublisherModelsClient.modelIdOf("publishers/google/models/a/b"))
        assertNull(VertexPublisherModelsClient.modelIdOf("publishers/google/models/a b"))
    }

    private companion object {
        const val TOKEN = "synthetic-token"
    }
}
