package com.muxuechat.domain.model

/**
 * 用户在故事里扮演谁。
 *
 * 库里仍是 `narrativePerspective` / `plotSuggestionPerspective` 两列（不改 schema），
 * 本枚举与两列的互转集中在这里：读只看「建议方向」列，写出规范的一对。
 */
enum class RpPlayMode(
    val narrativeStorageValue: String,
    val suggestionStorageValue: String,
) {
    /** 用户扮演角色卡人物，主角档案里的人物、配角与旁白由 AI 书写。 */
    ROLE_CARD_CHARACTER(
        narrativeStorageValue = "ROLE_CARD",
        suggestionStorageValue = "ROLE_CARD",
    ),

    /** 用户扮演主角，角色卡人物、配角与旁白由 AI 书写。 */
    PROTAGONIST(
        narrativeStorageValue = "PROTAGONIST_SECOND_PERSON",
        suggestionStorageValue = "PROTAGONIST",
    ),
    ;

    companion object {
        /** 只影响没有 RP 配置行的新会话。 */
        val DEFAULT = ROLE_CARD_CHARACTER

        /** 按「建议方向」归类；`narrativePerspective` 列不参与判定，未知值一律视为主角。 */
        fun fromStorage(
            @Suppress("UNUSED_PARAMETER") narrativePerspective: String?,
            plotSuggestionPerspective: String?,
        ): RpPlayMode =
            if (plotSuggestionPerspective == ROLE_CARD_CHARACTER.suggestionStorageValue) {
                ROLE_CARD_CHARACTER
            } else {
                PROTAGONIST
            }
    }
}
