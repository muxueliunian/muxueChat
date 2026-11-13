package com.muxuechat.data.repository

import com.muxuechat.data.remote.OpenAiCompatibleClient
import com.muxuechat.data.remote.RecordingAuthLogger
import com.muxuechat.data.remote.VertexPublisherModelsClient
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections

/** Vertex 模型目录的认证：401 后强制刷新一次再试，仍被拒就提示重新登录。全部为合成数据。 */
class GoogleVertexModelCatalogTest {
    private val sentAuthorizations: MutableList<String?> = Collections.synchronizedList(mutableListOf())
    private val sentQuotaProjects: MutableList<String?> = Collections.synchronizedList(mutableListOf())

    private class FakeTokens : GoogleAccessTokenSource {
        val calls = mutableListOf<Boolean>()

        override suspend fun acquireAccessToken(forceRefresh: Boolean): String {
            calls += forceRefresh
            return if (forceRefresh) NEW_TOKEN else OLD_TOKEN
        }
    }

    private fun catalog(tokens: GoogleAccessTokenSource, vararg codes: Int): GoogleVertexModelCatalog {
        var seen = 0
        val okHttp = OpenAiCompatibleClient.pinnedOkHttpClient().newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                sentAuthorizations += request.header("Authorization")
                sentQuotaProjects += request.header("x-goog-user-project")
                val code = codes[minOf(seen++, codes.lastIndex)]
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("synthetic")
                    .body((if (code == 200) PAGE else ERROR).toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        return GoogleVertexModelCatalog(VertexPublisherModelsClient(okHttp, logger = RecordingAuthLogger()), tokens)
    }

    @Test
    fun rejectedToken_isForceRefreshedOnceAndRetried() = runBlocking {
        val tokens = FakeTokens()

        val models = catalog(tokens, 401, 200).listModels(PROJECT)

        assertEquals(listOf("google/gemini-4-argon"), models)
        assertEquals(listOf(false, true), tokens.calls)
        assertEquals(listOf("Bearer $OLD_TOKEN", "Bearer $NEW_TOKEN"), sentAuthorizations)
        // 默认不发配额项目头。
        assertEquals(listOf<String?>(null, null), sentQuotaProjects)
    }

    /** 403 后带上用户的项目 ID 作配额项目重试一次（gcloud 用户凭据实测需要它）。 */
    @Test
    fun forbidden_isRetriedOnceWithQuotaProjectHeader() = runBlocking {
        val models = catalog(FakeTokens(), 403, 200).listModels(PROJECT)

        assertEquals(listOf("google/gemini-4-argon"), models)
        assertEquals(listOf(null, PROJECT), sentQuotaProjects)
    }

    @Test
    fun forbiddenTwice_surfacesReadable403() = runBlocking {
        val error = runCatching { catalog(FakeTokens(), 403, 403).listModels(PROJECT) }.exceptionOrNull()

        assertTrue(error is VertexPublisherModelsClient.ForbiddenException)
        assertEquals(2, sentQuotaProjects.size)
    }

    /** 项目 ID 非法时不能把用户任意字符串塞进请求头，直接报 403。 */
    @Test
    fun forbiddenWithInvalidProjectId_doesNotRetry() = runBlocking {
        val error = runCatching { catalog(FakeTokens(), 403, 200).listModels("Bad ID") }.exceptionOrNull()

        assertTrue(error is VertexPublisherModelsClient.ForbiddenException)
        assertEquals(listOf<String?>(null), sentQuotaProjects)
    }

    @Test
    fun rejectedTwice_asksUserToSignInAgain() = runBlocking {
        val tokens = FakeTokens()

        val error = runCatching { catalog(tokens, 401, 401).listModels(PROJECT) }.exceptionOrNull()

        assertTrue(error is GoogleAuthRequiredException)
        assertEquals(listOf(false, true), tokens.calls)
    }

    @Test
    fun notSignedIn_failsBeforeAnyRequest() = runBlocking {
        val error = runCatching {
            catalog(GoogleAccessTokenSource.NotSignedIn, 200).listModels(PROJECT)
        }.exceptionOrNull()

        assertTrue(error is GoogleAuthRequiredException)
        assertTrue(sentAuthorizations.isEmpty())
    }

    private companion object {
        const val PROJECT = "test-project-01"
        const val OLD_TOKEN = "synthetic-old"
        const val NEW_TOKEN = "synthetic-new"
        const val PAGE = """{"publisherModels":[{"name":"publishers/google/models/gemini-4-argon"}]}"""
        const val ERROR = """{"error":{"code":401,"status":"UNAUTHENTICATED"}}"""
    }
}
