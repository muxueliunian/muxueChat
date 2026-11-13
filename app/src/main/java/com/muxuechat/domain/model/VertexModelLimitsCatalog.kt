package com.muxuechat.domain.model

/**
 * 某个模型的官方 token 上限。
 *
 * [contextWindowTokens] 是输入与输出共用的总窗口；单次请求的输出上限按是否流式分开，
 * 因为 Gemini 4 Argon / Carbon 的官方文档对两者给了不同的数字。
 */
data class ModelTokenLimits(
    val contextWindowTokens: Long,
    val maxOutputTokensStreaming: Int,
    val maxOutputTokensNonStreaming: Int,
) {
    fun maxOutputTokens(stream: Boolean): Int =
        if (stream) maxOutputTokensStreaming else maxOutputTokensNonStreaming
}

/**
 * Google Vertex 供应商下，已按官方文档核实的模型 token 上限（用户 2026-11-14 批准）。
 *
 * Vertex 的模型列表接口（Model Garden `publishers/google/models`）只返回 ID 与发布阶段，
 * 不返回任何 token 上限（2026-11-14 实测，含 FULL 视图），所以上限只能来自这张表。
 *
 * 规则（与 [ReasoningEffortCatalog] 相同）：
 * - 只对认证类型为 [ProviderAuthKind.GOOGLE_OAUTH] 的供应商生效，不按名称或地址判断；
 * - 只认**完整模型 ID**：`google/<id>` 或不带命名空间的 `<id>`，不按版本号、前缀猜；
 * - 解析优先级不变：用户逐模型覆盖 → 本表 → 32K 回退。
 *
 * 数据来源：docs.cloud.google.com/gemini-enterprise-agent-platform/models/gemini/<slug>
 * 的「Token limits」表，以及 Gemini 4 页面的「single foreground segment」一句，2026-11-14 逐页核对原文。
 * 未收录：2.5 系列（文档写明 2026-10-20 退役）、Omni 1.2 Flash（视频生成模型，文档没有上下文窗口一项）、
 * TTS / embedding / 图像 / transcribe / live 等非聊天模型。新模型发布后按同样方式补完整 ID 与核实日期。
 */
object VertexModelLimitsCatalog {
    private const val NAMESPACE = "google/"
    private const val WINDOW_1M = 1_048_576L

    /** Gemini 3.x：Maximum output tokens 65,536，流式与非流式不区分。 */
    private val GEMINI_3 = ModelTokenLimits(WINDOW_1M, 65_536, 65_536)

    /**
     * Argon / Carbon：单段输出流式 65,536、非流式 32,768。文档的 1,048,576 输出指长解码（Interactions API /
     * v1beta1 GenerateContent）；openapi 端点能否用长解码未验证，这里按单段上限收敛。
     */
    private val GEMINI_4_SPLIT = ModelTokenLimits(WINDOW_1M, 65_536, 32_768)

    /** Hydrogen：单段输出 65,536（streaming or non-streaming）。 */
    private val GEMINI_4_HYDROGEN = ModelTokenLimits(WINDOW_1M, 65_536, 65_536)

    private val byModelId: Map<String, ModelTokenLimits> = buildMap {
        listOf("gemini-4-argon", "gemini-4-carbon").forEach { put(it, GEMINI_4_SPLIT) }
        put("gemini-4-hydrogen", GEMINI_4_HYDROGEN)
        listOf(
            "gemini-3.8-flash",
            "gemini-3.7-flash",
            "gemini-3.6-flash",
            "gemini-3.5-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3.1-pro-preview",
            "gemini-3-flash-preview",
        ).forEach { put(it, GEMINI_3) }
    }

    /** 只有 Google Vertex 供应商才查表；其他供应商背后是谁与 App 无关，一律 null。 */
    fun limitsFor(provider: CustomProvider?, modelId: String): ModelTokenLimits? {
        if (provider?.usesGoogleOAuth != true) return null
        val trimmed = modelId.trim()
        val bare = if (trimmed.startsWith(NAMESPACE)) trimmed.removePrefix(NAMESPACE) else trimmed
        return bare.takeIf { it.isNotEmpty() && '/' !in it }?.let(byModelId::get)
    }
}
