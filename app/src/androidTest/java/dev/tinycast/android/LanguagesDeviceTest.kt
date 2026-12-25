package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The device runs in English. Every test ends with the system's language again. */
@RunWith(AndroidJUnit4::class)
class LanguagesDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private var original = emptyMap<String, Any?>()
    private var scenario: ActivityScenario<out ComponentActivity>? = null

    @Before fun setup() { original = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap(); choose(null) }
    @After fun restore() { choose(null); scenario?.close(); restorePalettePreferences(context, original) }

    private fun choose(language: AppLanguage?) { InstrumentationRegistry.getInstrumentation().runOnMainSync { Languages.choose(language) } }
    private inline fun <reified T : ComponentActivity> launch(): T {
        var activity: T? = null
        scenario?.close()
        scenario = ActivityScenario.launch(T::class.java).also { it.onActivity { found -> activity = found } }
        compose.waitForIdle()
        return activity!!
    }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }

    @Test fun theLauncherChangesAtOnceAndKeepsWhatWasTyped() {
        val activity = launch<MainActivity>()
        search("bluetooth")
        listOf(AppLanguage.GERMAN to "Bluetooth-Einstellungen", AppLanguage.JAPANESE to "Bluetooth設定", null to "Bluetooth settings").forEach { (language, title) ->
            choose(language)
            compose.waitUntil(5000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("search").assertTextContains("bluetooth")
            scenario!!.onActivity { assertSame("the window was not started again", activity, it) }
        }
    }

    @Test fun aChosenLanguageStaysWhenTheDeviceTurnsAndGoesDark() {
        choose(AppLanguage.GERMAN)
        val activity = launch<MainActivity>(); val screen = ScreenChanges { activity }
        fun configuration() = activity.resources.configuration
        fun check() { compose.waitForIdle(); compose.onNodeWithText("Bluetooth-Einstellungen").assertExists(); assertEquals("de", configuration().locales[0].language) }
        search("bluetooth"); check()
        val width = configuration().screenWidthDp
        try {
            screen.change { turn() }; check(); assertNotEquals(width, configuration().screenWidthDp)
            screen.change { shell("cmd uimode night yes") }; check(); assertTrue(Appearance.systemDark)
            scenario!!.onActivity { assertSame("the window was not started again", activity, it) }
        } finally { screen.restore() }
    }

    @Test fun commandsAreFoundByTheirNameInEitherLanguage() {
        choose(AppLanguage.GERMAN)
        launch<MainActivity>()
        listOf("Bluetooth settings", "Bluetooth-Einstellungen").forEach {
            search(it)
            compose.onNodeWithTag("result-system:bluetooth").assertTextContains("Bluetooth-Einstellungen")
        }
        choose(AppLanguage.JAPANESE)
        listOf("Bluetooth settings", "Bluetooth設定").forEach {
            search(it)
            compose.onNodeWithTag("result-system:bluetooth").assertTextContains("Bluetooth設定")
        }
    }

    /** Links are written once and name the field in English. */
    @Test fun aLinkFillsItsFieldInEveryLanguage() {
        choose(AppLanguage.GERMAN)
        val store = launch<MainActivity>().store
        compose.waitUntil(20_000) { !store.loading }
        val arguments = Uri.encode("""{"Text":"2 + 2"}""")
        compose.runOnUiThread { store.commandLinks.receive(store, Intent(Intent.ACTION_VIEW, Uri.parse("droidcast://command/calculator?arguments=$arguments"))) }
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("link-value-Text").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("link-value-Text").assertTextEquals("2 + 2")
        compose.runOnUiThread { store.commandLinks.clear() }
    }

    @Test fun settingsOffersTheLanguagesAndGoesBackToTheSystem() {
        val activity = launch<SettingsActivity>()
        compose.runOnUiThread { activity.selectPage("general") }
        listOf(Triple("de", "Sprache", AppLanguage.GERMAN), Triple("ja", "言語", AppLanguage.JAPANESE), Triple("", "Language", null)).forEach { (tag, heading, language) ->
            compose.onNodeWithTag("settings-language-$tag").performScrollTo().performClick()
            compose.waitUntil(5000) { compose.onAllNodesWithText(heading).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("settings-language-$tag").assertIsSelected()
            assertEquals(language, Languages.chosen)
        }
    }

    @Test fun whatIsStoredAndBackedUpStaysTheSame() {
        val store = launch<MainActivity>().store
        compose.waitUntil(20_000) { !store.loading }
        compose.runOnUiThread { store.setAlias("system:bluetooth", "bt"); store.togglePin("system:bluetooth") }
        fun ids() = compose.runOnUiThread { store.commands().map { it.id }.sorted() }
        fun backup() = compose.runOnUiThread { BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet()).replace(Regex("\"created\\w*\":[^,]*"), "") }
        val before = ids() to backup()
        choose(AppLanguage.GERMAN)
        search("bt")
        compose.onNodeWithTag("result-system:bluetooth").assertTextContains("Bluetooth-Einstellungen")
        assertEquals(before, ids() to backup())
    }

    @Test fun aBackupMadeInOneLanguageRestoresInAnother() {
        choose(AppLanguage.GERMAN)
        val data = BackupData(notes = listOf(SavedItem("notes:test", "Titel", "Text")), pins = setOf("calculator"), aliases = mapOf("system:bluetooth" to "bt"), usage = mapOf("calculator" to 3))
        val categories = BackupCategory.entries.toSet()
        val made = BackupCodec.encode(data, categories)
        listOf(AppLanguage.JAPANESE, null).forEach { language ->
            choose(language)
            val read = BackupCodec.decode(made)
            assertEquals(data, read.data); assertEquals(categories, read.categories)
            assertEquals(data, BackupPlanner.plan(BackupData(), read, categories, RestorePolicy.MERGE, emptyMap()).data)
        }
        choose(AppLanguage.GERMAN)
        val failure = assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode("[]") }
        assertEquals(tr(R.string.backup_choose_a_droidcast_json_backup), failure.said()!!.text)
    }

    /** A note under a saved reply holds the text's name, not its words. Notes from before that are shown as they are. */
    @Test fun aNoteUnderASavedReplyFollowsTheLanguage() {
        val name = "ai-language-test.db"; context.deleteDatabase(name)
        val chats = AiChatStore(context, name)
        try {
            choose(AppLanguage.GERMAN)
            val note = KeptText(R.string.ai_stopped) + KeptText.count(R.plurals.ai_rate_limit_reached_try_again_in_seconds, 1) + KeptText.raw("Bad key")
            val messages = listOf(note, KeptText.raw("Written in English long ago.")).map { AiSavedMessage(false, "Hi", AiMessageState.STOPPED, it) }
            chats.put(AiSavedChat("a", "Hello", 5), 0, messages, null)
            listOf(AppLanguage.JAPANESE, null).forEach { language ->
                choose(language)
                val expected = listOf(tr(R.string.ai_stopped), trCount(R.plurals.ai_rate_limit_reached_try_again_in_seconds, 1), "Bad key").joinToString("\n")
                assertEquals(listOf(expected, "Written in English long ago."), chats.messages("a").map { it.note!!.text })
            }
            assertEquals("Stopped.\nRate limit reached. Try again in 1 second.\nBad key", chats.messages("a").first().note!!.text)
        } finally { chats.close(); context.deleteDatabase(name) }
    }
}
