package com.muxuechat.presentation.common

import com.muxuechat.domain.model.*
import com.muxuechat.presentation.chat.rpMarkerAvailability
import com.muxuechat.presentation.settings.sections.BaseUrlValidation
import com.muxuechat.presentation.settings.sections.validateBaseUrl
import org.junit.Assert.*
import org.junit.Test

class ModelPresentationTest {
    @Test fun largeDirectoryHasBoundedEditorWindowAndCanFindLastEntry() {
        val all = (1..2000).map { "fixture-model-$it" }
        val first = ModelListWindow.of(all, listOf("retired-selection"), "", 8)
        assertEquals(9, first.pinned.size + first.others.size)
        assertEquals(listOf("retired-selection"), first.pinned)
        assertEquals(1992, first.hiddenCount)
        val search = ModelListWindow.of(all, listOf("retired-selection"), "model-2000", 8)
        assertEquals(listOf("fixture-model-2000"), search.others)
        assertTrue(search.pinned.isEmpty())
    }

    @Test fun missingSelectionAndLegacyNameRemainVisible() {
        val id = DeepSeekModels.V4_FLASH_VISION_EXP
        val directory = DeepSeekModels.directory(id, listOf(DeepSeekModels.FLASH))
        val notes = ModelNotes.deepSeekNotes(id, directory, null).map { it.text }
        assertTrue(directory.visibleModelIds.contains(id))
        assertTrue(notes.contains(ModelNotes.LEGACY_FLASH_ID))
        // D8：不标注任何模型的图片能力，视觉实验旧名也只说明它是旧名。
        assertTrue(notes.none { "图片" in it })
        assertEquals(
            listOf(ModelNotes.LEGACY_FLASH_ID),
            ModelNotes.deepSeekCapabilityNotes(DeepSeekModels.V4_FLASH_VISION_EXP).map { it.text },
        )
        val legacyText = ModelNotes.deepSeekCapabilityNotes(DeepSeekModels.V4_FLASH).map { it.text }
        assertEquals(listOf(ModelNotes.LEGACY_FLASH_ID), legacyText)
        assertTrue(notes.any { "仍保留当前选择" in it })
        assertTrue(notes.any { "内置已知值" in it })
        val marker = ChatSettings(model = id).rpMarkerAvailability()
        assertFalse(marker.isAvailable)
        assertFalse(marker.unavailableReason.orEmpty().contains("不是 DeepSeek V4"))
    }

    @Test fun noModelIsAnnotatedWithImageCapability() {
        // D8：App 不判断模型是否支持图片，图片入口始终可用，模型行也不写任何图片能力说明。
        val directory = DeepSeekModels.directory(DeepSeekModels.FLASH, emptyList())
        val notes = ModelNotes.deepSeekNotes(DeepSeekModels.FLASH, directory, null).map { it.text }
        assertTrue(ModelNotes.deepSeekCapabilityNotes(DeepSeekModels.FLASH).isEmpty())
        assertTrue(notes.none { "图片" in it || "文本输入" in it })
        assertFalse(notes.contains(ModelNotes.LEGACY_FLASH_ID))
        assertTrue(ModelNotes.deepSeekNotes(DeepSeekModels.V4_PRO, directory, null).none { "图片" in it.text || "旧名" in it.text })
    }

    @Test fun rpMarkerHintNamesCurrentVerifiedModels() {
        val reason = ChatSettings(model = "fixture-unknown").rpMarkerAvailability().unavailableReason.orEmpty()
        assertTrue(reason.contains(DeepSeekModels.FLASH))
        assertTrue(reason.contains(DeepSeekModels.V4_PRO))
        assertFalse(reason.contains(DeepSeekModels.V4_FLASH))
    }

    @Test fun unknownNameDoesNotInventCapabilitiesAndOverrideHasPriority() {
        val id = "fixture-v4-vision-1m"
        val directory = DeepSeekModels.directory(id, listOf(id))
        val unknown = ModelNotes.deepSeekNotes(id, directory, null)
        assertEquals(1, unknown.size)
        assertTrue(unknown.single().text.contains("回退"))
        assertFalse(unknown.single().text.contains("图片"))
        val configured = ModelNotes.deepSeekNotes(id, directory, 65536)
        assertTrue(configured.single().text.contains("手动配置"))
        assertFalse(configured.single().text.contains("回退"))
    }

    /** 模型面板必须与上下文预算同口径：Vertex 已核实的模型显示内置窗口，同名模型挂在中转下仍是未知。 */
    @Test fun vertexModelRowsUseBuiltInWindowLikeTheContextBudget() {
        val models = listOf("google/gemini-4-argon", "google/gemini-4-carbon", "google/gemini-4-hydrogen")
        val google = CustomProvider(
            id = "g",
            name = "Google Vertex",
            baseUrl = "",
            googleProjectId = "test-project-01",
            models = models,
            selectedModel = models.first(),
            authKind = ProviderAuthKind.GOOGLE_OAUTH,
        )
        models.forEach { model ->
            assertTrue(model, ModelNotes.customProviderNotes(google, model).single().text.contains("内置已知值"))
        }
        val unknown = ModelNotes.customProviderNotes(google, "google/text-embedding-005").single()
        assertTrue(unknown.text.startsWith(ModelNotes.UNKNOWN_WINDOW_PREFIX))
        // 未知窗口是常态，不在模型面板每行标红（面板只显示 CAUTION）。
        assertEquals(ModelNoteTone.NEUTRAL, unknown.tone)
        val overridden = google.copy(modelContextWindows = mapOf(models[1] to 200_000L))
        assertTrue(ModelNotes.customProviderNotes(overridden, models[1]).single().text.contains("手动配置"))

        val relay = CustomProvider(id = "k", name = "中转", baseUrl = "https://example.com/v1", models = models)
        assertTrue(
            ModelNotes.customProviderNotes(relay, models[2]).single().text.startsWith(ModelNotes.UNKNOWN_WINDOW_PREFIX),
        )
    }

    @Test fun sourceAndRefreshStateAreExplicit() {
        assertTrue(describeDirectorySource(DeepSeekModels.directory("fixture", emptyList())).contains("内置兜底"))
        assertTrue(describeDirectorySource(DeepSeekModels.directory("fixture", listOf("fixture"))).contains("服务器目录缓存"))
        assertEquals("从未成功刷新", describeLastRefreshed(0))
        assertEquals("正在刷新…", describeRefreshAction(true, false))
        assertEquals("其他列表刷新中", describeRefreshAction(false, true))
    }

    @Test fun reasoningLabelsAndSamplingConditionsRespectProtocol() {
        assertEquals(setOf("轻度思考", "深度思考", "最大强度"), ReasoningEffort.entries.map { it.displayName }.toSet())
        assertFalse(ChatSettings(thinkingMode = ThinkingMode.ENABLED).samplingParametersEffective)
        assertTrue(ChatSettings(thinkingMode = ThinkingMode.DISABLED).samplingParametersEffective)
    }

    @Test fun urlValidationDistinguishesInvalidAndCleartext() {
        assertTrue(validateBaseUrl("").isError)
        assertTrue(validateBaseUrl("not-a-url").isError)
        assertTrue(validateBaseUrl("https://example.com/v1?token=fixture").isError)
        assertTrue(validateBaseUrl("http://example.com/v1") is BaseUrlValidation.Cleartext)
        assertTrue(validateBaseUrl("https://example.com/v1") is BaseUrlValidation.Secure)
    }
}
