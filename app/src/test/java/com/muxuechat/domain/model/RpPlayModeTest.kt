package com.muxuechat.domain.model

import org.junit.Assert.assertEquals
import org.junit.Test

class RpPlayModeTest {

    @Test
    fun default_isRoleCardCharacter() {
        assertEquals(RpPlayMode.ROLE_CARD_CHARACTER, RpPlayMode.DEFAULT)
    }

    /** 读只看「建议方向」列：四种旧组合与未知值。 */
    @Test
    fun fromStorage_decodesBySuggestionColumnOnly() {
        // 旧默认组合
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("PROTAGONIST_SECOND_PERSON", "PROTAGONIST"))
        // 规范的角色卡组合
        assertEquals(RpPlayMode.ROLE_CARD_CHARACTER, RpPlayMode.fromStorage("ROLE_CARD", "ROLE_CARD"))
        // 混搭：正文列不参与判定
        assertEquals(RpPlayMode.ROLE_CARD_CHARACTER, RpPlayMode.fromStorage("PROTAGONIST_SECOND_PERSON", "ROLE_CARD"))
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("ROLE_CARD", "PROTAGONIST"))
    }

    @Test
    fun fromStorage_unknownOrMissingSuggestionValue_isProtagonist() {
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("ROLE_CARD", "OBSERVER"))
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("ROLE_CARD", ""))
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("ROLE_CARD", null))
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage(null, null))
        assertEquals(RpPlayMode.PROTAGONIST, RpPlayMode.fromStorage("THIRD_PERSON", "role_card"))
    }

    /** 写出的是规范的一对，库里的取值集合不变。 */
    @Test
    fun storageValues_areCanonicalPairs() {
        assertEquals("ROLE_CARD", RpPlayMode.ROLE_CARD_CHARACTER.narrativeStorageValue)
        assertEquals("ROLE_CARD", RpPlayMode.ROLE_CARD_CHARACTER.suggestionStorageValue)
        assertEquals("PROTAGONIST_SECOND_PERSON", RpPlayMode.PROTAGONIST.narrativeStorageValue)
        assertEquals("PROTAGONIST", RpPlayMode.PROTAGONIST.suggestionStorageValue)
    }

    @Test
    fun roundTrip_keepsMode() {
        RpPlayMode.entries.forEach { mode ->
            assertEquals(
                mode,
                RpPlayMode.fromStorage(mode.narrativeStorageValue, mode.suggestionStorageValue),
            )
        }
    }
}
