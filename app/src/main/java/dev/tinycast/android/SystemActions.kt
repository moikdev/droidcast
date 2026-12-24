package dev.tinycast.android

import android.accessibilityservice.AccessibilityService
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent
import android.widget.Toast
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.roundToInt

/** Droidcast has two of these services, and the user allows each on its own. */
internal fun listenerAllowed(context: Context, service: Class<out NotificationListenerService>) =
    Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty().split(':')
        .any { ComponentName.unflattenFromString(it) == ComponentName(context, service) }

/** Access that only the user can give, on one of Android's own pages. Asked for when the action is first run. */
internal enum class ActionAccess {
    /** The service Search app actions already has. Global actions need no window content. */
    SERVICE {
        override fun granted(context: Context) = MenuSearch.service != null
        override fun settings(context: Context) = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
    },
    DO_NOT_DISTURB {
        override fun granted(context: Context) = context.getSystemService(NotificationManager::class.java).isNotificationPolicyAccessGranted
        override fun settings(context: Context) = Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)
    },
    NOTIFICATIONS {
        override fun granted(context: Context) = listenerAllowed(context, NotificationDismissService::class.java)
        override fun settings(context: Context) = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
    };
    abstract fun granted(context: Context): Boolean
    abstract fun settings(context: Context): Intent
}

/** The Tinycast system actions Android lets an ordinary app do. [key] is Tinycast's id, so it must never change. */
internal enum class SystemAction(
    val key: String, val title: String, val subtitle: String, val icon: String, val keywords: String,
    val access: ActionAccess? = null, val minSdk: Int = 26, val percent: Int? = null
) {
    PLAY_PAUSE("play-pause", "Play / pause", "Start or pause the app that is playing", "play-pause", "media music video audio resume stop"),
    NEXT_TRACK("next-track", "Next track", "Skip forward in the app that is playing", "next", "media music song skip forward"),
    PREVIOUS_TRACK("previous-track", "Previous track", "Skip back in the app that is playing", "previous", "media music song skip back"),
    VOLUME_UP("volume-up", "Turn volume up", "Raise the media volume by about 5%", "volume", "increase louder sound audio"),
    VOLUME_DOWN("volume-down", "Turn volume down", "Lower the media volume by about 5%", "volume", "decrease quieter sound audio"),
    SET_VOLUME("set-volume", "Set volume…", "Choose a media volume from 0 to 100%", "volume", "sound audio level percent"),
    VOLUME_0("volume-0", "Set volume to 0%", "Media volume", "mute", "sound audio silent", percent = 0),
    VOLUME_25("volume-25", "Set volume to 25%", "Media volume", "volume", "sound audio", percent = 25),
    VOLUME_50("volume-50", "Set volume to 50%", "Media volume", "volume", "sound audio half", percent = 50),
    VOLUME_75("volume-75", "Set volume to 75%", "Media volume", "volume", "sound audio", percent = 75),
    VOLUME_100("volume-100", "Set volume to 100%", "Media volume", "volume", "sound audio full maximum", percent = 100),
    TOGGLE_MUTE("toggle-mute", "Toggle mute", "Silence media sound or bring it back", "mute", "unmute silence sound audio volume"),
    LOCK_SCREEN("lock-screen", "Lock screen", "Turn the screen off and lock it", "lock", "sleep displays off", ActionAccess.SERVICE, minSdk = 28),
    POWER_MENU("power-menu", "Power menu", "Restart or shut down from Android’s own menu", "power", "restart reboot shut down turn off power off", ActionAccess.SERVICE),
    DO_NOT_DISTURB("toggle-do-not-disturb", "Toggle Do Not Disturb", "Silence calls and notifications, or stop silencing them", "moon", "dnd quiet focus silent", ActionAccess.DO_NOT_DISTURB),
    DISMISS_NOTIFICATIONS("dismiss-notifications", "Dismiss notifications", "Clear every notification that can be cleared", "bell", "clear all alerts", ActionAccess.NOTIFICATIONS);

    val id get() = SystemActions.PREFIX + key
    val changesVolume get() = this in VOLUME_UP..TOGGLE_MUTE
    val worksWhileLocked get() = this in PLAY_PAUSE..TOGGLE_MUTE
    fun command() = Command(id, title, subtitle, icon = icon, keywords = keywords)
}

/** Android's own volume steps, moved along Tinycast's 5% grid (VolumeLevel.swift). */
internal object VolumeLevel {
    private const val LINES = 20.0

    fun percent(index: Int, max: Int) = (index * 100.0 / max).roundToInt()
    fun index(percent: Int, max: Int) = (percent * max / 100.0).roundToInt()

    /** One line from the nearest line. Android's steps can be coarser than 5%, so this always moves at least one of them. */
    fun stepped(index: Int, max: Int, up: Boolean): Int {
        val line = (index * LINES / max).roundToInt() + if (up) 1 else -1
        val target = (line * max / LINES).roundToInt()
        return (if (up) maxOf(target, index + 1) else minOf(target, index - 1)).coerceIn(0, max)
    }

    /** `50` or `50%`. Null for anything that is not a whole number from 0 to 100. */
    fun parse(text: String): Int? = text.trim().removeSuffix("%").trim().toIntOrNull()?.takeIf { it in 0..100 }

    /** [asked] is the exact percentage the user chose, if any. */
    fun report(before: Int, wanted: Int, now: Int, max: Int, asked: Int? = null): String {
        val level = "${percent(now, max)}%"
        if (now != wanted) return "Android kept the volume at $level" + if (wanted > now) ". Its own volume buttons may go higher." else ""
        val nearest = if (asked != null && asked != percent(now, max)) ", the closest step to $asked%" else ""
        return (if (now == before) "Volume is already at $level" else "Volume $level") + nearest
    }
}

/**
 * Exists only because Android has no smaller permission for clearing notifications. It disconnects as soon as Android
 * connects it, except while Dismiss notifications runs, so between runs no notification is delivered to Droidcast.
 */
class NotificationDismissService : NotificationListenerService() {
    override fun onListenerConnected() { if (waiting?.complete(this) != true) requestUnbind() }
    internal companion object { var waiting: CompletableDeferred<NotificationDismissService>? = null }
}

/** Runs system actions, for the palette and for shortcuts. Every message states what was read back, not what was asked for. */
internal object SystemActions {
    const val PREFIX = "system-action:"
    private const val STREAM = AudioManager.STREAM_MUSIC
    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate) }
    private var running: Job? = null
    private var toast: Toast? = null

    fun available(sdk: Int = Build.VERSION.SDK_INT) = SystemAction.entries.filter { sdk >= it.minSdk }
    fun commands() = available().map(SystemAction::command)
    fun find(id: String): SystemAction? = available().firstOrNull { it.id == id }
    private fun needsScreen(context: Context, action: SystemAction) = action == SystemAction.SET_VOLUME || action.access?.granted(context) == false

    fun run(activity: MainActivity, action: SystemAction) {
        if (needsScreen(activity, action)) { activity.store.focusEpoch++; activity.store.dialog = action.id }
        else start(activity, action) { show(activity, action, it) }
    }

    fun setVolume(activity: MainActivity, percent: Int) =
        show(activity, SystemAction.SET_VOLUME, attempt { volume(activity, 0, percent) { max -> VolumeLevel.index(percent, max) } })

    private fun show(activity: MainActivity, action: SystemAction, message: String?) {
        if (message == null) { activity.finish(); return }
        if (activity.store.dialog == action.id) { activity.store.dialog = null; activity.store.focusEpoch++ }
        // Something else was opened during the wait. A notice inside the palette could cover its controls.
        if (activity.store.dialog != null) toast(activity.applicationContext, message) else activity.store.message = message
    }

    private fun toast(context: Context, message: String) {
        toast?.cancel()
        toast = Toast.makeText(context, message, Toast.LENGTH_SHORT).also(Toast::show)
    }

    /**
     * Runs a recorded shortcut without the palette. Opening the palette for it would pause a video or take the
     * keyboard away from the app in front, and resetting an open one would lose a half-filled form. False when the action has something to ask first.
     */
    fun runShortcut(context: Context, id: String): Boolean {
        val action = find(id) ?: return false
        if (needsScreen(context, action)) return false
        if (!action.worksWhileLocked && context.getSystemService(KeyguardManager::class.java).isKeyguardLocked) return true
        countUse(context, id)
        start(context, action, AudioManager.FLAG_SHOW_UI) { message ->
            // Android's volume panel already shows the level that was reached.
            if (message == null || action.changesVolume && !audio(context).isVolumeFixed) return@start
            toast(context, message)
        }
        return true
    }

    private fun countUse(context: Context, id: String) {
        val prefs = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
        val usage = runCatching { JSONObject(prefs.getString("usage", "{}")!!) }.getOrDefault(JSONObject())
        PalettePreferences.write(prefs, "usage", usage.put(id, usage.optInt(id).coerceAtMost(Int.MAX_VALUE - 1) + 1).toString())
    }

    /** A newer action stops the older one's wait for a result. What was already sent to Android stands. */
    private fun start(context: Context, action: SystemAction, volumeFlags: Int = 0, done: (String?) -> Unit) {
        running?.cancel()
        running = scope.launch { done(attempt { perform(context, action, volumeFlags) }) }
    }

    private inline fun attempt(block: () -> String?): String? = try { block() } catch (_: SecurityException) { "Android did not allow this." }

    /** Null means the effect is visible by itself and the palette should get out of its way. */
    private suspend fun perform(context: Context, action: SystemAction, flags: Int): String? = when (action) {
        SystemAction.PLAY_PAUSE -> playPause(context)
        SystemAction.NEXT_TRACK -> skip(context, KeyEvent.KEYCODE_MEDIA_NEXT, "next track")
        SystemAction.PREVIOUS_TRACK -> skip(context, KeyEvent.KEYCODE_MEDIA_PREVIOUS, "previous track")
        SystemAction.VOLUME_UP, SystemAction.VOLUME_DOWN -> step(context, action == SystemAction.VOLUME_UP, flags)
        SystemAction.TOGGLE_MUTE -> toggleMute(context, flags)
        SystemAction.LOCK_SCREEN -> global(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN, "Android did not lock the screen.")
        SystemAction.POWER_MENU -> global(AccessibilityService.GLOBAL_ACTION_POWER_DIALOG, "Android did not open its power menu.")
        SystemAction.DO_NOT_DISTURB -> toggleDoNotDisturb(context)
        SystemAction.DISMISS_NOTIFICATIONS -> dismissNotifications(context)
        else -> volume(context, flags, action.percent) { max -> VolumeLevel.index(action.percent!!, max) }
    }

    private suspend fun until(millis: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.uptimeMillis() + millis
        while (!condition()) { if (SystemClock.uptimeMillis() >= end) return false; delay(50) }
        return true
    }

    private fun audio(context: Context) = context.getSystemService(AudioManager::class.java)

    private fun sendKey(audio: AudioManager, code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    // Which app gets the key, and whether it obeys, is not reported to ordinary apps. Whether media sound plays on this
    // device is, but not on a TV or speaker it casts to, and an app that has to start first can take longer than this.
    private suspend fun playPause(context: Context): String {
        val audio = audio(context)
        val playing = audio.isMusicActive
        sendKey(audio, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        val changed = until(2000) { audio.isMusicActive != playing }
        return when {
            changed -> if (playing) "Paused" else "Playing"
            playing -> "Sent play / pause, but sound is still playing."
            else -> "No sound on this device yet. If nothing plays, open a media app first."
        }
    }

    private suspend fun skip(context: Context, code: Int, name: String): String {
        val audio = audio(context)
        val playing = audio.isMusicActive
        sendKey(audio, code)
        return if (playing || until(1000) { audio.isMusicActive }) "Sent “$name”" else "Sent “$name”, but nothing is playing on this device."
    }

    private fun volume(context: Context, flags: Int, asked: Int?, target: (max: Int) -> Int): String {
        val audio = audio(context)
        val max = audio.getStreamMaxVolume(STREAM)
        if (audio.isVolumeFixed || max <= 0) return "This device does not let apps change its volume."
        val before = audio.getStreamVolume(STREAM)
        val wanted = target(max)
        audio.setStreamVolume(STREAM, wanted, flags)
        return VolumeLevel.report(before, wanted, audio.getStreamVolume(STREAM), max, asked)
    }

    private fun step(context: Context, up: Boolean, flags: Int) = volume(context, flags, null) { max ->
        val audio = audio(context)
        // A muted stream reads as 0. Step from the level that comes back, as Tinycast does.
        if (audio.isStreamMute(STREAM)) audio.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0)
        VolumeLevel.stepped(audio.getStreamVolume(STREAM), max, up)
    }

    private fun toggleMute(context: Context, flags: Int): String {
        val audio = audio(context)
        if (audio.isVolumeFixed) return "This device does not let apps change its volume."
        val muted = audio.isStreamMute(STREAM)
        audio.adjustStreamVolume(STREAM, AudioManager.ADJUST_TOGGLE_MUTE, flags)
        val level = audio.getStreamVolume(STREAM)
        return when {
            audio.isStreamMute(STREAM) == muted -> "Android did not change the sound."
            !muted -> "Sound muted"
            level == 0 -> "Volume is at 0%. Turn it up to hear sound."
            else -> "Sound is on. Volume ${VolumeLevel.percent(level, audio.getStreamMaxVolume(STREAM))}%"
        }
    }

    private fun global(action: Int, failure: String): String? = if (MenuSearch.service?.performGlobalAction(action) == true) null else failure

    private suspend fun toggleDoNotDisturb(context: Context): String {
        val manager = context.getSystemService(NotificationManager::class.java)
        fun on() = manager.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL
        val wasOn = on()
        manager.setInterruptionFilter(if (wasOn) NotificationManager.INTERRUPTION_FILTER_ALL else NotificationManager.INTERRUPTION_FILTER_PRIORITY)
        val changed = until(2000) { on() != wasOn }
        return when {
            changed -> if (wasOn) "Do Not Disturb is off" else "Do Not Disturb is on"
            // Since Android 15 an app can end only the Do Not Disturb it started itself.
            wasOn -> "Do Not Disturb is still on. Android lets Droidcast turn it off only if Droidcast turned it on. Use Quick Settings."
            else -> "Android did not turn on Do Not Disturb."
        }
    }

    private suspend fun dismissNotifications(context: Context): String {
        val waiting = CompletableDeferred<NotificationDismissService>()
        NotificationDismissService.waiting = waiting
        try {
            NotificationListenerService.requestRebind(ComponentName(context, NotificationDismissService::class.java))
            val service = withTimeoutOrNull(5000) { waiting.await() }
            // Null means that Android did not answer, which is not the same as no notifications.
            fun left() = service?.activeNotifications?.count { it.isClearable }
            when (left()) {
                null -> return "Android did not answer. Turn notification access for Droidcast off and on again."
                0 -> return "No notifications to dismiss"
            }
            service!!.cancelAllNotifications()
            return if (until(2000) { left() == 0 }) "Notifications dismissed" else "Some notifications could not be dismissed."
        } finally {
            if (NotificationDismissService.waiting === waiting) NotificationDismissService.waiting = null
            if (waiting.isCompleted) runCatching { waiting.getCompleted().requestUnbind() }
        }
    }
}
