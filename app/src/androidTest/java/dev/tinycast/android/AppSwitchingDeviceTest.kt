package dev.tinycast.android

import android.content.ComponentName
import android.content.Intent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses a fixture app from the test package as "another app", and real apps where Android's own screens matter. */
@RunWith(AndroidJUnit4::class)
class AppSwitchingDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val device get() = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    private val store get() = compose.activity.store
    private val palettePackage = "dev.tinycast.android"
    private val fixture = "$palettePackage.test/$palettePackage.AppFixtureActivity"
    private val clock = "com.google.android.deskclock/com.android.deskclock.DeskClock"
    private val settings = "com.android.settings/com.android.settings.Settings"
    private fun app(payload: String, title: String) = Command("app:$payload", title, AppActions.OPEN, Kind.APP, "app", payload = payload)
    private fun shell(command: String) = device.executeShellCommand(command).trim()

    @Before fun reset() { usageAccess("default"); compose.waitUntil(10_000) { !store.loading } }
    @After fun restore() {
        usageAccess("default")
        shell("pm enable --user 0 ${clock.substringBefore('/')}")
        device.pressHome()
    }
    private fun usageAccess(mode: String) { shell("appops set $palettePackage GET_USAGE_STATS $mode") }
    private fun search(text: String) { compose.onNodeWithTag("search").performTextReplacement(text); compose.waitForIdle() }
    private fun run(command: Command) { compose.runOnUiThread { compose.activity.execute(command) } }
    private fun action(command: Command, label: String) {
        compose.runOnUiThread { store.actionCommand = command; store.dialog = "actions" }
        compose.waitForIdle()
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-$label"))
        compose.onNodeWithTag("action-$label").performClick()
    }
    private fun needs(sdk: Int, what: String) = org.junit.Assume.assumeTrue("$what needs API $sdk", android.os.Build.VERSION.SDK_INT >= sdk)
    /** Android 8 writes its own buttons in capitals. */
    private fun label(text: String) = By.text(java.util.regex.Pattern.compile(java.util.regex.Pattern.quote(text), java.util.regex.Pattern.CASE_INSENSITIVE))
    private fun shown(text: String) = device.wait(Until.findObject(By.textStartsWith(text)), 10_000)?.text ?: error("Not shown: $text")
    private fun startFixture() { shell("am start -W -a android.intent.action.MAIN -c android.intent.category.LAUNCHER -f 0x10008000 -n $fixture") }
    private fun palette(): MainActivity {
        shell("am start -W -n $palettePackage/.MainActivity")
        var activity: MainActivity? = null
        val end = System.currentTimeMillis() + 20_000
        while (activity == null && System.currentTimeMillis() < end) {
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                activity = androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry.getInstance()
                    .getActivitiesInStage(androidx.test.runner.lifecycle.Stage.RESUMED).filterIsInstance<MainActivity>().firstOrNull()
            }
            Thread.sleep(50)
        }
        return activity ?: error("The palette did not open")
    }

    @Test fun openingARunningAppKeepsItsScreensAndRestartStartsOver() {
        startFixture()
        val first = shown("Fixture first screen")
        device.findObject(By.text("Open second screen").clickable(true)).click()
        val second = shown("Fixture second screen")
        val other = app(fixture, "Fixture")
        repeat(2) {
            val activity = palette()
            InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.execute(other) }
            assertTrue(device.wait(Until.gone(By.pkg(palettePackage)), 10_000))
            assertEquals("The task came back as it was left", second, shown("Fixture second screen"))
        }
        val activity = palette()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.execute(other.copy(id = "app-restart")) }
        assertNotEquals(first, shown("Fixture first screen"))
        device.pressBack()
        assertFalse("The old second screen is gone", device.wait(Until.hasObject(By.textStartsWith("Fixture second screen")), 2_000))
    }

    @Test fun missingAppIsExplainedAndThePaletteStays() {
        listOf(app("missing.app/missing.app.Main", "Gone"), app("$clock.Missing", "Gone"), app("$clock:u98765", "Gone")).forEach { gone ->
            compose.runOnUiThread { store.message = null }
            run(gone)
            compose.onNodeWithText("Gone is no longer available.").assertIsDisplayed()
            assertEquals(Lifecycle.State.RESUMED, compose.activityRule.scenario.state)
        }
    }

    @Test fun disabledAppLeavesTheListAndReturnsWhenEnabled() {
        val id = "app:$clock"
        assertNotNull(store.command(id))
        shell("pm disable-user --user 0 ${clock.substringBefore('/')}")
        compose.waitUntil(15_000) { store.command(id) == null }
        run(app(clock, "Clock"))
        compose.onNodeWithText("Clock is no longer available.").assertIsDisplayed()
        shell("pm enable --user 0 ${clock.substringBefore('/')}")
        compose.waitUntil(15_000) { store.command(id) != null }
    }

    @Test fun recentAppsAskFirstThenListRealUseAndStopWhenRevoked() {
        shell("am start -W -S -n $settings"); shell("am start -W -S -n $clock")
        palette()
        search("Recently used apps")
        compose.onNodeWithTag("result-${AppActions.RECENT}").performClick()
        compose.onNodeWithText("Usage access is off").assertIsDisplayed()
        compose.onNodeWithTag("usage-access-settings").performScrollTo().performClick()
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").textContains("usage")), 10_000))
        usageAccess("allow")
        palette().runOnUiThread { store.dialog = "usage-access" }
        run(store.command(AppActions.RECENT)!!)
        compose.waitUntil(10_000) { store.shownAppView != null }
        val recent = store.results()
        assertTrue(recent.map { it.id }.containsAll(listOf("app:$clock", "app:$settings")))
        assertTrue(recent.all { it.subtitle.startsWith("Used ") })
        compose.onNodeWithText("Recently used").assertIsDisplayed()
        search("clo")
        assertEquals("app:$clock", store.results().first().id)
        try {
            compose.runOnUiThread { store.setAlias("app:$clock", "zzwatch") }
            // The list from before the alias stays until the new one is read.
            val before = store.shownAppView
            run(store.command(AppActions.RECENT)!!); compose.waitUntil(10_000) { store.shownAppView.let { it != null && it !== before } }
            search("zzwatch")
            compose.waitUntil(10_000) { store.results().map { it.id } == listOf("app:$clock") }
        } finally { compose.runOnUiThread { store.setAlias("app:$clock", "") } }
        usageAccess("ignore")
        run(store.command(AppActions.RECENT)!!)
        compose.onNodeWithText("Usage access is off").assertIsDisplayed()
    }

    @Test fun aListThatArrivesLateDoesNotCloseWhatWasOpenedMeanwhile() {
        usageAccess("allow")
        listOf(store.command(AppActions.RECENT)!!, store.command("app:$clock")!!.copy(id = "app-beside")).forEach { command ->
            compose.runOnUiThread { store.reset(); compose.activity.execute(command); store.editing = null; store.dialog = "note" }
            // A note keeps its draft after it closes, so the second pass starts with the first one's text.
            compose.onNodeWithTag("editor-title").performTextReplacement("Half typed")
            Thread.sleep(3_000); compose.waitForIdle()
            assertEquals("note", store.dialog); assertNull(store.shownAppView)
            compose.onNodeWithTag("editor-title").assertTextContains("Half typed")
        }
        compose.runOnUiThread { clearNoteDrafts(compose.activity) }
        compose.runOnUiThread { store.reset(); compose.activity.execute(store.command(AppActions.RECENT)!!) }
        compose.waitUntil(10_000) { store.shownAppView != null }
    }

    @Test fun systemScreensOpenForTheChosenApp() {
        val entry = store.command("app:$clock")!!
        val labels = AppActions.forApp(compose.activity, entry).map { it.label }
        assertFalse("Android cannot uninstall a system app", "Uninstall…" in labels)
        action(entry, "App info")
        assertTrue(device.wait(Until.hasObject(label("Force stop").pkg("com.android.settings")), 10_000))
        assertTrue(device.hasObject(By.text("Clock")))
        val activity = palette()
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.execute(entry.copy(id = "app-notifications")) }
        if (android.os.Build.VERSION.SDK_INT >= 29) assertTrue(device.wait(Until.hasObject(By.text("All Clock notifications")), 10_000))
        else {
            assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").text("Notifications")), 10_000))
            assertTrue(device.hasObject(By.text("Clock")))
        }
    }

    @Test fun uninstallIsLeftToAndroidsConfirmation() {
        val entry = app(fixture, "Fixture")
        assertTrue("Uninstall…" in AppActions.forApp(compose.activity, entry).map { it.label })
        run(entry.copy(id = "app-uninstall"))
        val cancel = device.wait(Until.findObject(label("Cancel")), 10_000)
        assertNotNull("Android asks before removing", cancel)
        cancel.click()
        assertTrue(shell("pm path $palettePackage.test").startsWith("package:"))
    }

    @Test fun shortcutsNeedTheAssistantRole() {
        needs(29, "The assistant role")
        val role = "android.app.role.ASSISTANT"
        val before = shell("cmd role get-role-holders $role")
        val entry = store.command("app:$settings")!!
        action(entry, "Show app shortcuts")
        compose.onNodeWithText("Shortcuts need assistant access").assertIsDisplayed()
        try {
            shell("cmd role add-role-holder $role $palettePackage")
            val launcher = compose.activity.getSystemService(android.content.pm.LauncherApps::class.java)
            compose.waitUntil(15_000) { launcher.hasShortcutHostPermission() }
            // Coming back from Android's page continues to what was asked for.
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitUntil(10_000) { store.shownAppView != null }
            val shortcut = store.results().first()
            assertEquals("App shortcut", shortcut.rowNote)
            compose.onNodeWithText("Settings shortcuts").assertIsDisplayed()
            compose.onNodeWithTag("result-${shortcut.id}").performClick()
            assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings")), 10_000))
            assertFalse("A temporary row leaves no usage record", android.preference.PreferenceManager.getDefaultSharedPreferences(
                InstrumentationRegistry.getInstrumentation().targetContext).all.keys.any { it.startsWith(AppActions.SHORTCUT) })
        } finally {
            if (before.isNotEmpty()) shell("cmd role add-role-holder $role $before") else shell("cmd role remove-role-holder $role $palettePackage")
        }
    }

    /** Many readings at once used up the memory Android gives an app for system calls, and Droidcast crashed. */
    @Test fun manyChangesAtOnceReadTheAppsOneAtATime() {
        compose.waitUntil(30_000) { store.apps.isNotEmpty() }
        val reading = Regex("PaletteStore\\$(refresh|read)Apps"); val asking = Regex("ApplicationPackageManager|android\\.content\\.pm")
        // Handing a finished list over also runs in the reading's code, so only threads that ask Android count.
        fun asks(thread: Thread) = thread.stackTrace.let { stack -> listOf(reading, asking).all { part -> stack.any { part.containsMatchIn(it.className) } } }
        // Threads are looked at one after another. Two readings overlap only if both still run at a second look.
        fun readings() = Thread.getAllStackTraces().keys.filter(::asks).filter(::asks).size
        val most = java.util.concurrent.atomic.AtomicInteger()
        val sampling = java.util.concurrent.atomic.AtomicBoolean(true)
        val sampler = kotlin.concurrent.thread { while (sampling.get()) { val now = readings(); most.updateAndGet { maxOf(it, now) } } }
        // Posted one by one, as Android reports them, so that a reading has started before the next change.
        repeat(400) { compose.activity.runOnUiThread { store.refreshApps() }; Thread.sleep(3) }
        sampling.set(false); sampler.join()
        assertEquals("readings at once", 1, most.get())
        compose.waitUntil(30_000) { readings() == 0 }
        assertTrue(store.apps.isNotEmpty())
    }

    @Test fun aWorkProfileCopyIsNeverTakenForTheAppOfThisProfile() {
        needs(29, "The assistant role")
        val role = "android.app.role.ASSISTANT"
        val before = shell("cmd role get-role-holders $role")
        val name = contacts.substringBefore('/')
        val user = Regex("id (\\d+)").find(shell("pm create-user --profileOf 0 --managed Work"))!!.groupValues[1]
        try {
            shell("am start-user -w $user")
            shell("cmd package install-existing --user $user $name")
            compose.waitUntil(60_000) { store.apps.count { it.keywords == name } == 2 }
            val work = store.apps.single { it.keywords == name && it.rowNote != null }
            // Checked together, so that one failure does not hide the others.
            val wrong = mutableListOf<String>()
            if (android.os.Build.VERSION.SDK_INT >= 28 && PinnedCommands.icon(compose.activity, work).type != android.graphics.drawable.Icon.TYPE_BITMAP)
                wrong += "the home screen shortcut has no app icon"

            compose.runOnUiThread { editCustomCommand(store, null) }
            compose.onNodeWithTag("custom-action-APP").performScrollTo().performClick()
            compose.onNodeWithTag("custom-target").performScrollTo().performClick()
            compose.waitUntil(10_000) { compose.onAllNodesWithTag("custom-target-search").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("custom-target-search").performTextReplacement(name)
            compose.waitForIdle()
            compose.onNodeWithTag("custom-target-0").assertExists()
            // A custom command cannot open an app in another profile.
            if (compose.onAllNodesWithTag("custom-target-1").fetchSemanticsNodes().isNotEmpty()) wrong += "a custom command offers the work copy"

            shell("cmd role add-role-holder $role $palettePackage")
            compose.waitUntil(15_000) { compose.activity.getSystemService(android.content.pm.LauncherApps::class.java).hasShortcutHostPermission() }
            shell("am stop-user -w -f $user")
            compose.runOnUiThread { store.reset() }
            run(work.copy(id = "app-shortcuts"))
            compose.waitUntil(10_000) { store.message != null || store.shownAppView != null }
            if (store.message != "Turn on or unlock this profile first.") wrong += "a stopped profile is answered with: ${store.message ?: store.shownAppView?.empty}"
            assertEquals(emptyList<String>(), wrong)
        } finally {
            if (before.isNotEmpty()) shell("cmd role add-role-holder $role $before") else shell("cmd role remove-role-holder $role $palettePackage")
            shell("pm remove-user $user")
        }
    }

    private val contacts = "com.google.android.contacts/com.android.contacts.activities.PeopleActivity"
    /** The package of every app on screen with its bounds, as the window manager reports them. */
    private fun split(): Map<String, String> = shell("am stack list").lines()
        .filter { it.contains("taskId=") && it.contains("visible=true") && !it.contains(": unknown ") }
        .associate { it.substringAfter(": ").substringBefore("/") to Regex("bounds=(\\S+)").find(it)!!.groupValues[1] }
    private var pairs = 0
    private fun pair(first: String, second: String) {
        val packages = setOf(first, second).map { it.substringBefore('/') }.toSet()
        val activity = palette()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.execute(AppActions.pairs(app(first, "First"), emptyList(), listOf(app(second, "Second"))).single())
        }
        val end = System.currentTimeMillis() + 75_000
        while (System.currentTimeMillis() < end && (!split().keys.containsAll(packages) || palettePackage in split())) Thread.sleep(500)
        Thread.sleep(3_000)
        val result = split()
        android.util.Log.i("AppSwitchingTest", "pair $first + $second -> $result")
        shell("screencap -p /sdcard/Download/pair-${++pairs}.png")
        // Android also lists apps covered inside a half as visible, so others may appear here.
        assertEquals("Two different halves: $result", 2, packages.mapNotNull { result[it] }.toSet().size)
        assertFalse(palettePackage in result)
        val placed = System.currentTimeMillis()
        packages.forEach {
            // The app draws at its own pace, which can be slow on a busy device.
            assertTrue("$it is really drawn", device.wait(Until.hasObject(By.pkg(it)), 60_000))
            android.util.Log.i("AppSwitchingTest", "drawn $it after ${System.currentTimeMillis() - placed} ms")
        }
    }

    @Test fun twoAppsOpenSideBySideFromFullScreenAndFromAnExistingSplit() {
        needs(32, "Side by side")
        device.pressHome()
        pair(clock, settings)
        val before = split()
        val activity = palette()
        assertEquals("The palette floats above the split", before, split() - palettePackage)
        InstrumentationRegistry.getInstrumentation().runOnMainSync { activity.finish() }
        Thread.sleep(1_500)
        assertEquals("Closing the palette keeps the split", before, split())
        pair(settings, clock)
        pair(contacts, clock)
        pair(clock, fixture)
        pair(settings, contacts)
    }

    @Test fun anAppThatRefusesResizingStillOpens() {
        needs(32, "Side by side")
        val fixed = fixture + "\$Fixed"
        // Large screens put it in split screen anyway. On a phone Android opens it alone. The second time it is already open.
        repeat(2) { openPairWith(fixed, clock); assertTrue("Round $it: ${split()}", device.hasObject(By.textStartsWith("Fixture first screen"))) }
        repeat(2) { openPairWith(clock, fixed); assertTrue("Second, round $it: ${split()}", device.hasObject(By.textStartsWith("Fixture first screen"))) }
    }
    private fun openPairWith(first: String, second: String) {
        device.pressHome()
        val activity = palette()
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            activity.execute(AppActions.pairs(app(first, "First"), emptyList(), listOf(app(second, "Second"))).single())
        }
        val end = System.currentTimeMillis() + 75_000
        Thread.sleep(3_000)
        while (System.currentTimeMillis() < end && palettePackage in split()) Thread.sleep(500)
        Thread.sleep(3_000)
        android.util.Log.i("AppSwitchingTest", "refusing $first + $second -> ${split()}")
        assertFalse(palettePackage in split())
    }

    @Test fun theSecondAppIsChosenFromEveryOtherApp() {
        action(store.command("app:$clock")!!, "Open beside another app…")
        if (android.os.Build.VERSION.SDK_INT < 32) {
            compose.onNodeWithText("Opening two apps side by side needs Android 12L", substring = true).assertIsDisplayed()
            return
        }
        compose.waitUntil(10_000) { store.shownAppView != null }
        compose.onNodeWithText("Open beside Clock").assertIsDisplayed()
        val offered = store.results().map { it.payload }
        assertTrue(settings in offered)
        assertFalse(clock in offered)
        compose.onNodeWithTag("primary-action").assertTextContains("Open Side by Side", substring = true)
    }

    @Test fun missingHalfOfAPairIsExplained() {
        val entry = AppActions.pairs(app("missing.app/missing.app.Main", "Gone"), emptyList(), listOf(app(clock, "Clock"))).single()
        run(entry)
        compose.onNodeWithText("This app is no longer available.").assertIsDisplayed()
    }

    @Test fun homeLeavesTheAppOpen() {
        startFixture(); shown("Fixture first screen")
        palette()
        run(store.command(AppActions.HOME)!!)
        assertTrue(device.wait(Until.gone(By.textStartsWith("Fixture first screen")), 10_000))
        assertTrue("Home is showing", split().keys.single().contains("launcher"))
        assertTrue("The app is still open", shell("am stack list").lines().any { it.contains(": $fixture ") && it.contains("visible=false") })
    }
}
