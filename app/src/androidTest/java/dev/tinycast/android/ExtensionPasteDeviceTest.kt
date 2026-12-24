package dev.tinycast.android

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.*
import java.io.File
import org.json.JSONObject
import org.junit.AfterClass
import org.junit.Assert.*
import org.junit.Before
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith

/** An owned extension pastes through the shipping runtime into a separate app. */
@RunWith(AndroidJUnit4::class)
class ExtensionPasteDeviceTest : PasteDeviceTestBase() {
    companion object {
        private const val ID = "paste-fixture"
        private val target get() = InstrumentationRegistry.getInstrumentation().targetContext
        private val directory get() = File(target.filesDir, "extensions/$ID")
        private val storage get() = target.getSharedPreferences("extension-$ID", Context.MODE_PRIVATE)
        // Each script stores how it ended. That only works if the promise settles and the command may still finish its work.
        private const val SCRIPT = """
            const React=require('react'),api=require('@raycast/api'),h=React.createElement;
            const Script=Object.getPrototypeOf(async function(){}).constructor;
            const end=value=>api.LocalStorage.setItem('end',value);
            const run=async props=>{try{await end('done:'+(await new Script('api',props.arguments.script)(api)??''))}catch(e){await end('failed:'+e.message);throw e}};
        """
        @BeforeClass @JvmStatic fun install() {
            remove(); assertTrue(directory.mkdirs())
            File(directory, "list.js").writeText(SCRIPT + """
                module.exports.default=props=>h(api.List,null,h(api.List.Item,{title:'Ready',actions:h(api.ActionPanel,null,
                  h(api.Action.Paste,{title:'Paste name',content:'PASTED',onPaste:text=>end('pasted:'+text)}),
                  h(api.Action,{title:'Run script',onAction:()=>run(props)}))}));""")
            File(directory, "quiet.js").writeText("$SCRIPT module.exports.default=run;")
            File(directory, "plain.js").writeText("$SCRIPT module.exports.default=()=>api.Clipboard.paste('PASTED');")
            val argument = """"arguments":[{"name":"script","type":"text"}]"""
            File(directory, "package.json").writeText("""{"name":"$ID","commands":[{"name":"list","title":"Paste list","mode":"view",$argument},
                {"name":"quiet","title":"Paste quiet","mode":"no-view",$argument},{"name":"plain","title":"Paste plain","mode":"no-view"}]}""")
            File(directory, ".tinycast-store.json").writeText(StoreExtension(ID, ID, "Paste fixture extension", "", "Test", "test", "https://example.com", "", "", 3).json().toString())
        }
        @AfterClass @JvmStatic fun remove() {
            directory.deleteRecursively(); File(target.filesDir, "extension-data/$ID").deleteRecursively(); storage.edit().clear().commit()
        }
    }
    private val appName get() = context.packageManager.run { getApplicationLabel(getApplicationInfo(fixture, 0)).toString() }

    @Before fun forget() { storage.edit().clear().commit() }

    private fun run(command: String, script: String = "") {
        onMain { activity()!!.store.apply {
            val extension = extensions.installed.single { it.listing.id == ID }
            extensions.launch(extension, extension.commands.single { it.name == command }, mapOf("script" to script)); dialog = "extension-run"
        } }
        if (command == "list") compose.waitUntil(30_000) { compose.onAllNodesWithTag("extension-primary").fetchSemanticsNodes().isNotEmpty() }
    }
    private fun runScript() {
        compose.onNodeWithTag("extension-actions").performClick()
        compose.onNodeWithTag("extension-action-1").performClick()
    }
    private fun ended(): String {
        var end = ""
        until("the command heard how its paste ended") { end = JSONObject(storage.getString("local", "{}")!!).optString("end"); end.isNotEmpty() }
        return end
    }
    private fun question() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        // This question ignores a yes in its first half second.
        onMain { activity()!!.store.extensions.prompts.current!!.shownAt = 0 }
    }
    private fun copyOffer() {
        compose.waitUntil(30_000) { compose.onAllNodesWithTag("extension-paste-copy").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("extension-prompt").assertDoesNotExist()
        compose.onNodeWithTag("extension-paste-copy").performClick(); compose.waitForIdle()
        assertEquals("PASTED", clipboard())
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun aPasteActionReplacesTheSelectionOnceAndEndsTheCommand() {
        openFixture("plain", "--es text Hello_world --ei from 0 --ei until 5"); openPalette(); run("list")
        onMain {
            val palette = activity()!!
            repeat(3) { palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)); palette.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)) }
        }
        closed(); assertField(0, "PASTED_world")
        assertEquals("pasted:PASTED", ended()); destroyed(); assertNull(announced.poll())
        openPalette(); compose.onNodeWithTag("search").assertIsDisplayed(); assertEquals("PASTED", clipboard())
    }

    @Test fun aTappedActionPastesIntoAWebPage() {
        openFixture("webselect", "--ez browser true"); openPalette(); run("list")
        compose.onNodeWithTag("extension-primary").performClick()
        closed(); assertField(3, "PASTED world"); assertEquals("pasted:PASTED", ended())
    }

    @Test fun oneActionPastesOnceAndNeverFiles() {
        openFixture("plain"); openPalette()
        run("list", "const r=await Promise.allSettled([{file:'/owned'},{text:'ONE',html:'<b>ONE</b>'},'TWO'].map(v=>api.Clipboard.paste(v)));return r.map(v=>v.reason?.message??v.status).join('|')")
        runScript(); closed(); assertField(0, "ONE")
        assertEquals("done:Droidcast can paste text, not files|fulfilled|This command has already pasted", ended())
    }

    @Test fun aCommandThatPastesByItselfAsksFirst() {
        openFixture("plain"); openPalette()
        run("quiet", "await api.Clipboard.paste('SAFE\\u202e\\nnext')"); question()
        compose.onNodeWithText("Paste into $appName?").assertIsDisplayed()
        compose.onNodeWithText("Paste fixture extension wants to paste this text:").assertIsDisplayed()
        compose.onNodeWithTag("extension-prompt-text").assertTextEquals("SAFE[U+202E]\nnext")
        // The Enter that started the command may still repeat. It must not paste.
        enter(); compose.waitForIdle()
        if (compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty()) { compose.onNodeWithTag("extension-prompt-dismiss").assertIsFocused(); enter() }
        assertEquals("failed:You chose not to paste this text", ended())
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("extension-error").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("extension-error").assertTextEquals("You chose not to paste this text")
        assertFalse(clipboard().contains("SAFE"))
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")

        storage.edit().clear().commit(); openPalette(); run("quiet", "await api.Clipboard.paste('PASTED')"); question()
        compose.onNodeWithTag("extension-prompt-confirm").assertHeightIsAtLeast(androidx.compose.ui.unit.Dp(48f)).performClick()
        // The question closes only while the test drives the Compose clock.
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
        closed(); assertField(0, "PASTED"); assertEquals("done:", ended()); destroyed()
    }

    /** The extension draws a list whose selection callback is named like an action. Droidcast calls it without any choice. */
    @Test fun aCallbackNamedLikeAnActionIsNoChoice() {
        openFixture("plain"); openPalette()
        run("quiet", """AndroidHost.render(JSON.stringify({id:'r',type:'List',props:{onSelectionChange:{${'$'}fn:'x:onAction'}},children:[{id:'i',type:'List.Item',props:{id:'a',title:'Drawn'},children:[]}]}));
            await new Promise(r=>setTimeout(r,1500));await api.Clipboard.paste('PASTED')""")
        question(); compose.onNodeWithTag("extension-prompt-dismiss").performClick()
        assertEquals("failed:You chose not to paste this text", ended()); onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun anEnterStillHeldFromTheSearchChoosesNothing() {
        openFixture("plain"); openPalette(); run("list")
        fun enter(repeat: Int) = onMain { activity()!!.dispatchKeyEvent(KeyEvent(1, 1, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, repeat)) }
        for (repeat in 1..3) enter(repeat)
        Thread.sleep(1500); assertNotNull("Still open", onMain { activity() }); assertEquals("{}", storage.getString("local", "{}"))
        enter(0); closed(); assertField(0, "PASTED")
    }

    @Test fun pastesAskedForTogetherTakeOneQuestion() {
        openFixture("plain"); openPalette()
        run("quiet", "const r=await Promise.allSettled(['PASTED','TWO'].map(v=>api.Clipboard.paste(v)));return r.map(v=>v.reason?.message??v.status).join('|')")
        question(); compose.onNodeWithTag("extension-prompt-text").assertTextEquals("PASTED")
        compose.onNodeWithTag("extension-prompt-confirm").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty() }
        closed(); assertField(0, "PASTED"); assertEquals("done:fulfilled|This command has already pasted", ended())
    }

    @Test fun aCommandCannotRepeatItsQuestionAfterANo() {
        openFixture("plain"); openPalette()
        val no = "const no=async()=>{try{await api.Clipboard.paste('PASTED')}catch(e){return e.message}};"
        val again = JSONObject.quote(no + "return 'again:'+await no()")
        // Neither in the same run nor by starting itself again.
        run("quiet", no + "await no();await new Promise(r=>setTimeout(r,1500));await api.LocalStorage.setItem('second',await no());await api.launchCommand({name:'quiet',type:'userInitiated',arguments:{script:$again}})")
        question(); compose.onNodeWithTag("extension-prompt-dismiss").performClick()
        // The palette draws only while the rule waits, and the command needs it back in front.
        compose.waitUntil(30_000) { storage.getString("local", "")!!.let { "again:" in it || "failed:" in it } }
        assertEquals("done:again:You chose not to paste this text", ended())
        assertEquals("You chose not to paste this text", JSONObject(storage.getString("local", "{}")!!).optString("second"))
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun aTextTooHiddenToShowGetsNoQuestion() {
        openFixture("plain"); openPalette()
        run("quiet", "try{await api.Clipboard.paste('\\u202e'.repeat(42000));return 'pasted'}catch(e){return e.message}")
        compose.waitUntil(60_000) { storage.contains("local") || compose.onAllNodesWithTag("extension-prompt").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("extension-prompt").assertDoesNotExist()
        assertEquals("done:This text has too many hidden characters to show", ended())
        onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun aCommandOnSelectedTextPastesOverThatText() {
        openFixture("plain", "--es text Hello_world --ei from 0 --ei until 5")
        shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to process")
        until("palette over the selected text") { activity()?.let { it.store.textReview != null && !it.store.loading && !it.isTaskRoot && it.window.decorView.hasWindowFocus() } == true }
        onMain { activity()!!.store.clearTextReview() }
        run("quiet", "await api.Clipboard.paste('PASTED')"); question()
        compose.onNodeWithTag("extension-prompt-confirm").performClick()
        compose.waitUntil(15_000) { onMain { activity() } == null }
        assertField(0, "PASTED_world"); destroyed()
    }

    @Test fun anActionThatTakesLongAsksFirst() {
        openFixture("plain"); openPalette()
        run("list", "await new Promise(r=>setTimeout(r,${ExtensionPasteTurn.MILLIS + 500}));await api.Clipboard.paste('PASTED')")
        runScript(); question()
        compose.onNodeWithTag("extension-prompt-dismiss").performClick()
        assertEquals("failed:You chose not to paste this text", ended()); onMain { activity()!!.finish() }; closed(); assertField(0, "Message")
    }

    @Test fun neverPastesIntoAPasswordField() {
        for (focus in listOf("password", "shown", "webpassword")) {
            storage.edit().clear().commit()
            openFixture(focus, "--ez browser true"); openPalette(); run("list", "await api.Clipboard.paste('PASTED')"); runScript(); closed()
            assertNotice(PasteResult.PASSWORD); assertEquals("failed:" + PasteResult.PASSWORD.notice, ended()); destroyed()
            assertEquals(focus, listOf("Password", "Shown password"), fields().subList(1, 3))
            assertFalse(focus, fields().any { it.length == "PASTED".length })
        }
    }

    @Test fun copiesWhenTheAppBehindChanged() {
        for (change in listOf("dialog", "close")) {
            openFixture("plain"); openPalette(); run("list")
            shell("am broadcast -a dev.tinycast.android.test.CHANGE_PASTE --es to $change"); Thread.sleep(700)
            compose.onNodeWithTag("extension-primary").performClick(); closed()
            assertCopied(PasteResult.OTHER_WINDOW); onMain { activity()!!.finish() }; closed()
        }
    }

    @Test fun offersACopyWhileTheSwitchOrTheServiceIsOff() {
        openFixture("plain"); switch(false); openPalette(); run("list")
        compose.onNodeWithTag("extension-primary").performClick(); copyOffer()
        // Turned off in Android settings while the command is open.
        switch(true); openPalette(); run("list"); service(false)
        compose.onNodeWithTag("extension-primary").performClick(); copyOffer()
    }

    /** The app behind may be the one that sent the link. */
    @Test fun aLinkedCommandOnlyOffersACopy() {
        openFixture("plain")
        shell("am start -W -a android.intent.action.VIEW -d droidcast://ext/$ID/plain -p ${context.packageName}")
        compose.waitUntil(15_000) { onMain { activity()?.store?.commandLinks?.question != null } }
        onMain { activity()!!.apply { store.commandLinks.approve(store, ::execute, store.commandLinks.question!!, always = false) } }
        copyOffer()
    }

    @Test fun nothingIsPastedAfterLeavingAnOpenQuestion() {
        openFixture("plain"); openPalette(); run("quiet", "await api.Clipboard.paste('PASTED')"); question()
        val palette = onMain { activity()!! }
        onMain { palette.moveTaskToBack(true) }; closed(); Thread.sleep(1000)
        shell("am start -W -n $fixture/dev.tinycast.android.PasteFixtureActivity --activity-single-top")
        // Comes back without a new intent, so the question is still there.
        onMain { palette.getSystemService(android.app.ActivityManager::class.java).appTasks.single { it.taskInfo.id == palette.taskId }.moveToFront() }
        until("palette in front again") { activity() === palette && palette.store.pasteTarget != null }
        question(); compose.onNodeWithTag("extension-prompt-confirm").performClick()
        copyOffer()
    }

    @Test fun openingThePaletteAgainRightAfterAPasteKeepsItOpen() {
        openFixture("plain"); openPalette()
        run("list", "await api.Clipboard.paste('PASTED');await new Promise(r=>setTimeout(r,1500))"); runScript(); closed()
        assertField(0, "PASTED"); openPalette(); Thread.sleep(3000)
        assertNotNull("The new palette stays", onMain { activity() })
        compose.onNodeWithTag("search").assertIsDisplayed()
    }
}
