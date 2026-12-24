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
        granted -> tr(R.string.widgets_access_is_on_you_can_run_this_now)
        stalled -> tr(R.string.widgets_android_has_not_started_this_service_turn_it)
        else -> tr(R.string.widgets_this_needs_access_that_is_off)
    }
    Shell(action.title, summary, close, footer = {
        if (granted) Button(onClick = { SystemActions.run(activity, action) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("system-action-run")) { Text(action.title) }
        else Button(onClick = {
            try { activity.startActivity(access.settings(activity)) }
            catch (_: ActivityNotFoundException) { activity.store.message = tr(R.string.widgets_this_device_has_no_settings_page_for_this) }
        }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("system-action-enable")) { Text(if (access == ActionAccess.SERVICE) tr(R.string.open_accessibility_settings) else tr(R.string.widgets_open_android_settings)) }
    }) {
        explanation(action).forEach { Text(it, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
    }
}

private fun explanation(action: SystemAction): List<String> = when (action.access) {
    ActionAccess.DO_NOT_DISTURB -> listOf(
        tr(R.string.widgets_android_asks_you_to_allow_this_once_in),
        tr(R.string.widgets_droidcast_turns_do_not_disturb_on_or_off)
    )
    ActionAccess.NOTIFICATIONS -> listOf(
        tr(R.string.widgets_android_lets_an_app_dismiss_notifications),
        tr(R.string.widgets_droidcast_connects_only_while_this_command),
        tr(R.string.widgets_the_same_access_also_covers_do_not_disturb),
        tr(R.string.widgets_in_android_settings_choose_droidcast_dismiss)
    )
    else -> listOf(
        if (action == SystemAction.LOCK_SCREEN) tr(R.string.widgets_android_lets_an_app_lock_the_screen_only)
        else tr(R.string.widgets_android_lets_an_app_open_the_power_menu_only),
        tr(R.string.widgets_droidcast_uses_droidcast_app_actions_the),
        tr(R.string.widgets_in_android_settings_choose_droidcast_app)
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
    Shell(tr(R.string.widgets_set_volume), tr(R.string.widgets_media_volume_is_now, current), close, footer = {
        Spacer(Modifier.weight(1f))
        TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
        Spacer(Modifier.width(8.dp))
        Button(onClick = ::submit, modifier = Modifier.heightIn(min = 48.dp).testTag("volume-set")) { Text(tr(R.string.widgets_set_volume)) }
    }) {
        OutlinedTextField(value, { if (it.text != value.text) error = false; value = it }, label = { Text(tr(R.string.widgets_volume_0_to_100), fontSize = 12.sp) }, suffix = { Text("%") },
            singleLine = true, isError = error, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done), keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.paletteFocusBookmark().focusRequester(focus).onGloballyPositioned { ready = true }.fillMaxWidth().testTag("volume-field"))
        if (error) Text(tr(R.string.widgets_type_a_whole_number_from_0_to_100), color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
            modifier = Modifier.padding(top = 8.dp).testTag("volume-error").semantics { liveRegion = LiveRegionMode.Polite })
    }
}

/** Outlines on the same 24 by 24 grid as [Glyph]. */
private const val SPEAKER = "M4 9.5h3.5L12 6v12l-4.5-3.5H4z"
private val outlines = mapOf(
    "play-pause" to "M4 6l7 6-7 6zM16 6v12M20 6v12",
    "next" to "M6 6l9 6-9 6zM18 6v12",
    "previous" to "M18 6l-9 6 9 6zM6 6v12",
    "volume" to "$SPEAKER M15.5 9.5q2 2.5 0 5M18 7q4 5 0 10",
    "mute" to "$SPEAKER M16 9.5l5 5M21 9.5l-5 5",
    "lock" to "M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3",
    "power" to "M12 3.5v8M7.5 6.5a7 7 0 1 0 9 0",
    "moon" to "M19.5 14A8 8 0 1 1 10 4.5a6.5 6.5 0 0 0 9.5 9.5z",
    "bell" to "M5.5 17h13l-1.5-2.5V11a5 5 0 0 0-10 0v3.5zM10.5 20h3"
).mapValues { (_, data) -> PathParser().parsePathString(data).toNodes() }
internal val systemGlyphs = outlines.keys

internal fun DrawScope.systemGlyph(name: String, tint: Color) = scale(size.width / 24f, Offset.Zero) {
    drawPath(PathParser().addPathNodes(outlines.getValue(name)).toPath(), tint, style = Stroke(1.6f, cap = StrokeCap.Round, join = StrokeJoin.Round))
}
