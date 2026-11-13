package com.muxuechat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

/** 「拉取列表 ≠ 启用列表」：勾选只影响聊天面板默认列出哪些，空表等于不筛选。 */
class CustomProviderEnabledModelsTest {
    private val provider = CustomProvider(
        id = "g",
        name = "Google Vertex",
        baseUrl = "",
        models = listOf("google/a", "google/b", "google/c", "google/tts"),
        selectedModel = "google/a",
    )

    @Test
    fun noSelection_listsEverything() {
        assertEquals(provider.models, provider.pickerModelIds())
    }

    @Test
    fun enabledModels_limitDefaultListButShowAllAndSearchIgnoreIt() {
        val curated = provider.copy(enabledModels = listOf("google/b", "google/c"))

        // 当前选择不在勾选里也必须出现，否则用户会以为选择丢了。
        assertEquals(listOf("google/b", "google/c", "google/a"), curated.pickerModelIds())
        assertEquals(provider.models, curated.pickerModelIds(showAll = true))
    }

    @Test
    fun enabledModelMissingFromLatestRefresh_staysVisible() {
        val curated = provider.copy(enabledModels = listOf("google/retired"), selectedModel = "google/retired")
        assertEquals(listOf("google/retired"), curated.pickerModelIds())
    }

    /** 勾选项这次刷新没再列出时，设置页仍要列出它，否则再也没有地方取消勾选。 */
    @Test
    fun settingsList_keepsTickedModelsDroppedByRefresh() {
        val curated = provider.copy(enabledModels = listOf("google/b", "google/retired"))
        assertEquals(provider.models + "google/retired", curated.settingsModelIds())
        assertEquals(provider.models, provider.settingsModelIds())
    }

    @Test
    fun toggleAndNormalize() {
        val once = provider.copy(enabledModels = provider.toggleEnabled(" google/b "))
        assertEquals(listOf("google/b"), once.enabledModels)
        assertEquals(emptyList<String>(), once.toggleEnabled("google/b"))

        val messy = provider.copy(enabledModels = listOf(" google/b", "", "google/b", "google/c ")).normalized()
        assertEquals(listOf("google/b", "google/c"), messy.enabledModels)
    }
}
