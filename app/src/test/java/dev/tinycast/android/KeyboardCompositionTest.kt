package dev.tinycast.android

import org.junit.Assert.*
import org.junit.Test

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
}
