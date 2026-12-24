@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.LocaleList
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.Dictation.Phase
import dev.tinycast.android.DictationLanguages.Status

private val recordingRed get() = PaletteTheme.tint(0xFFFF6B6B, 0xFFC62828)

@Composable
internal fun DictationScreen(store: PaletteStore, copy: (String) -> Unit, close: () -> Unit) {
    val dictation = store.dictation
    val context = LocalContext.current
    val view = LocalView.current
    fun allowed() = context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    val isWindowFocused by rememberUpdatedState(windowFocused)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) {
            dictation.notice = null
            // Foreground-only microphone access isn't active until the permission dialog finishes closing.
            if (isWindowFocused) dictation.start() else dictation.startWhenFocused = true
        } else {
            // Android stops showing its question after a second refusal, and only app settings can undo that.
            // Closing the first question without an answer looks the same here, but Android will ask again.
            val canAskAgain = (context as? Activity)?.shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) == true
            dictation.notice = Dictation.Notice(if (canAskAgain) KeptText(R.string.mcp_dictation_needs_the_microphone_press_start)
                else KeptText(R.string.mcp_microphone_access_is_off_for_droidcast_press), opensSettings = !canAskAgain)
        }
    }
    fun begin() { if (dictation.canStart) { if (allowed()) dictation.start() else ask.launch(Manifest.permission.RECORD_AUDIO) } }
    val latestBegin by rememberUpdatedState(::begin)
    DisposableEffect(dictation) {
        val start: () -> Unit = { latestBegin() }
        dictation.requestStart = start
        onDispose {
            if (dictation.requestStart === start) dictation.requestStart = null
            // Rotation also disposes this screen, but leaves the route in place.
            if (store.dialog != "dictate") dictation.close()
        }
    }
    LaunchedEffect(windowFocused, dictation.startWhenFocused) {
        if (!windowFocused) return@LaunchedEffect
        dictation.refresh()
        if (dictation.notice?.opensSettings == true && allowed()) dictation.notice = null
        if (dictation.startWhenFocused) {
            dictation.startWhenFocused = false
            if (allowed() && dictation.canStart) dictation.start()
        }
    }
    DisposableEffect(view, dictation.busy) { view.keepScreenOn = dictation.busy; onDispose { view.keepScreenOn = false } }

    // Read at the moment of a key press, which can come before the next frame.
    fun hasText() = dictation.text.text.isNotBlank()
    fun leave() { if (dictation.busy) dictation.cancel() else close() }
    fun copyText() { if (!dictation.busy && hasText()) { copy(dictation.text.text); close() } }
    fun save(kind: String, saved: String) {
        val body = dictation.text.text.trim()
        runCatching { store.save(kind, body.lineSequence().first().take(60), body) }
            .onSuccess { close(); store.message = saved }.onFailure { dictation.notice = Dictation.Notice(it.message?.let(KeptText::raw) ?: KeptText(R.string.could_not_save)) }
    }
    val focus = remember { FocusRequester() }
    // A pressed button disappears with its state, and keys need somewhere to land.
    var phaseShown by remember { mutableStateOf(dictation.phase) }
    LaunchedEffect(dictation.phase) { if (phaseShown != dictation.phase) { phaseShown = dictation.phase; focus.requestFocus() } }

    Shell(tr(R.string.commands_dictate), when {
        dictation.busy -> if (dictation.route == SpeechRoute.SERVICE) tr(R.string.mcp_speech_is_being_sent_to, dictation.service?.label) else tr(R.string.mcp_speech_is_being_turned_into_text_on_this)
        else -> tr(R.string.mcp_the_microphone_is_off_it_turns_on_when_you)
    }, ::leave, Modifier.focusRequester(focus).onPreviewKeyEvent {
        val command = (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed
        when {
            it.type != KeyEventType.KeyDown || it.nativeKeyEvent.repeatCount > 0 -> false
            command && it.key == Key.Enter && hasText() -> { copyText(); true }
            command && it.key == Key.S && hasText() && !dictation.busy -> { save("notes", tr(R.string.mcp_note_saved)); true }
            else -> false
        }
    }.onKeyEvent {
        // After the focused control: Enter on a button, such as Cancel, presses that button.
        if (it.type != KeyEventType.KeyDown || it.nativeKeyEvent.repeatCount > 0 || it.isCtrlPressed || it.isMetaPressed || it.key !in listOf(Key.Enter, Key.NumPadEnter)) false
        else if (dictation.busy) { dictation.stop(); true }
        else if (!hasText()) { begin(); true } else false
    }, footer = {
        if (dictation.busy || !hasText()) Spacer(Modifier.weight(1f))
        when {
            dictation.busy -> {
                TextButton(dictation::cancel, Modifier.heightIn(min = 48.dp).testTag("dictate-cancel")) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
                Spacer(Modifier.width(8.dp))
                Button({ dictation.stop() }, Modifier.heightIn(min = 48.dp).testTag("dictate-stop"), enabled = dictation.phase != Phase.FINISHING) { Text(tr(R.string.stop)) }
            }
            hasText() -> FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(::begin, Modifier.heightIn(min = 48.dp).testTag("dictate-start"), enabled = dictation.canStart) { Text(tr(R.string.mcp_dictate_more)) }
                Button(::copyText, Modifier.heightIn(min = 48.dp).testTag("dictate-copy")) { Text(tr(R.string.copy)) }
            }
            else -> Button(::begin, Modifier.heightIn(min = 48.dp).testTag("dictate-start"), enabled = dictation.canStart) { Text(tr(R.string.mcp_start_listening)) }
        }
    }) {
        if (dictation.busy) { ListeningBody(dictation); return@Shell }
        dictation.notice?.let { notice ->
            Text(notice.text, color = if (notice.problem) MaterialTheme.colorScheme.error else PaletteTheme.ink, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.testTag("dictate-notice").semantics { liveRegion = LiveRegionMode.Polite })
            if (notice.opensSettings) OutlinedButton({
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, Modifier.padding(top = 8.dp).heightIn(min = 48.dp).testTag("dictate-app-settings")) { Text(tr(R.string.mcp_open_app_settings)) }
            Spacer(Modifier.height(16.dp))
        }
        if (hasText() || dictation.text.text.isNotEmpty()) {
            OutlinedTextField(dictation.text, { dictation.text = it }, label = { Text(tr(R.string.text)) }, shape = RoundedCornerShape(10.dp),
                textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.paletteFocusBookmark().fillMaxWidth().heightIn(min = 96.dp, max = 240.dp).testTag("dictate-text"))
            if (hasText()) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ save("notes", tr(R.string.mcp_note_saved)) }, Modifier.heightIn(min = 48.dp).testTag("dictate-note")) { Text(tr(R.string.mcp_save_as_note)) }
                OutlinedButton({ save("clips", tr(R.string.mcp_clip_saved)) }, Modifier.heightIn(min = 48.dp).testTag("dictate-clip")) { Text(tr(R.string.mcp_save_as_clip)) }
                OutlinedButton({
                    val query = DictationText.asSearch(dictation.text.text)
                    close(); store.filter("All"); store.search(query)
                }, Modifier.heightIn(min = 48.dp).testTag("dictate-search")) { Text(tr(R.string.mcp_search_for_this)) }
            }
            Spacer(Modifier.height(20.dp))
        }
        Recognizer(dictation)
    }
}

@Composable
private fun ListeningBody(dictation: Dictation) {
    val listening = dictation.phase == Phase.LISTENING
    Row(verticalAlignment = Alignment.CenterVertically) {
        Glyph("microphone", if (listening) recordingRed else PaletteTheme.secondary, 28)
        Spacer(Modifier.width(12.dp))
        Text(when (dictation.phase) { Phase.LISTENING -> tr(R.string.mcp_listening); Phase.STARTING -> tr(R.string.mcp_starting_the_microphone); else -> tr(R.string.mcp_microphone_off_finishing_the_text) },
            fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f).testTag("dictate-phase").semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (listening) Canvas(Modifier.padding(top = 16.dp).fillMaxWidth().height(40.dp)) {
        val step = size.width / dictation.levels.size
        dictation.levels.forEachIndexed { index, level ->
            val height = size.height * (.12f + .88f * level)
            drawRoundRect(recordingRed, Offset(index * step + step * .3f, (size.height - height) / 2), Size(step * .4f, height), CornerRadius(step * .2f))
        }
    }
    Text(dictation.preview.text.ifEmpty { tr(R.string.mcp_your_words_appear_here) }, fontSize = 16.sp, lineHeight = 24.sp,
        color = if (dictation.preview.text.isEmpty()) PaletteTheme.secondary else PaletteTheme.ink, modifier = Modifier.padding(top = 16.dp).testTag("dictate-partial"))
}

/** Which recognizer is used and what it needs before it can start. */
@Composable
private fun Recognizer(dictation: Dictation) {
    val service = dictation.service
    if (dictation.route == null) {
        if (service != null) ServiceChoice(dictation, service, if (Build.VERSION.SDK_INT >= 31) tr(R.string.mcp_this_device_has_no_on_device_speech, service.label)
            else tr(R.string.mcp_on_device_speech_recognition_needs_android, Build.VERSION.RELEASE, service.label))
        else Text(tr(R.string.mcp_android_reports_no_speech_recognizer_on_this),
            fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("dictate-unavailable"))
        return
    }
    val (tag, status) = dictation.language
    LanguagePicker(dictation, tag)
    if (dictation.route == SpeechRoute.SERVICE && service != null) {
        Detail(tr(R.string.mcp_speech_goes_to_which_may_send_it_over_the, service.label), "dictate-route")
        OutlinedButton({ dictation.allowService(null) }, Modifier.heightIn(min = 48.dp).testTag("dictate-service-off")) { Text(tr(R.string.mcp_stop_using, service.label)) }
    } else {
        Detail(when {
            dictation.downloading != null -> dictation.downloading!!.let { if (it < 0) tr(R.string.mcp_downloading, DictationLanguages.name(tag)) else tr(R.string.mcp_downloading_2, DictationLanguages.name(tag), it) }
            dictation.checking && dictation.languages == null -> tr(R.string.mcp_checking_which_languages_are_on_this_device)
            status == Status.DOWNLOADABLE -> tr(R.string.mcp_isnt_on_this_device_yet_your_speech_service, DictationLanguages.name(tag))
            status == Status.PENDING -> tr(R.string.mcp_android_is_still_downloading, DictationLanguages.name(tag))
            status == Status.UNSUPPORTED -> tr(R.string.mcp_cant_be_recognized_on_this_device_choose, DictationLanguages.name(tag))
            else -> tr(R.string.mcp_speech_is_turned_into_text_on_this_device)
        }, "dictate-route")
        val percent = dictation.downloading
        if (percent != null) { if (percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth()) }
        else if (status == Status.DOWNLOADABLE) OutlinedButton(dictation::download, Modifier.heightIn(min = 48.dp).testTag("dictate-download")) { Text(tr(R.string.mcp_download_language)) }
        else if (status == Status.PENDING) OutlinedButton(dictation::refresh, Modifier.heightIn(min = 48.dp).testTag("dictate-recheck")) { Text(tr(R.string.mcp_check_again)) }
        else if (status == Status.UNSUPPORTED && service != null) { Spacer(Modifier.height(16.dp)); ServiceChoice(dictation, service, tr(R.string.mcp_another_speech_service_is_installed_can_do, service.label)) }
    }
    Row(Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp).toggleable(dictation.adaptCapitals, role = Role.Switch, onValueChange = dictation::chooseCapitals)
        .testTag("dictate-capitals"), verticalAlignment = Alignment.CenterVertically) {
        Text(tr(R.string.mcp_capitalize_to_fit_the_sentence), fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(dictation.adaptCapitals, null)
    }
}

@Composable
private fun Detail(text: String, tag: String) = Text(text, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
    modifier = Modifier.padding(vertical = 8.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

@Composable
private fun ServiceChoice(dictation: Dictation, service: SpeechService, explanation: String) {
    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("dictate-service")) {
        Column(Modifier.padding(16.dp)) {
            Text(explanation, fontSize = 14.sp, lineHeight = 21.sp)
            OutlinedButton({ dictation.allowService(service) }, Modifier.padding(top = 12.dp).heightIn(min = 48.dp).testTag("dictate-service-on")) { Text(tr(R.string.mcp_use, service.label)) }
        }
    }
}

@Composable
private fun LanguagePicker(dictation: Dictation, tag: String) {
    var menu by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ menu = true }, Modifier.paletteFocusBookmark().heightIn(min = 48.dp).testTag("dictate-language"), enabled = dictation.downloading == null) {
            Text(tr(R.string.mcp_language, DictationLanguages.name(tag)))
        }
        val choices = remember(dictation.languages, dictation.route, dictation.chosenLanguage, Languages.shown) {
            val listed = dictation.languages?.all?.takeIf { it.isNotEmpty() && dictation.route == SpeechRoute.DEVICE }
                ?: LocaleList.getDefault().let { list -> (0 until list.size()).map { list[it].stripExtensions().toLanguageTag() } + DictationLanguages.common }
            listOf(PaletteChoice("dictate-language-device", tr(R.string.mcp_device_language), checked = dictation.chosenLanguage == null) { dictation.chooseLanguage(null) }) +
                listed.distinct().map { it to DictationLanguages.name(it) }.sortedWith(compareBy(Languages.byName()) { it.second }).map { (tag, name) ->
                    PaletteChoice("dictate-language-$tag", name, checked = dictation.chosenLanguage == tag) { dictation.chooseLanguage(tag) }
                }
        }
        PaletteChoiceMenu(menu, { menu = false }, choices, title = tr(R.string.mcp_language_2), searchable = true, list = MenuList.LANGUAGES)
    }
}
