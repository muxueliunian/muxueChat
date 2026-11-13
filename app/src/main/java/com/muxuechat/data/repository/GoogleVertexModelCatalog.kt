package com.muxuechat.data.repository

import com.muxuechat.data.remote.VertexPublisherModelsClient
import com.muxuechat.domain.model.CustomProvider

/** Google Vertex 的模型目录来源。单独成接口，方便设置仓库的测试替换它。 */
interface GoogleVertexModelCatalogSource {
    /** [projectId] 只在 403 后作为配额项目重试使用；非法或空时不重试。 */
    suspend fun listModels(projectId: String): List<String>
}

/**
 * 用当前 Google 登录拉取 Vertex 模型目录。
 *
 * 与聊天请求相同：token 每次向 Play 服务静默索取、只留在内存里；401 时强制刷新一次再试，
 * 仍被拒就提示重新登录。调用方不得在设置锁内调用（取 token 可能是 IPC）。
 *
 * 403 时带上 `x-goog-user-project`（用户填写的项目 ID）重试一次：gcloud 用户凭据实测必须带它，
 * Android OAuth 客户端理应以自身所在项目为配额项目而不需要，但未经真机验证，所以只作兜底，
 * 不默认发送（只有 `roles/aiplatform.user` 的账号没有 `serviceusage.services.use`，默认发反而会被拒）。
 */
internal class GoogleVertexModelCatalog(
    private val client: VertexPublisherModelsClient,
    private val accessTokens: GoogleAccessTokenSource,
) : GoogleVertexModelCatalogSource {
    override suspend fun listModels(projectId: String): List<String> {
        val quotaProject = projectId.trim().takeIf(CustomProvider::isValidGoogleProjectId)
        val token = accessTokens.acquireAccessToken()
        return try {
            listWithQuotaFallback(token, quotaProject)
        } catch (_: VertexPublisherModelsClient.UnauthorizedException) {
            val refreshed = accessTokens.acquireAccessToken(forceRefresh = true)
            try {
                listWithQuotaFallback(refreshed, quotaProject)
            } catch (_: VertexPublisherModelsClient.UnauthorizedException) {
                throw GoogleAuthRequiredException.rejected()
            }
        }
    }

    private suspend fun listWithQuotaFallback(token: String, quotaProject: String?): List<String> =
        try {
            client.listModels(token)
        } catch (forbidden: VertexPublisherModelsClient.ForbiddenException) {
            if (quotaProject == null) throw forbidden
            client.listModels(token, quotaProjectId = quotaProject)
        }
}
