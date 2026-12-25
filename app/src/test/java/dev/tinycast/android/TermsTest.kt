package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

/** One thing has one name on every screen. */
class TermsTest {
    private fun text(tag: String, name: String) = StringFiles.entries(tag).single { it.name == name }.forms.values.single()

    @Test fun japaneseFavoritesHaveOneName() {
        assertEquals("よく使う項目", text("ja", "favorites"))
        assertEquals(emptyList<String>(), StringFiles.entries("ja").filter { entry -> entry.forms.values.any { "お気に入り" in it } }.map { it.name })
    }

    @Test fun anExtensionThatAsksForAiNamesTheChatsAsTheChatScreenDoes() {
        for ((tag, chats) in listOf("en" to "chats", "de" to "Chats", "es" to "chats", "fr" to "conversations", "ja" to "チャット", "ko" to "채팅", "pt" to "chats", "ru" to "чаты", "zh-Hans" to "聊天"))
            for (name in listOf("extensions_wants_to_send_text_to_with_the_key_from_your", "ai_delete_all_chats")) assertTrue("$tag: $name", chats in text(tag, name))
    }
}
