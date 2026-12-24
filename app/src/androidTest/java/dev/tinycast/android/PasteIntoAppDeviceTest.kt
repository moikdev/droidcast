package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Until
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PasteIntoAppDeviceTest : PasteDeviceTestBase() {
    private fun select(title: String) {
        // Enter waits while the on-screen keyboard still underlines the last word. The space ends that word.
        compose.onNodeWithTag("search").performTextReplacement("$title "); compose.waitForIdle()
        assertEquals(title, onMain { activity()!!.store.results().first().title })
    }

    @Test fun enterReplacesTheSelectionOnceHoweverOftenItIsPressed() {
        openFixture("plain", "--es text Hello_world --ei from 0 --ei until 5"); openPalette(); select("Paste test clip")
        compose.onNodeWithTag("primary-action", useUnmergedTree = true).assertExists()
        onMain {
            val palette = activity()!!
            repeat(3) { palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)); palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)) }
        }
        closed(); assertField(0, "PASTED_world")
        // The palette can be opened and used again over the same field.
        openPalette(); select("Paste test plain"); enter(); closed()
        assertField(0, "PASTEDSnippet text_world")
    }

    @Test fun pastesIntoAWebPageField() {
        for (browser in listOf(false, true)) {
            openFixture("webselect", "--ez browser $browser"); openPalette(); select("Paste test clip")
            compose.onNodeWithTag("result-clips:Paste-test-clip").performClick()
            closed(); assertField(3, "PASTED world")
        }
    }

    @Test fun pastesAFilledInSnippetIntoAWebEditor() {
        openFixture("webrich"); openPalette(); select("Paste test form"); enter()
        compose.onNodeWithTag("snippet-argument-Name").performTextReplacement("Sari")
        compose.onNodeWithTag("snippet-copy").assertIsEnabled()
        compose.onNodeWithTag("snippet-paste").performClick()
        closed(); assertEquals("Hi Sari", device.wait(Until.findObject(By.pkg(fixture).text("Hi Sari")), 5000)?.text)
    }

    /** The app behind may be the one that opened the link. */
    @Test fun aLinkedSnippetIsOnlyCopied() {
        fun open(link: String) {
            openFixture("plain")
            shell("am start -W -a android.intent.action.VIEW -d $link -p ${context.packageName}")
            // The palette resolves the link in an effect, which only runs while the test drives the Compose clock.
            compose.waitUntil(15_000) { onMain { activity()?.store?.commandLinks?.question != null } }
            onMain { activity()!!.apply { store.commandLinks.approve(store, ::execute, store.commandLinks.question!!, always = false) } }
            compose.waitForIdle()
        }
        open("droidcast://snippets/Paste-test-plain")
        until("copied") { activity()?.store?.message == "Copied to clipboard" }
        assertEquals("Snippet text", clipboard()); assertFalse("${fields()}", fields().any { "Snippet text" in it })
        onMain { activity()!!.finish() }; closed()
        open("droidcast://snippets/Paste-test-form?fallbackText=Sari")
        compose.onNodeWithTag("snippet-paste").assertDoesNotExist()
        compose.onNodeWithTag("snippet-copy").performClick()
        until("copied") { activity()?.store?.message == "Copied to clipboard" }
        assertEquals("Hi Sari", clipboard()); assertFalse("${fields()}", fields().any { "Sari" in it })
    }

    @Test fun pastesATappedEmoji() {
        openFixture("plain"); openPalette()
        onMain { activity()!!.store.apply { emoji.search("rocket"); dialog = "emoji" } }
        compose.waitUntil(10_000) { compose.onAllNodesWithContentDescription("rocket, ", substring = true).fetchSemanticsNodes().isNotEmpty() }
        compose.onAllNodesWithContentDescription("rocket, ", substring = true).onFirst().performClick()
        closed(); assertField(0, "🚀")
    }

    @Test fun neverPastesIntoAPasswordField() {
        for (focus in listOf("password", "shown", "webpassword")) {
            openFixture(focus, "--ez browser true"); openPalette(); select("Paste test clip"); enter(); closed()
            assertNotice(PasteResult.PASSWORD)
            // A password field reports dots, so look at its length instead of its text.
            assertEquals(focus, listOf("Password", "Shown password"), fields().subList(1, 3))
            assertFalse(focus, fields().any { it.length == "PASTED".length })
        }
        openPalette(); assertEquals("PASTED", clipboard())
    }

    @Test fun copiesWhenNoFieldIsSelected() {
        openFixture("none"); openPalette(); select("Paste test clip"); enter(); closed()
        assertCopied(PasteResult.NO_FIELD)
    }

    @Test fun copiesWhenOpenedOverTheHomeScreen() {
        shell("am force-stop $fixture"); device.pressHome(); Thread.sleep(1000)
        openPalette(); select("Paste test clip"); enter(); closed()
        assertCopied(PasteResult.NO_FIELD)
    }

    @Test fun copiesWhenTheAppBehindChanged() {
        openFixture("plain"); openPalette(); select("Paste test clip")
        // Another window of the same app, with a selected text field of its own.
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to dialog"); Thread.sleep(700)
        enter(); closed()
        assertCopied(PasteResult.OTHER_WINDOW)

        openFixture("plain"); openPalette(); select("Paste test clip")
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to close"); Thread.sleep(700)
        enter(); closed()
        assertCopied(PasteResult.OTHER_WINDOW)
    }

    @Test fun ctrlEnterAndTheActionsMenuCopyAndStayOpen() {
        openFixture("plain"); openPalette(); select("Paste test clip")
        onMain { activity()!!.dispatchKeyEvent(KeyEvent(0, 0, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON)) }
        compose.waitForIdle(); assertEquals("PASTED", clipboard())
        select("Paste test plain")
        compose.onNodeWithTag("actions-button").performClick()
        compose.onNodeWithTag("action-Paste Snippet").assertIsDisplayed()
        compose.onNodeWithTag("action-Copy Snippet").performClick()
        compose.waitForIdle(); assertEquals("Snippet text", clipboard())
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun onlyCopiesWhileTheSwitchOrTheServiceIsOff() {
        openFixture("plain")
        switch(false); openPalette(); select("Paste test clip"); enter(); compose.waitForIdle()
        assertEquals("PASTED", clipboard()); compose.onNodeWithTag("search").assertIsDisplayed()
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")

        // Turned off in Android settings while the palette is open.
        switch(true); openPalette(); select("Paste test plain"); service(false); enter(); compose.waitForIdle()
        assertEquals("Snippet text", clipboard()); compose.onNodeWithTag("search").assertIsDisplayed()
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun endsWithoutPastingWhenTheServiceStopsDuringTheWait() {
        openFixture("plain")
        // Window -1 never comes back, so the wait is still running when the service goes away.
        onMain { PasteIntoApp.start(context, -1) }
        service(false); Thread.sleep(2500)
        assertField(0, "Message")
    }

    @Test fun anAppThatAnswersTooLateGetsNoPasteAfterTheMessage() {
        openFixture("plain")
        val target = checkNotNull(onMain { PasteIntoApp.windowInFront(context) })
        onMain { context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("test", "PASTED")) }
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to stall"); Thread.sleep(500)
        onMain { PasteIntoApp.start(context, target.window) }
        assertNotice(PasteResult.NO_ANSWER)
        Thread.sleep(2500)
        assertField(0, "Message")
    }

    @Test fun pastesIntoTheHalfOfASplitScreenThatWasInUse() {
        shell("am start -W -S -a android.settings.SETTINGS"); openFixture("plain")
        if (Build.VERSION.SDK_INT < 32) {
            assertTrue(instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN))
            Thread.sleep(2000); shell("am start -a android.settings.SETTINGS")
        } else {
            val task = Regex("""Task\{\S+ #(\d+)[^}]*com\.android\.settings""").find(shell("dumpsys activity activities"))!!.groupValues[1]
            shell("dumpsys activity service SystemUIService WMShell splitscreen moveToSideStage $task 1")
        }
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 10_000)); Thread.sleep(2000)
        try {
            device.findObject(By.pkg(fixture).clazz("android.widget.EditText")).click(); Thread.sleep(1000)
            assertTrue("Both apps are on screen", device.hasObject(By.pkg("com.android.settings")) && device.hasObject(By.pkg(fixture)))
            openPalette(); select("Paste test clip"); enter(); closed()
            assertField(0, "PASTED")
        } finally { device.pressHome(); shell("am force-stop com.android.settings") }
    }

    @Test fun theSwitchInSettingsSaysWhatIsMissing() {
        switch(false); service(false)
        context.startActivity(Intent(context, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("settings-paste").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty() }
        compose.onNodeWithTag("settings-paste").performScrollTo().assertIsOff().performClick().assertIsOn()
        compose.onNodeWithText("Droidcast only copies.", substring = true).assertExists()
        assertTrue(prefs.getBoolean("pasteIntoApps", false))
        service(true); compose.waitForIdle()
        compose.onNodeWithText("On in Android Accessibility settings.", substring = true).assertExists()
        compose.onNodeWithTag("settings-paste").performScrollTo().performClick().assertIsOff()
        onMain { ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).forEach { it.finish() } }
    }
}
