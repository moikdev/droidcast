package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.view.KeyEvent
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CustomCommandDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val prefs: SharedPreferences get() = instrumentation.targetContext.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val store get() = compose.activity.store
    private val owned = "Custom test"
    private val other = "dev.tinycast.android.test"
    private val caller = "dev.tinycast.android.ReviewedTextCallerActivity"
    private val keys = listOf("custom", "customEnabled", "pins", "aliases", "usage", "shortcuts")
    private lateinit var before: Map<String, Any?>
    private var watch: Instrumentation.ActivityMonitor? = null
    private val started = java.util.Collections.synchronizedList(ArrayList<Intent>())

    @Before fun setUp() {
        before = keys.associateWith { prefs.all[it] }
        compose.activityRule.scenario.onActivity { it.store.reset() }
        compose.waitForIdle()
    }
    @After fun restore() {
        watch?.let(instrumentation::removeMonitor)
        instrumentation.runOnMainSync {
            prefs.edit().also { edit -> before.forEach { (key, value) ->
                @Suppress("UNCHECKED_CAST")
                when (value) { null -> edit.remove(key); is String -> edit.putString(key, value); is Set<*> -> edit.putStringSet(key, value as Set<String>) }
            } }.commit()
        }
    }
    /** Records every activity the app starts, without opening it. */
    private fun intercept() {
        watch = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult { started += Intent(intent); return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null) }
        }.also(instrumentation::addMonitor)
    }
    private fun add(name: String, spec: CustomSpec): SavedItem {
        lateinit var item: SavedItem
        compose.runOnUiThread { item = store.custom.save(CustomDraft(title = "$owned $name", spec = spec)) }
        compose.waitForIdle()
        return item
    }
    private fun view(data: String = "", vararg extras: CustomExtra) = CustomSpec(CustomAction.INTENT, intentAction = Intent.ACTION_VIEW, data = data, extras = extras.toList())
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun open(id: String) { compose.onNodeWithTag("result-$id").performClick(); compose.waitForIdle() }
    private fun field(tag: String, value: String) { compose.onNodeWithTag(tag).performScrollTo().performTextReplacement(value); compose.waitForIdle() }
    private fun tap(tag: String) { settle(); compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
    /** The keyboard resizes the form outside Compose's clock, which can move a control between measuring and tapping it. */
    private fun settle() {
        var last: Any? = null; var since = 0L
        compose.waitUntil(10_000) {
            val now = compose.onNodeWithTag("shell-content-scroll").fetchSemanticsNode().boundsInRoot
            if (now != last) { last = now; since = android.os.SystemClock.uptimeMillis() }
            android.os.SystemClock.uptimeMillis() - since > 500
        }
    }
    private fun action(item: SavedItem, label: String) {
        compose.runOnUiThread { store.actionCommand = store.command(item.id); store.dialog = "actions" }
        compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-$label"))
        compose.onNodeWithTag("action-$label").performClick(); compose.waitForIdle()
    }
    private fun shell(command: String) = device.executeShellCommand(command).trim()

    @Test fun builtInTheEditorThenDeliversExactTypedValuesToAnotherApp() {
        search("Create a custom command"); open("new-custom-command")
        compose.onNodeWithTag("custom-save").performClick()
        compose.onNodeWithTag("custom-editor-error").assertTextEquals("Choose an app")
        tap("custom-action-INTENT"); compose.onNodeWithTag("custom-action-INTENT").assertIsSelected()
        field("custom-title", "$owned caller")
        compose.onNodeWithTag("custom-save").performClick()
        compose.onNodeWithTag("custom-editor-error").assertTextEquals("Add an action, or a package and activity")
        field("custom-package", other); field("custom-activity", caller)
        repeat(3) { tap("custom-extra-add") }
        field("custom-extra-name-0", "source")
        tap("custom-extra-value-0-insert"); compose.onNodeWithTag("custom-placeholder-Ask for a value").performClick(); compose.waitForIdle()
        field("custom-extra-name-1", "selectionStart"); field("custom-extra-value-1", "{argument name=\"From\"}")
        tap("custom-extra-type-1"); compose.onNodeWithTag("custom-type-INT").performClick(); compose.waitForIdle()
        field("custom-extra-name-2", "selectionEnd"); field("custom-extra-value-2", "seven")
        tap("custom-extra-type-2"); compose.onNodeWithTag("custom-type-INT").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("custom-save").performClick()
        compose.onNodeWithTag("custom-editor-error").assertTextEquals("“selectionEnd” needs a whole number")
        field("custom-extra-value-2", "7")
        // The draft belongs to the session, not the composition.
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("custom-title").performScrollTo().assertTextContains("$owned caller")
        compose.onNodeWithTag("custom-save").performClick(); compose.waitForIdle()

        search("$owned caller")
        val id = store.custom.items.single { it.title == "$owned caller" }.id
        assertEquals(id, store.results().first().id)
        open(id)
        val hostile = "; rm -rf ~ \$(id) \"q\" {date} #Intent;i.selectionStart=0;end"
        field("custom-argument-Name", hostile)
        compose.onNodeWithTag("custom-run").assertIsNotEnabled()
        compose.onNodeWithTag("custom-argument-From").assertTextContains("Required")
        field("custom-argument-From", "2; 3")
        compose.onNodeWithTag("custom-run-error").assertTextEquals("“selectionStart” needs a whole number")
        compose.onNodeWithTag("custom-run").assertIsNotEnabled()
        field("custom-argument-From", "2")
        compose.onNodeWithTag("custom-run").assertIsEnabled().performClick()
        val editor = device.wait(Until.findObject(By.pkg(other).res("android", "edit")), 10_000)
        assertNotNull("The other app did not open", editor)
        assertEquals(hostile, editor.text)
        assertTrue(device.wait(Until.hasObject(By.pkg(other).text("Selection 2 to 7")), 5000))
        device.pressHome()
    }

    // An address, a package and an extra are not prose. A message is.
    @Test fun onlySentTextIsAutocorrected() {
        fun check(tag: String, corrects: Boolean) = compose.onNodeWithTag(tag).performScrollTo().assertAutoCorrect(tag, corrects)
        val template = "{selection}{argument name=\"Place\"}"
        for ((name, spec) in listOf("intent" to view("geo:0,0?q=$template"), "message" to CustomSpec(CustomAction.SEND, text = template))) {
            val item = add(name, spec)
            search("$owned $name"); open(item.id)
            for (tag in listOf("custom-selection", "custom-argument-Place")) check(tag, corrects = name == "message")
            compose.onNodeWithTag("custom-cancel").performClick(); compose.waitForIdle()
            compose.runOnUiThread { editCustomCommand(store, item) }; compose.waitForIdle()
            check("custom-title", true)
            if (name == "message") check("custom-text", true) else {
                tap("custom-extra-add")
                for (tag in listOf("custom-intent-action", "custom-data", "custom-package", "custom-activity", "custom-extra-name-0", "custom-extra-value-0")) check(tag, false)
            }
            compose.runOnUiThread { store.reset() }; compose.waitForIdle()
        }
    }

    @Test fun everyActionBuildsOnlyTheIntentItDescribes() {
        val typed = view("TEL:{argument}", CustomExtra("t", ExtraType.TEXT, "1"), CustomExtra("i", ExtraType.INT, "1"), CustomExtra("l", ExtraType.LONG, "1"),
            CustomExtra("f", ExtraType.FLOAT, "1"), CustomExtra("d", ExtraType.DOUBLE, "1"), CustomExtra("b", ExtraType.BOOLEAN, "true")).copy(packageName = "com.example").intent()
        @Suppress("DEPRECATION") fun extra(name: String) = typed.extras!!.get(name)
        assertEquals(listOf<Any?>("1", 1, 1L, 1f, 1.0, true), listOf("t", "i", "l", "f", "d", "b").map(::extra))
        assertEquals("tel", typed.data!!.scheme); assertEquals("com.example", typed.`package`); assertNull(typed.component); assertEquals(0, typed.flags)
        val send = CustomSpec(CustomAction.SEND, "com.example", text = "Hi\n{x}").intent()
        assertEquals(Intent.ACTION_SEND, send.action); assertEquals("text/plain", send.type); assertEquals("com.example", send.`package`)
        assertEquals("Hi\n{x}", send.getStringExtra(Intent.EXTRA_TEXT))
        assertEquals(Intent.ACTION_CHOOSER, CustomSpec(CustomAction.SEND, text = "Hi").intent().action)
        val app = CustomSpec(CustomAction.APP, "com.example", "com.example.Main").intent()
        assertEquals("com.example.Main", app.component!!.className); assertTrue(app.hasCategory(Intent.CATEGORY_LAUNCHER))
    }

    @Test fun confirmationShowsTheRealValuesAndOnlyADeliberateKeyRuns() {
        val item = add("map", view("geo:0,0?q={argument name=\"Place\"}").copy(confirm = true))
        intercept()
        search("$owned map"); open(item.id)
        field("custom-argument-Place", "A&B #1")
        compose.onNodeWithTag("custom-detail-Data", useUnmergedTree = true).performScrollTo().assertTextEquals("geo:0,0?q=A%26B%20%231")
        compose.onNodeWithTag("custom-cancel").performClick(); compose.waitForIdle()
        assertNull(store.dialog); assertNull(store.custom.session); assertTrue(started.isEmpty())
        open(item.id)
        compose.onNodeWithTag("custom-argument-Place").assertTextContains("Required")
        field("custom-argument-Place", "A&B #1")
        val now = android.os.SystemClock.uptimeMillis()
        fun enter(action: Int, repeat: Int) = assertTrue(instrumentation.uiAutomation.injectInputEvent(KeyEvent(now, android.os.SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_ENTER, repeat, KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON,
            android.view.KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, android.view.InputDevice.SOURCE_KEYBOARD), true))
        enter(KeyEvent.ACTION_DOWN, 1); enter(KeyEvent.ACTION_UP, 0); compose.waitForIdle()
        assertTrue("A held key answered the confirmation", started.isEmpty())
        enter(KeyEvent.ACTION_DOWN, 0); enter(KeyEvent.ACTION_UP, 0)
        compose.waitUntil(5000) { started.isNotEmpty() }
        assertEquals("geo:0,0?q=A%26B%20%231", started.single().dataString)
    }

    @Test fun aCommandThatIsOffRunsFromNowhereUntilItIsReviewed() {
        val item = add("off", view("https://example.com/"))
        val chord = KeyChord(KeyEvent.KEYCODE_Y, ShortcutRules.CTRL or ShortcutRules.ALT)
        compose.runOnUiThread { store.togglePin(item.id); store.setAlias(item.id, "offtest"); store.setShortcut(item.id, chord) }
        intercept()
        action(item, "Turn off command")
        search("offtest"); assertTrue(store.results().none { it.id == item.id })
        compose.runOnUiThread { store.filter("Pinned") }; assertTrue(store.results().none { it.id == item.id })
        fun reviewed() { compose.waitUntil(5000) { store.dialog == "custom-review" }; compose.waitForIdle(); assertTrue(started.isEmpty()); compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle() }
        compose.runOnUiThread { ShortcutRuntime.dispatch(compose.activity, item.id, chord) }; reviewed()
        // A row that was drawn before the command was turned off.
        compose.runOnUiThread { compose.activity.execute(Command(item.id, item.title, "", Kind.CUSTOM)) }; reviewed()
        compose.runOnUiThread { compose.activity.execute(Command("custom-command-run", "", "")) }; compose.waitForIdle(); assertTrue(started.isEmpty())

        compose.runOnUiThread { store.filter(CustomCommands.CATEGORY) }; compose.waitForIdle()
        open(item.id)
        compose.onNodeWithTag("custom-detail-Data", useUnmergedTree = true).assertTextEquals("https://example.com/")
        compose.onNodeWithTag("custom-enable").performClick(); compose.waitForIdle()
        assertTrue(store.custom.isEnabled(item.id)); assertTrue("Turning on must not run", started.isEmpty())
        assertTrue(item.id in store.pins); assertEquals(chord, store.shortcutConfiguration.bindings[item.id])
        compose.runOnUiThread { ShortcutRuntime.dispatch(compose.activity, item.id, chord) }
        compose.waitUntil(5000) { started.isNotEmpty() }
        assertEquals("https://example.com/", started.single().dataString)
    }

    @Test fun missingPrivateAndRefusedTargetsSayWhyAndKeepThePaletteOpen() {
        fun failure(name: String, spec: CustomSpec): String {
            val item = add(name, spec)
            compose.runOnUiThread { compose.activity.execute(store.command(item.id)!!) }
            compose.waitForIdle()
            compose.onNodeWithTag("custom-run-error").assertIsDisplayed()
            val message = store.custom.session!!.failure!!()
            compose.onNodeWithTag("custom-cancel").performClick(); compose.waitForIdle()
            assertFalse(compose.activity.isFinishing); assertNull(store.usage[item.id])
            return message
        }
        assertEquals("com.example.missing isn't installed, or Android hides it from Droidcast.", failure("missing", CustomSpec(CustomAction.APP, "com.example.missing", "com.example.missing.Main")))
        assertEquals("$other has no activity called $other.Nope.", failure("class", CustomSpec(CustomAction.INTENT, other, "$other.Nope")))
        assertEquals("$other doesn't let other apps open dev.tinycast.android.KeyboardObservationActivity.",
            failure("private", CustomSpec(CustomAction.INTENT, other, "dev.tinycast.android.KeyboardObservationActivity")))
        assertEquals("No installed app can handle this action.", failure("nobody", CustomSpec(CustomAction.INTENT, intentAction = "com.example.NOBODY")))
        assertTrue(failure("call", CustomSpec(CustomAction.INTENT, intentAction = Intent.ACTION_CALL, data = "tel:5550100")).startsWith("Android blocked this."))
    }

    @Test fun restoredCommandsArriveOffWhateverTheirIdentityOrPolicy() {
        val local = add("local", view("https://example.com/local"))
        val gone = add("gone", view("https://example.com/gone"))
        compose.runOnUiThread { store.delete(gone.id) }
        val changed = local.copy(body = view("https://example.com/changed").encode().toString())
        val chord = KeyChord(KeyEvent.KEYCODE_U, ShortcutRules.CTRL or ShortcutRules.ALT)
        val document = BackupData(custom = listOf(changed, gone), shortcuts = ShortcutConfiguration(mapOf(gone.id to chord)))
        val categories = setOf(BackupCategory.CUSTOM, BackupCategory.SHORTCUTS)
        val text = BackupCodec.encode(document, categories)
        assertEquals(4, JSONObject(text).getInt("version")); assertEquals(document, BackupCodec.decode(text).data)
        assertThrows(IllegalArgumentException::class.java) { BackupCodec.decode(JSONObject(text).put("version", 3).toString()) }
        val file = java.io.File(instrumentation.targetContext.cacheDir, "custom-backup.json").apply { writeText(text) }
        fun apply(policy: RestorePolicy) {
            compose.runOnUiThread { store.readBackup(android.net.Uri.fromFile(file)) }
            compose.waitUntil(10_000) { store.dialog == "backup-preview" }
            compose.runOnUiThread { store.restorePolicy = policy; store.dialog = "backup-confirm" }
            compose.waitForIdle()
            compose.onNodeWithTag("backup-custom-warning").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("backup-confirm").performScrollTo().performClick()
            compose.waitUntil(10_000) { store.dialog == "backup" && !store.backupBusy }
        }
        try {
            apply(RestorePolicy.MERGE)
            assertEquals(local, store.custom.items.single { it.id == local.id }); assertTrue(store.custom.isEnabled(local.id))
            assertFalse("A deleted command came back on", store.custom.isEnabled(gone.id)); assertEquals(chord, store.shortcutConfiguration.bindings[gone.id])
            compose.runOnUiThread { store.custom.enable(gone) }
            apply(RestorePolicy.REPLACE)
            assertEquals(listOf(changed, gone), store.custom.items); assertTrue(store.custom.items.none { store.custom.isEnabled(it.id) })
            assertThrows(IllegalArgumentException::class.java) { compose.runOnUiThread { store.custom.enable(local) } }
        } finally { file.delete() }
    }

    @Test fun choicesAreRadioButtonsAndAnEmptyOneHasAName() {
        val item = add("choice", view("tel:{argument name=\"Size\" default=\"\" options=\"1, 2\"}", CustomExtra("n", ExtraType.TEXT, "{argument name=\"Size\"}")))
        intercept(); search("$owned choice"); open(item.id)
        val radio = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)
        compose.onNodeWithTag("custom-option-Size-").assertTextEquals("None").assert(radio).assertIsSelected()
        tap("custom-option-Size-2"); compose.onNodeWithTag("custom-option-Size-2").assert(radio).assertIsSelected()
        tap("custom-option-Size-")
        compose.onNodeWithTag("custom-run").assertIsEnabled().performClick()
        compose.waitUntil(5000) { started.isNotEmpty() }
        assertEquals("tel:", started.single().dataString); assertEquals("", started.single().getStringExtra("n"))
    }

    @Test fun aReviewShowsHiddenCharactersAndDoesNotCallAHiddenAppMissing() {
        val packages = compose.activity.packageManager
        // Android hides apps from each other since version 11. Before that, only a missing app can't be found.
        val hidden = if (android.os.Build.VERSION.SDK_INT < 30) "com.example.missing" else shell("pm list packages").lines().map { it.removePrefix("package:").trim() }
            .first { name -> name.isNotEmpty() && runCatching { packages.getApplicationInfo(name, 0) }.isFailure }
        val item = add("hidden", view("https://\u202Emoc.elpmaxe@evil.test/").copy(packageName = hidden))
        compose.runOnUiThread { store.custom.disable(item.id); compose.activity.execute(store.command(item.id)!!) }; compose.waitForIdle()
        compose.onNodeWithTag("custom-detail-Data", useUnmergedTree = true).performScrollTo().assertTextEquals("https://[U+202E]moc.elpmaxe@evil.test/")
        compose.onNodeWithTag("custom-detail-App", useUnmergedTree = true).performScrollTo().assertTextEquals("$hidden (not installed, or Android hides it)")
    }

    @Test fun theEndOfALongValueCanBeReadBeforeAnythingRuns() {
        val address = "https://trusted.example.com." + "a".repeat(3980) + "@evil.test/"
        val item = add("long", view(address).copy(confirm = true))
        search("$owned long"); open(item.id)
        compose.onNodeWithText("Only the first 4,000 of 4,019 characters are shown.").performScrollTo().assertIsDisplayed()
        compose.onNodeWithTag("custom-detail-Data-1").assertDoesNotExist()
        compose.onNodeWithTag("custom-detail-all-Data").assertContentDescriptionEquals("Show all of Data")
        tap("custom-detail-all-Data")
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("custom-detail-Data-1").performScrollTo().assertTextEquals(address.substring(4000))
        compose.onNodeWithTag("custom-detail-all-Data").assertDoesNotExist()
        tap("custom-cancel")
        compose.runOnUiThread { store.custom.disable(item.id); compose.activity.execute(store.command(item.id)!!) }
        tap("custom-detail-all-Data"); compose.onNodeWithTag("custom-detail-Data-1").performScrollTo().assertTextEquals(address.substring(4000))
    }
    @Test fun theAppSearchKeepsItsTextWhenTheScreenTurns() {
        fun shown() = compose.onNodeWithTag("custom-target-search").fetchSemanticsNode().config
        compose.runOnUiThread { editCustomCommand(store, null) }; compose.waitForIdle()
        tap("custom-action-APP"); tap("custom-target"); field("custom-target-search", "Sett")
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertEquals("Sett", shown()[SemanticsProperties.EditableText].text)
        assertEquals("Typing goes on where it stopped", androidx.compose.ui.text.TextRange(4), shown()[SemanticsProperties.TextSelectionRange])
        compose.onNodeWithTag("inline-back").performClick(); compose.waitForIdle(); tap("custom-target")
        assertEquals("", shown()[SemanticsProperties.EditableText].text)
    }
    @Test fun aSecondTapSavesNothingAndAnswersForNoOtherCommand() {
        intercept()
        compose.runOnUiThread { compose.activity.execute(Command("new-custom-command", "", "")); store.custom.draft!!.run { title = "$owned twice"; choose(CustomAction.SEND); text = "once" } }
        compose.waitForIdle()
        val save = compose.onNodeWithTag("custom-save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { save(); save() }; compose.waitForIdle()
        val saved = store.custom.items.filter { it.title == "$owned twice" }
        assertEquals(1, saved.size)
        val first = add("first", view("https://first.example").copy(confirm = true)); val second = add("second", view("https://second.example").copy(confirm = true))
        compose.runOnUiThread { compose.activity.execute(store.command(first.id)!!) }; compose.waitForIdle()
        val run = compose.onNodeWithTag("custom-run").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { compose.activity.execute(store.command(second.id)!!); run() }; compose.waitForIdle()
        assertTrue(started.toString(), started.isEmpty())
        compose.onNodeWithTag("custom-detail-Data").performScrollTo().assertTextEquals("https://second.example")
        // While the notification shade is open, the window has no focus and a late tap must not run anything.
        val late = compose.onNodeWithTag("custom-run").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        device.openNotification(); compose.waitUntil(5000) { compose.runOnUiThread { !compose.activity.hasWindowFocus() } }
        compose.runOnUiThread { late() }; assertTrue(started.toString(), started.isEmpty())
        device.pressBack(); compose.waitUntil(10_000) { compose.runOnUiThread { compose.activity.hasWindowFocus() } }
        tap("custom-run"); assertEquals("https://second.example", started.single().dataString)
    }
    @Test fun textFromAnotherAppClosesAnOpenCommand() {
        compose.runOnUiThread { editCustomCommand(store, null); store.custom.draft!!.run { title = "$owned late"; choose(CustomAction.SEND); text = "late" } }; compose.waitForIdle()
        val save = compose.onNodeWithTag("custom-save").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        compose.runOnUiThread { store.receiveTextReview(TextInputOrigin.SHARE) { TextIntentPayload("shared", true) }; save() }; compose.waitForIdle()
        assertNull(store.custom.draft); assertTrue(store.custom.items.none { it.title == "$owned late" }); assertNull(store.message)
    }
    @Test fun turningOffOrDeletingDuringARestoreLeavesTheCommandsToIt() {
        val item = add("kept", view("https://kept.example"))
        val scope = kotlinx.coroutines.MainScope(); lateinit var job: kotlinx.coroutines.Job
        compose.runOnUiThread {
            val brought = SavedItem("custom:brought", "$owned brought", item.body)
            job = scope.launch(kotlinx.coroutines.Dispatchers.Main.immediate) { PalettePreferences.restore(prefs, store.custom.restored(listOf(brought) + store.custom.items, RestorePolicy.MERGE)) }
            assertTrue(PalettePreferences.restoring); val during = prefs.getString("custom", null)
            store.custom.disable(item.id)
            assertSame("Only the switch was written, so a failed restore can put the commands back", during, prefs.getString("custom", null))
            store.delete(item.id)
            assertEquals("Wait for the backup to finish", store.message); assertTrue(store.custom.items.any { it.id == item.id })
        }
        compose.waitUntil(5000) { job.isCompleted }
        compose.runOnUiThread {
            assertFalse(store.custom.isEnabled(item.id)); assertFalse(store.custom.isEnabled("custom:brought"))
            store.message = null; store.delete(item.id); store.delete("custom:brought")
            assertTrue(store.custom.items.none { it.id == item.id || it.id == "custom:brought" })
        }
    }
    @Test fun editingKeepsReferencesAndDeletingClearsThem() {
        val item = add("edit", view("https://example.com/one"))
        val chord = KeyChord(KeyEvent.KEYCODE_J, ShortcutRules.CTRL or ShortcutRules.ALT)
        compose.runOnUiThread { store.togglePin(item.id); store.setAlias(item.id, "edittest"); store.setShortcut(item.id, chord); store.custom.disable(item.id) }
        action(item, "Edit custom command")
        field("custom-data", "https://example.com/two")
        compose.onNodeWithTag("custom-save").performClick(); compose.waitForIdle()
        val edited = store.custom.items.single { it.id == item.id }
        assertEquals("https://example.com/two", edited.customSpec()!!.data)
        assertFalse("Saving turned a command on", store.custom.isEnabled(item.id))
        assertEquals("edittest", store.command(item.id)!!.alias); assertTrue(item.id in store.pins)
        action(item, "Delete from Droidcast")
        compose.onNodeWithText("Delete custom command?").assertIsDisplayed()
        compose.onNodeWithTag("confirm-delete").performClick(); compose.waitForIdle()
        assertNull(store.command(item.id)); assertFalse(item.id in store.pins); assertFalse(item.id in store.aliases)
        assertFalse(item.id in store.shortcutConfiguration.bindings)
        assertFalse(item.id in prefs.getStringSet("customEnabled", emptySet())!!)
    }

    @Test fun beforeAndroid9TheAssistantIsNotSuggestedForAppShortcuts() {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT < 28)
        compose.runOnUiThread { editCustomCommand(store, null) }; compose.waitForIdle(); tap("custom-action-SHORTCUT"); tap("custom-target")
        compose.waitUntil(5000) { compose.onAllNodesWithTag("custom-target-problem").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("custom-target-problem").assertTextEquals("Before Android 9, only your home app can see app shortcuts. Choose another action.")
    }

    @Test fun appShortcutsNeedTheAssistantRoleThenOpenForReal() {
        val role = "android.app.role.ASSISTANT"; val mine = instrumentation.targetContext.packageName
        org.junit.Assume.assumeTrue("Roles exist since Android 10", android.os.Build.VERSION.SDK_INT >= 29)
        val holders = shell("cmd role get-role-holders $role").lines().filter { it.isNotBlank() }
        fun picker() { compose.runOnUiThread { editCustomCommand(store, null) }; compose.waitForIdle(); tap("custom-action-SHORTCUT"); tap("custom-target") }
        try {
            shell("cmd role remove-role-holder $role $mine")
            val launcher = compose.activity.getSystemService(android.content.pm.LauncherApps::class.java)
            compose.waitUntil(10_000) { !launcher.hasShortcutHostPermission() }
            picker()
            compose.waitUntil(5000) { compose.onAllNodesWithTag("custom-target-problem").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("custom-target-problem").assertTextEquals(CustomCommandRunner.SHORTCUT_ACCESS)
            shell("cmd role add-role-holder $role $mine")
            compose.waitUntil(15_000) { launcher.hasShortcutHostPermission() }
            compose.runOnUiThread { store.reset() }; picker()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("custom-target-0").fetchSemanticsNodes().isNotEmpty() }
            val target = "com.android.settings"
            compose.onNodeWithTag("custom-target-search").assertAutoCorrect("App search", false)
            field("custom-target-search", "Settings")
            val offered = launcher.getShortcuts(android.content.pm.LauncherApps.ShortcutQuery().setPackage(target)
                .setQueryFlags(android.content.pm.LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST), android.os.Process.myUserHandle())!!.map { it.id }
            org.junit.Assume.assumeTrue("Settings publishes no shortcuts on this image", offered.isNotEmpty())
            tap("custom-target-0")
            assertEquals(target, store.custom.draft!!.packageName); assertTrue(store.custom.draft!!.shortcutId in offered)
            field("custom-title", "$owned shortcut")
            compose.onNodeWithTag("custom-save").performClick(); compose.waitForIdle()
            search("$owned shortcut"); open(store.custom.items.single { it.title == "$owned shortcut" }.id)
            assertNull(store.custom.session!!.failure)
            assertTrue("$target did not open", device.wait(Until.hasObject(By.pkg(target)), 10_000))
        } finally {
            shell("cmd role remove-role-holder $role $mine")
            holders.forEach { shell("cmd role add-role-holder $role $it") }
            device.pressHome()
        }
    }
}
