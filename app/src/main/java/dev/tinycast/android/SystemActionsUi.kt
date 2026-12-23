package dev.tinycast.android

import android.content.ActivityNotFoundException
import android.media.AudioManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect

/** Shown when an action has something to ask first: a volume, or access that only the user can give. */
@Composable
internal fun SystemActionScreen(action: SystemAction, close: () -> Unit) {
    val activity = LocalActivity.current as? MainActivity ?: return
    val access = action.access
    if (access == null) { SetVolume(activity, close); return }
    // Access is given on another page, so look again whenever this one is back. Resuming matters because nothing is
    // recomposed while stopped, and focus matters because in split screen both pages stay resumed.
    val focused = LocalWindowInfo.current.isWindowFocused
    var resumes by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) { resumes++; onPauseOrDispose {} }
    val granted = remember(resumes, focused, MenuSearch.service) { access.granted(activity) }
    val stalled = access == ActionAccess.SERVICE && KeyboardServiceConsent.read(activity, MenuSearchService::class.java) == KeyboardConsent.APPROVED
    val summary = when {
        granted -> "Access is on. You can run this now."
        stalled -> "Android has not started this service. Turn it off and on again."
        else -> "This needs access that is off."
    }
    Shell(action.title, summary, close, footer = {
        if (granted) Button(onClick = { SystemActions.run(activity, action) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("system-action-run")) { Text(action.title) }
        else Button(onClick = {
            try { activity.startActivity(access.settings(activity)) }
            catch (_: ActivityNotFoundException) { activity.store.message = "This device has no settings page for this access." }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("system-action-enable")) { Text(if (access == ActionAccess.SERVICE) "Open accessibility settings" else "Open Android settings") }
    }) {
        explanation(action).forEach { Text(it, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
    }
}

private const val BLOCKED = "You can turn it off there at any time. If the switch is blocked, open App info for Droidcast, choose the menu at the top, then “Allow restricted settings”."

private fun explanation(action: SystemAction): List<String> = when (action.access) {
    ActionAccess.DO_NOT_DISTURB -> listOf(
        "Android asks you to allow this once. In Android settings, choose Droidcast and allow Do Not Disturb access. Newer Android versions call it Modes access. You can remove it there at any time.",
        "Droidcast turns Do Not Disturb on or off only when you run this command. The people and apps you let through in Android still get through."
    )
    ActionAccess.NOTIFICATIONS -> listOf(
        "Android lets an app dismiss notifications only if it may also read them. That is a lot of access for one command, so leave it off if you do not need this.",
        "Droidcast connects only while this command runs. It checks which notifications can be cleared, clears them and disconnects. It does not look at what they say, and saves, logs and sends nothing.",
        "The same access also covers Do Not Disturb. Droidcast changes that only when you run Toggle Do Not Disturb.",
        "In Android settings, choose “Droidcast dismiss notifications” and allow it. $BLOCKED"
    )
    else -> listOf(
        if (action == SystemAction.LOCK_SCREEN) "Android lets an app lock the screen only through an accessibility service."
        else "Android lets an app open the power menu only through an accessibility service. Restart and shut down are choices in that menu. Nothing happens until you choose one.",
        "Droidcast uses “Droidcast app actions”, the service that Search app actions also uses. It can read the screen, but does so only when you run Search app actions. This command reads nothing.",
        "In Android settings, choose “Droidcast app actions” and turn it on. $BLOCKED"
    )
}

@Composable
private fun SetVolume(activity: MainActivity, close: () -> Unit) {
    val current = remember {
        activity.getSystemService(AudioManager::class.java).run { VolumeLevel.percent(getStreamVolume(AudioManager.STREAM_MUSIC), getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)) }
    }
    var value by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(current.toString().let { TextFieldValue(it, TextRange(0, it.length)) }) }
    var error by rememberSaveable { mutableStateOf(false) }
    val focus = remember { FocusRequester() }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(ready) { if (ready) focus.requestFocus() }
    fun submit() { VolumeLevel.parse(value.text)?.let { SystemActions.setVolume(activity, it) } ?: run { error = true } }
    Shell("Set volume", "Media volume is $current% now.", close, footer = {
        Spacer(Modifier.weight(1f))
        TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text("Cancel", color = PaletteTheme.secondary) }
        Spacer(Modifier.width(8.dp))
        Button(onClick = ::submit, modifier = Modifier.heightIn(min = 48.dp).testTag("volume-set")) { Text("Set volume") }
    }) {
        OutlinedTextField(value, { if (it.text != value.text) error = false; value = it }, label = { Text("Volume, 0 to 100", fontSize = 12.sp) }, suffix = { Text("%") },
            singleLine = true, isError = error, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.paletteFocusBookmark().focusRequester(focus).onGloballyPositioned { ready = true }.fillMaxWidth().testTag("volume-field"))
        if (error) Text("Type a whole number from 0 to 100.", color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
            modifier = Modifier.padding(top = 8.dp).testTag("volume-error").semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Outlines on the same 24 by 24 grid as [Glyph]. */
private const val SPEAKER = "M4 9.5h3.5L12 6v12l-4.5-3.5H4z"
private val outlines = mapOf(
    "play" to "M4 6l7 6-7 6zM16 6v12M20 6v12",
    "next" to "M6 6l9 6-9 6zM18 6v12",
    "previous" to "M18 6l-9 6 9 6zM6 6v12",
    "volume" to "$SPEAKER M15.5 9.5q2 2.5 0 5M18 7q4 5 0 10",
    "mute" to "$SPEAKER M16 9.5l5 5M21 9.5l-5 5",
    "lock" to "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3",
    "power" to "M12 3.5v8M7.5 6.5a7 7 0 1 0 9 0",
    "home" to "M4 11.5L12 5l8 6.5M6.5 10v9.5h11V10",
    "moon" to "M19.5 14A8 8 0 1 1 10 4.5a6.5 6.5 0 0 0 9.5 9.5z",
    "bell" to "M5.5 17h13l-1.5-2.5V11a5 5 0 0 0-10 0v3.5zM10.5 20h3"
).mapValues { (_, data) -> PathParser().parsePathString(data).toNodes() }
internal val systemGlyphs = outlines.keys

internal fun DrawScope.systemGlyph(name: String, tint: Color) = scale(size.width / 24f, Offset.Zero) {
    drawPath(PathParser().addPathNodes(outlines.getValue(name)).toPath(), tint, style = Stroke(1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
