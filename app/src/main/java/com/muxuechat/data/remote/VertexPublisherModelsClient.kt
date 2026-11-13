package com.muxuechat.data.remote

import com.muxuechat.domain.model.CustomProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Google Vertex 的模型目录：Model Garden 的 `GET v1beta1/publishers/google/models`（用户 2026-11-14 批准）。
 *
 * 这不是聊天传输，只用于填充模型选择列表。OpenAI 兼容的 `openapi/models` 实测 404，
 * 所以改用同一钉死主机上的这个只读接口（`docs/GOOGLE_VERTEX_WIRE_FORMAT.md` §1.3）：
 * - 地址只由常量拼出，主机固定 [CustomProvider.GOOGLE_VERTEX_HOST]、https、443，禁止任何重定向；
 * - 只读 `publisherModels[].name` 与 `nextPageToken`；响应里没有任何 token 上限字段；
 * - 名字 `publishers/google/models/<id>` 映射为 openapi 端点使用的 `google/<id>`；
 * - 接口不提供能力字段，列表原样保留（含 TTS、embedding 等聊天调不通的模型），不按名字过滤；
 * - `x-goog-user-project` 默认不发；调用方只在 403 后带上用户填写并校验过的项目 ID 重试一次
 *   （gcloud 用户凭据实测不带它会 403，Android OAuth 客户端是否同样需要尚未真机验证）。
 */
internal class VertexPublisherModelsClient(
    private val okHttpClient: OkHttpClient = OpenAiCompatibleClient.pinnedOkHttpClient(),
    private val json: Json = Json { ignoreUnknownKeys = true },
    private val logger: RemoteClientLogger = AndroidRemoteClientLogger("muxueChat.Vertex"),
) {
    /** 401：交给上层强制刷新 token 后重试一次。文案由 App 生成。 */
    class UnauthorizedException : IOException("Google 拒绝了登录凭据（401）"), ModelCatalogUserFacingError

    /** 403：调用方可带上配额项目头重试一次。文案由 App 生成，不含上游原文。 */
    class ForbiddenException : IOException(FORBIDDEN), ModelCatalogUserFacingError, SafeUserFacingError

    private class VertexModelsException(message: String) :
        IOException(message),
        ModelCatalogUserFacingError,
        SafeUserFacingError

    /** [quotaProjectId] 非空时作为 `x-goog-user-project` 发送；必须是合法的 GCP 项目 ID。 */
    suspend fun listModels(accessToken: String, quotaProjectId: String? = null): List<String> {
        val token = accessToken.trim()
        require(token.isNotEmpty() && token.none { it == '\r' || it == '\n' }) { "Google 登录凭据无效，请重新登录" }
        require(quotaProjectId == null || CustomProvider.isValidGoogleProjectId(quotaProjectId)) {
            "GCP 项目 ID 无效，请检查后重试"
        }

        logger.info("Fetching Vertex publisher model list")
        val ids = mutableListOf<String>()
        var pageToken: String? = null
        repeat(MAX_PAGES) {
            val page = fetchPage(token, quotaProjectId, pageToken)
            page.publisherModels.forEach { model -> modelIdOf(model.name)?.let(ids::add) }
            if (ids.size > ModelCatalogParser.MAX_MODEL_COUNT) {
                throw VertexModelsException("Google 返回的模型数量过多，请手动填写模型名")
            }
            pageToken = page.nextPageToken?.takeIf { it.isNotBlank() }
            if (pageToken == null) {
                val models = ids.distinct().sorted()
                if (models.isEmpty()) throw VertexModelsException("Google 返回的模型列表为空，请手动填写模型名")
                logger.info("Vertex model list fetched: count=${models.size}")
                return models
            }
        }
        throw VertexModelsException("Google 模型列表分页过多，请手动填写模型名")
    }

    private suspend fun fetchPage(
        accessToken: String,
        quotaProjectId: String?,
        pageToken: String?,
    ): PublisherModelsPageDto {
        val url = HttpUrl.Builder()
            .scheme("https")
            .host(CustomProvider.GOOGLE_VERTEX_HOST)
            .addPathSegments("v1beta1/publishers/google/models")
            .addQueryParameter("pageSize", PAGE_SIZE.toString())
            .apply { pageToken?.let { addQueryParameter("pageToken", it) } }
            .build()
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .header("User-Agent", "muxueChat/1.0")
            .apply { quotaProjectId?.let { header("x-goog-user-project", it) } }
            .get()
            .build()

        return suspendCancellableCoroutine { continuation ->
            val call = okHttpClient.newCall(request)
            continuation.invokeOnCancellation { call.cancel() }
            try {
                call.enqueue(object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        continuation.resumeWith(
                            Result.failure(
                                if (call.isCanceled()) CancellationException(CANCELLED) else networkError(e),
                            ),
                        )
                    }

                    override fun onResponse(call: Call, response: Response) {
                        val result = runCatching { response.use(::readPage) }
                            .recoverCatching { error ->
                                throw when {
                                    call.isCanceled() -> CancellationException(CANCELLED)
                                    error is UnauthorizedException || error is ForbiddenException ||
                                        error is VertexModelsException -> error
                                    error is IOException -> networkError(error)
                                    else -> VertexModelsException(PARSE_FAILED)
                                }
                            }
                        continuation.resumeWith(result)
                    }
                })
            } catch (_: RuntimeException) {
                call.cancel()
                continuation.resumeWith(Result.failure(VertexModelsException("Google 模型列表请求无法启动")))
            }
        }
    }

    private fun readPage(response: Response): PublisherModelsPageDto {
        if (!response.isSuccessful) {
            // 错误体只看状态码，不读取、不展示上游原文。
            logger.warn("Vertex model list HTTP ${response.code}")
            throw when (response.code) {
                401 -> UnauthorizedException()
                403 -> ForbiddenException()
                429 -> VertexModelsException("Google 模型列表请求过于频繁（429），请稍后重试")
                in 500..599 -> VertexModelsException("Google 服务暂时不可用（${response.code}），请稍后重试")
                else -> VertexModelsException("Google 模型列表获取失败（${response.code}），请手动填写模型名")
            }
        }
        val body = response.body ?: throw VertexModelsException(PARSE_FAILED)
        if (body.contentLength() > ModelCatalogParser.MAX_RESPONSE_BYTES) throw VertexModelsException(TOO_LARGE)
        val source = body.source()
        if (source.request(ModelCatalogParser.MAX_RESPONSE_BYTES + 1L)) throw VertexModelsException(TOO_LARGE)
        return try {
            json.decodeFromString<PublisherModelsPageDto>(source.readUtf8())
        } catch (_: Exception) {
            logger.warn("Vertex model list parsing failed")
            throw VertexModelsException(PARSE_FAILED)
        }
    }

    private fun networkError(error: IOException): IOException =
        VertexModelsException("无法连接 Google（${error.javaClass.simpleName}），请检查网络后重试")

    @Serializable
    internal data class PublisherModelsPageDto(
        @SerialName("publisherModels") val publisherModels: List<PublisherModelDto> = emptyList(),
        @SerialName("nextPageToken") val nextPageToken: String? = null,
    )

    @Serializable
    internal data class PublisherModelDto(
        @SerialName("name") val name: String = "",
    )

    companion object {
        private const val NAME_PREFIX = "publishers/google/models/"
        private const val PAGE_SIZE = 100
        private const val MAX_PAGES = 20
        private const val CANCELLED = "模型列表请求已取消"
        private const val PARSE_FAILED = "Google 模型列表格式无法解析，请手动填写模型名"
        private const val TOO_LARGE = "Google 模型列表响应过大，请手动填写模型名"
        private const val FORBIDDEN = "Google 拒绝访问模型列表（403）：请确认登录账号在该项目有 Vertex AI 权限，" +
            "且项目已启用 Vertex AI API"

        /** `publishers/google/models/<id>` → `google/<id>`；结构不符或 ID 异常的条目直接丢弃。 */
        internal fun modelIdOf(name: String): String? {
            val id = name.trim().takeIf { it.startsWith(NAME_PREFIX) }?.removePrefix(NAME_PREFIX) ?: return null
            if (id.isEmpty() || id.length > ModelCatalogParser.MAX_MODEL_ID_LENGTH - "google/".length) return null
            if (id.any { it == '/' || it.isWhitespace() || it.isISOControl() }) return null
            return "google/$id"
        }
    }
}
