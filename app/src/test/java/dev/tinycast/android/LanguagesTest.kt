package dev.tinycast.android

import dev.tinycast.android.updates.UpdateProblem
import dev.tinycast.android.updates.UpdateState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test

class LanguagesTest {
    @get:Rule val english = EnglishText()

    @Test fun readsTheTagsAndroidUses() {
        assertEquals(AppLanguage.GERMAN, AppLanguage.of("de"))
        assertEquals(AppLanguage.GERMAN, AppLanguage.of("de-AT"))
        assertEquals(AppLanguage.PORTUGUESE, AppLanguage.of("pt-BR"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.of("zh-Hans"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.of("zh-Hans-CN"))
        assertEquals(AppLanguage.CHINESE, AppLanguage.of("zh-CN"))
        AppLanguage.entries.forEach { assertEquals(it, AppLanguage.of(it.tag)) }
    }

    @Test fun followsTheSystemForAnythingElse() {
        assertNull(AppLanguage.of(null)); assertNull(AppLanguage.of("")); assertNull(AppLanguage.of("it")); assertNull(AppLanguage.of("ar-EG"))
        // Droidcast has no Traditional Chinese, and Simplified would be the wrong script.
        assertNull(AppLanguage.of("zh-Hant")); assertNull(AppLanguage.of("zh-Hant-TW"))
    }

    @Test fun everyLanguageSaysWhichItIs() = AppLanguage.entries.forEach { language ->
        Languages.use(FileWords(language.tag))
        assertEquals(language.tag, tr(R.string.language_tag))
        assertEquals(language.locale.language, Languages.locale.language)
    }

    @Test fun commandsAreFoundByTheirNameInBothLanguages() {
        Languages.use(FileWords("de"), english = FileWords("en"))
        val commands = SystemSettings.commands()
        listOf("bluetooth settings", "Bluetooth-Einstellungen").forEach { assertEquals(it, "system:bluetooth", CommandSearch.find(commands, it, emptySet(), emptyMap()).first().id) }
        Languages.use(FileWords("en"))
        assertEquals("", SystemSettings.commands().first().englishName)
    }

    @Test fun valuesGoWhereTheLanguageWantsThem() {
        assertEquals("1 command", trCount(R.plurals.settings_commands, 1))
        assertEquals("3 commands", trCount(R.plurals.settings_commands, 3))
        Languages.use(FileWords("ja"))
        assertEquals(1, Regex("3").findAll(trCount(R.plurals.settings_commands, 3)).count())
    }

    @Test fun namesSortTheWayTheLanguageDoes() {
        Languages.use(FileWords("de"))
        assertEquals(listOf("Oper", "Öse", "Post"), listOf("Post", "Öse", "Oper").sortedWith(Languages.byName()))
    }

    @Test fun namesThatDroidcastGivesAreStoredInEnglish() {
        val command = SavedItem("custom:1", "Call", CustomSpec(CustomAction.INTENT, intentAction = "android.intent.action.VIEW").encode().toString())
        val backup = CustomCommands.encodeBackup(listOf(command)).toString()
        Languages.use(FileWords("de"))
        assertEquals("Untitled", NoteTitles.claim(emptyList()))
        assertEquals("Ohne Titel", NoteTitles.shown("Untitled")); assertEquals("Ohne Titel 2", NoteTitles.shown("Untitled 2"))
        assertEquals("Untitled plans", NoteTitles.shown("Untitled plans"))
        assertEquals("Argument", TemplateEngine.DEFAULT_ARGUMENT)
        assertEquals(backup, CustomCommands.encodeBackup(listOf(command)).toString())
    }

    @Test fun aMessageThatStaysOnTheScreenFollowsTheLanguage() {
        val update = UpdateState(); val refused = NoteDrafts.NOT_STORED; val failed = UpdateProblem(R.string.custom_invalid_update_version)
        val english = listOf(update.message, refused.message, failed.message)
        Languages.use(FileWords("de"))
        val german = listOf(update.message, refused.message, failed.message)
        assertEquals("Ungültige Update-Version", failed.message)
        english.zip(german).forEach { (before, now) -> assertNotEquals(before, now) }
    }
}
