package dev.tinycast.android

import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.UiAutomation
import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.PowerManager
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Configurator
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SystemActionsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val device get() = UiDevice.getInstance(instrumentation)
    private val context get() = instrumentation.targetContext
    private val audio get() = context.getSystemService(AudioManager::class.java)
    private val notifications get() = context.getSystemService(NotificationManager::class.java)
    private val fixture get() = instrumentation.context.packageName
    private val service get() = ComponentName(context, MenuSearchService::class.java).flattenToString()
    private val listener get() = ComponentName(context, NotificationDismissService::class.java).flattenToString()
    private val store get() = compose.activity.store
    private val max get() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private var level: Int
        get() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
        set(value) = audio.setStreamVolume(AudioManager.STREAM_MUSIC, value, 0)
    private var originalFlags = 0
    private var originalLevel = 0
    private var originalServices = "null"
    private var originalEnabled = "null"
    private var ready = false

    private fun shell(value: String) = device.executeShellCommand(value).trim()
    private fun until(what: String, millis: Long = 15_000, condition: () -> Boolean) {
        val end = System.currentTimeMillis() + millis
        while (!condition()) { assertTrue("Timed out: $what", System.currentTimeMillis() < end); Thread.sleep(50) }
    }
    private fun setting(name: String, value: String) { shell(if (value == "null") "settings delete secure $name" else "settings put secure $name $value") }
    private fun accessibility(on: Boolean) {
        val others = shell("settings get secure enabled_accessibility_services").split(':').filter { it != "null" && it.isNotBlank() && ComponentName.unflattenFromString(it)?.flattenToString() != service }
        setting("enabled_accessibility_services", (others + if (on) listOf(service) else emptyList()).joinToString(":").ifEmpty { "null" })
        if (on || others.isEmpty()) setting("accessibility_enabled", if (on) "1" else "0")
        until("service $on") { (MenuSearch.service != null) == on }
    }
    // Android 8 has no shell command for these, but still reads the settings behind them.
    private fun doNotDisturbAccess(on: Boolean) {
        if (Build.VERSION.SDK_INT < 28) setting("enabled_notification_policy_access_packages", if (on) context.packageName else "null")
        else shell("cmd notification ${if (on) "allow" else "disallow"}_dnd ${context.packageName}")
    }
    private fun notificationAccess(on: Boolean, listener: String = this.listener) {
        // Android's own list is empty, not missing, once an app is turned off. AndroidX keeps its last answer when the setting is missing.
        if (Build.VERSION.SDK_INT < 28) setting("enabled_notification_listeners", if (on) listener else ":")
        else shell("cmd notification ${if (on) "allow" else "disallow"}_listener $listener")
    }
    private val nowPlaying get() = MediaAccessService.component(context).flattenToString()
    /** Android 8's shell cannot post, but there an app may post its own without asking. */
    private fun postTwo() {
        if (Build.VERSION.SDK_INT >= 28) { shell("cmd notification post droidcast-one Hello"); shell("cmd notification post droidcast-two Hello"); return }
        notifications.createNotificationChannel(NotificationChannel("test", "Test", NotificationManager.IMPORTANCE_LOW))
        for (id in 1..2) notifications.notify(id, Notification.Builder(context, "test").setSmallIcon(R.drawable.ic_palette_tile).setContentTitle("Hello").build())
    }
    private fun posted() = if (Build.VERSION.SDK_INT >= 28) shell("cmd notification list").lines().count { "|droidcast-" in it } else notifications.activeNotifications.size
    private fun wake() { shell("input keyevent KEYCODE_WAKEUP"); shell("wm dismiss-keyguard") }

    @Before fun setup() {
        originalFlags = Configurator.getInstance().uiAutomationFlags
        // Ordinary UI automation switches every accessibility service off.
        Configurator.getInstance().uiAutomationFlags = UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES
        assumeTrue("Dedicated emulator only", shell("getprop ro.kernel.qemu") == "1" &&
            InstrumentationRegistry.getArguments().getString("dedicatedAvd", "Tinycast_Tablet_API_36") in setOf(shell("getprop ro.boot.qemu.avd_name"), shell("getprop ro.kernel.qemu.avd_name")))
        originalServices = shell("settings get secure enabled_accessibility_services")
        originalEnabled = shell("settings get secure accessibility_enabled")
        originalLevel = level
        ready = true
        accessibility(false)
        compose.runOnUiThread { store.reset() }
        compose.waitUntil(15_000) { !store.loading }
    }
    @After fun restore() {
        try {
            if (!ready) return
            wake()
            shell("am force-stop $fixture")
            level = originalLevel
            shell("cmd notification set_dnd off")
            doNotDisturbAccess(false)
            notificationAccess(false)
            notificationAccess(false, nowPlaying)
            if (Build.VERSION.SDK_INT < 28) setting("enabled_notification_listeners", "null")
            setting("enabled_accessibility_services", originalServices)
            setting("accessibility_enabled", originalEnabled)
        } finally { Configurator.getInstance().uiAutomationFlags = originalFlags }
    }

    /** Finds the command by name and runs it the way a person does. */
    private fun run(action: SystemAction) {
        compose.runOnUiThread { store.message = null }
        compose.onNodeWithTag("search").performTextReplacement(action.title)
        compose.waitForIdle()
        assertEquals(action.id, store.results().first().id)
        compose.onNodeWithTag("result-${action.id}").performClick()
    }
    private fun message(): String { compose.waitUntil(10_000) { store.message != null }; return store.message!! }
    private fun says(text: String) { assertEquals(text, message()); compose.onNodeWithText(text).assertIsDisplayed() }
    private fun closed() = until("palette closed") { compose.activityRule.scenario.state == Lifecycle.State.DESTROYED }
    /** Android hides a covered window from UI automation, so ask Android what the other app's player is doing. */
    private fun fixtureIs(track: Int, playing: Boolean) = until("track $track playing=$playing") {
        val session = shell("dumpsys media_session").substringAfter("package=$fixture", "").substringBefore("package=")
        "description=Track $track," in session && Regex("state=PlaybackState \\{state=(PLAYING\\()?3").containsMatchIn(session) == playing
    }
    private fun openPalette() {
        shell("am start -W -n ${context.packageName}/dev.tinycast.android.MainActivity")
        until("palette in front") { compose.activity.window.decorView.hasWindowFocus() }
    }

    @Test fun volumeStepsStayInThePaletteAndReportTheRealLevel() {
        level = 7
        run(SystemAction.VOLUME_UP); says("Volume ${VolumeLevel.percent(level, max)}%")
        assertEquals(VolumeLevel.stepped(7, max, true), level)
        val once = level
        compose.onNodeWithTag("primary-action").performClick(); compose.waitForIdle()
        assertEquals("The palette stays open for another press", VolumeLevel.stepped(once, max, true), level)
        level = max
        run(SystemAction.VOLUME_UP); says("Volume is already at 100%")
        run(SystemAction.VOLUME_50); says("Volume 53%, the closest step to 50%"); assertEquals(8, level)
        run(SystemAction.TOGGLE_MUTE); says("Sound muted"); assertTrue(audio.isStreamMute(AudioManager.STREAM_MUSIC))
        run(SystemAction.VOLUME_DOWN); assertEquals("Steps down from the level before mute", 7, level)
        run(SystemAction.TOGGLE_MUTE); run(SystemAction.TOGGLE_MUTE); says("Sound is on. Volume 47%")
        run(SystemAction.VOLUME_0); says("Volume 0%"); assertEquals(0, level)
        run(SystemAction.VOLUME_DOWN); says("Volume is already at 0%")
        assertNull(store.dialog)
    }

    @Test fun setVolumeAsksForAValueAndRefusesOthers() {
        level = 3
        run(SystemAction.SET_VOLUME); compose.waitForIdle()
        compose.onNodeWithText("Media volume is 20% now.").assertIsDisplayed()
        compose.onNodeWithTag("volume-field").assertIsFocused().performTextReplacement("101")
        compose.onNodeWithTag("volume-set").performClick()
        compose.onNodeWithTag("volume-error").assertIsDisplayed(); assertEquals(3, level)
        compose.onNodeWithTag("volume-field").performTextReplacement("80")
        compose.onNodeWithTag("volume-error").assertDoesNotExist()
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        compose.onNodeWithTag("volume-field").assertTextContains("80")
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        says("Volume 80%"); assertEquals(12, level); assertNull(store.dialog)
    }

    @Test fun mediaKeysReachARealPlayerAndSilenceIsNotCalledSuccess() {
        until("nothing else is playing") { !audio.isMusicActive }
        run(SystemAction.PLAY_PAUSE); says("No sound on this device yet. If nothing plays, open a media app first.")
        shell("am start -W -n $fixture/dev.tinycast.android.AudioFixtureActivity"); fixtureIs(1, true)
        until("sound") { audio.isMusicActive }
        openPalette()
        run(SystemAction.PLAY_PAUSE); says("Paused"); fixtureIs(1, false)
        run(SystemAction.PLAY_PAUSE); says("Playing"); fixtureIs(1, true)
        run(SystemAction.NEXT_TRACK); says("Sent “next track”"); fixtureIs(2, true)
        run(SystemAction.PREVIOUS_TRACK); says("Sent “previous track”"); fixtureIs(1, true)
        assertNull(store.dialog)
    }

    @Test fun powerMenuAsksForTheServiceFirstAndStopsWorkingWhenItIsTurnedOff() {
        run(SystemAction.POWER_MENU); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed().performClick()
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").depth(0)), 10_000))
        accessibility(true); openPaletteAfterSettings()
        compose.onNodeWithTag("system-action-run").assertIsDisplayed()
        accessibility(false); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed()
        accessibility(true); compose.waitForIdle()
        compose.onNodeWithTag("system-action-run").performClick()
        assertTrue("Android's own menu", device.wait(Until.hasObject(By.pkg("com.android.systemui").text(java.util.regex.Pattern.compile("Restart|Power off"))), 10_000))
        closed()
        device.pressBack()
    }
    /** Back from Android's page returns to the explanation, which has looked again. */
    private fun openPaletteAfterSettings() { device.pressBack(); until("palette in front") { compose.activity.window.decorView.hasWindowFocus() }; compose.waitForIdle() }

    @Test fun lockScreenLocksAndRefusesOtherShortcutsWhileLocked() {
        assumeTrue(Build.VERSION.SDK_INT >= 28)
        accessibility(true)
        val disabled = shell("locksettings get-disabled")
        shell("locksettings set-disabled false")
        try {
            run(SystemAction.LOCK_SCREEN)
            until("screen off") { !context.getSystemService(PowerManager::class.java).isInteractive }
            closed()
            shell("input keyevent KEYCODE_WAKEUP")
            until("locked") { context.getSystemService(KeyguardManager::class.java).isKeyguardLocked }
            doNotDisturbAccess(true); until("access") { notifications.isNotificationPolicyAccessGranted }
            instrumentation.runOnMainSync { ShortcutRuntime.dispatch(context, SystemAction.DO_NOT_DISTURB.id, chord) }
            Thread.sleep(1000)
            assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, notifications.currentInterruptionFilter)
        } finally { wake(); shell("locksettings set-disabled $disabled") }
    }

    @Test fun doNotDisturbNeedsAccessAndNeverClaimsToEndSomeoneElses() {
        run(SystemAction.DO_NOT_DISTURB); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").performClick()
        assertTrue(device.wait(Until.hasObject(By.pkg("com.android.settings").text("Droidcast")), 10_000))
        doNotDisturbAccess(true); until("access") { notifications.isNotificationPolicyAccessGranted }
        openPaletteAfterSettings()
        compose.onNodeWithTag("system-action-run").performClick()
        says("Do Not Disturb is on"); assertNull(store.dialog)
        assertEquals(NotificationManager.INTERRUPTION_FILTER_PRIORITY, notifications.currentInterruptionFilter)
        run(SystemAction.DO_NOT_DISTURB); says("Do Not Disturb is off")
        assertEquals(NotificationManager.INTERRUPTION_FILTER_ALL, notifications.currentInterruptionFilter)
        if (Build.VERSION.SDK_INT >= 35) {
            shell("cmd notification set_dnd priority"); until("on") { notifications.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_PRIORITY }
            run(SystemAction.DO_NOT_DISTURB); assertTrue(message(), message().startsWith("Do Not Disturb is still on."))
        }
        doNotDisturbAccess(false); until("removed") { !notifications.isNotificationPolicyAccessGranted }
        run(SystemAction.DO_NOT_DISTURB); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed()
    }

    private fun connected() = shell("dumpsys notification").lines().dropWhile { !it.contains("Live notification listeners") }.drop(1).takeWhile { it.startsWith("      ") }.any { "NotificationDismissService" in it }

    @Test fun dismissNotificationsNeedsAccessAndStaysDisconnectedBetweenRuns() {
        run(SystemAction.DISMISS_NOTIFICATIONS); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed()
        notificationAccess(true)
        until("access") { ActionAccess.NOTIFICATIONS.granted(context) }
        until("disconnected after access is given") { !connected() }
        compose.runOnUiThread { store.reset() }; compose.waitForIdle()
        postTwo()
        until("both are posted") { posted() == 2 }
        run(SystemAction.DISMISS_NOTIFICATIONS); says("Notifications dismissed"); assertEquals(0, posted())
        run(SystemAction.DISMISS_NOTIFICATIONS); says("No notifications to dismiss")
        // A second press right after the first must not leave the service connected or report a failure.
        compose.runOnUiThread { store.message = null; repeat(2) { SystemActions.run(compose.activity, SystemAction.DISMISS_NOTIFICATIONS) } }
        assertEquals("No notifications to dismiss", message())
        until("disconnected after a run") { !connected() }
        notificationAccess(false); until("removed") { !ActionAccess.NOTIFICATIONS.granted(context) }
        run(SystemAction.DISMISS_NOTIFICATIONS); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed()
    }

    @Test fun nowPlayingsAccessAndThisOneAreAskedForSeparately() {
        notificationAccess(true, nowPlaying); until("Now Playing access") { MediaAccessService.granted(context) }
        run(SystemAction.DISMISS_NOTIFICATIONS); compose.waitForIdle()
        compose.onNodeWithTag("system-action-enable").assertIsDisplayed()
        notificationAccess(false, nowPlaying); until("removed") { !MediaAccessService.granted(context) }
        notificationAccess(true); until("access") { ActionAccess.NOTIFICATIONS.granted(context) }
        assertFalse("Now Playing stays off", MediaAccessService.granted(context))
    }

    @Test fun aLateResultDoesNotCoverWhatWasOpenedMeanwhile() {
        until("nothing is playing") { !audio.isMusicActive }
        run(SystemAction.PLAY_PAUSE)
        compose.runOnUiThread { store.editing = null; store.dialog = "note" }
        Thread.sleep(3000); compose.waitForIdle()
        assertNull(store.message)
    }

    @Test fun aRecordedShortcutKeepsTheFormThatIsOpen() {
        val id = SystemAction.VOLUME_UP.id
        val before = store.shortcutConfiguration.bindings[id]
        try {
            level = 3
            compose.runOnUiThread { store.setShortcut(id, chord); store.discardEditorDraft(); store.editing = null; store.dialog = "snippet" }
            compose.onNodeWithTag("editor-title").performTextReplacement("Half typed")
            // As the keyboard service hands it over, which also works while a form is open.
            instrumentation.runOnMainSync { ShortcutRuntime.dispatch(context, id, chord) }
            compose.waitUntil(10_000) { level > 3 }
            compose.waitForIdle()
            compose.onNodeWithTag("editor-title").assertTextContains("Half typed")
        } finally { compose.runOnUiThread { store.setShortcut(id, before); store.reset() } }
    }

    private val chord = KeyChord(KeyEvent.KEYCODE_U, ShortcutRules.CTRL or ShortcutRules.ALT)

    @Test fun aliasPinUsageBackupAndRecordedShortcutsWork() {
        val id = SystemAction.VOLUME_UP.id
        val before = store.backupSnapshot()
        try {
            compose.runOnUiThread { store.setAlias(id, "louder"); if (id !in store.pins) store.togglePin(id); store.setShortcut(id, chord) }
            compose.onNodeWithTag("search").performTextReplacement("louder"); compose.waitForIdle()
            assertEquals(id, store.results().first().id)
            compose.onNodeWithTag("result-$id").assert(hasContentDescription("Alias louder", substring = true))
            val categories = setOf(BackupCategory.PREFERENCES, BackupCategory.SHORTCUTS)
            BackupCodec.decode(BackupCodec.encode(store.backupSnapshot(), categories)).data.let { assertTrue(id in it.pins); assertEquals("louder", it.aliases[id]); assertEquals(chord, it.shortcuts.bindings[id]) }
            // In the palette, through the key itself.
            level = 3; val uses = store.usage[id] ?: 0
            device.pressKeyCode(KeyEvent.KEYCODE_U, KeyEvent.META_CTRL_ON or KeyEvent.META_ALT_ON)
            compose.waitUntil(10_000) { level > 3 }
            compose.waitUntil(5000) { store.usage[id] == uses + 1 }
            // From another app, as the keyboard service hands it over: nothing opens in front of that app.
            shell("am start -W -S -n com.android.settings/.Settings")
            until("palette left") { !compose.activity.window.decorView.hasWindowFocus() }
            level = 3
            instrumentation.runOnMainSync { ShortcutRuntime.dispatch(context, id, chord) }
            until("volume") { level > 3 }
            Thread.sleep(1000)
            assertFalse("The palette stayed closed", compose.activity.window.decorView.hasWindowFocus())
            assertEquals(uses + 2, store.usage[id])
        } finally {
            compose.runOnUiThread { store.setAlias(id, before.aliases[id].orEmpty()); if (id !in before.pins && id in store.pins) store.togglePin(id); store.setShortcut(id, before.shortcuts.bindings[id]) }
        }
    }
}
