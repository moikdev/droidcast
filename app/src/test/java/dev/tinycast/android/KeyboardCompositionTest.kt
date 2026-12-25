package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test
import java.util.Locale

class KeyboardCompositionTest {
    @Test fun wordsAKeyboardOnlyWantsToCorrectAreNotConversions() {
        for (word in listOf("", "face", "= 6x7", "café", "лицо", "πρόσωπο", "وجه", "चेहरा", "1️⃣", "\uD83D"))
            assertFalse(word, convertsText(word, "en"))
    }
    @Test fun eastAsianTextIsStillBeingConverted() {
        for (word in listOf("にほん", "ネコ", "日本", "ㄋㄧˇ", "한", "face 猫", "𠮷"))
            assertTrue(word, convertsText(word, "en"))
    }
    @Test fun latinLettersTypedForAnEastAsianLanguageAreStillBeingConverted() {
        for (language in listOf("zh", "yue", "ja", "ko")) {
            assertTrue(language, convertsText("nihao", language))
            assertTrue("A keyboard can keep its reading outside the editor", convertsText("", language))
        }
    }
    @Test fun keyboardLanguageComesFromItsTagThenItsLocaleThenTheDevice() {
        assertEquals("ja", inputLanguage("ja-JP", "en_US", Locale.ENGLISH))
        assertEquals("zh", inputLanguage("", "zh_CN", Locale.ENGLISH))
        assertEquals("ko", inputLanguage(null, "ko", Locale.ENGLISH))
        assertEquals("en", inputLanguage("en-US", "", Locale.JAPAN))
        for (none in listOf("", null)) assertEquals("ja", inputLanguage(none, none, Locale.JAPAN))
    }
}
