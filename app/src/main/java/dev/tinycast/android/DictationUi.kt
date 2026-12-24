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
            dictation.notice = Dictation.Notice(if (canAskAgain) "Dictation needs the microphone. Press Start listening to be asked again."
                else "Microphone access is off for Droidcast. Press Start listening. If Android doesn't ask, turn it on in Android's app settings.", opensSettings = !canAskAgain)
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
            .onSuccess { close(); store.message = saved }.onFailure { dictation.notice = Dictation.Notice(it.message ?: "Could not save") }
    }
    val focus = remember { FocusRequester() }
    // A pressed button disappears with its state, and keys need somewhere to land.
    var phaseShown by remember { mutableStateOf(dictation.phase) }
    LaunchedEffect(dictation.phase) { if (phaseShown != dictation.phase) { phaseShown = dictation.phase; focus.requestFocus() } }

    Shell("Dictate", when {
        dictation.busy -> if (dictation.route == SpeechRoute.SERVICE) "Speech is being sent to ${dictation.service?.label}." else "Speech is being turned into text on this device."
        else -> "The microphone is off. It turns on when you press Start and off when you pause, stop or leave. Droidcast keeps no audio."
    }, ::leave, Modifier.focusRequester(focus).onPreviewKeyEvent {
        val command = (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed
        when {
            it.type != KeyEventType.KeyDown || it.nativeKeyEvent.repeatCount > 0 -> false
            command && it.key == Key.Enter && hasText() -> { copyText(); true }
            command && it.key == Key.S && hasText() && !dictation.busy -> { save("notes", "Note saved"); true }
            else -> false
        }
    }.onKeyEvent {
        // After the focused control: Enter on a button, such as Cancel, presses that button.
        if (it.type != KeyEventType.KeyDown || it.nativeKeyEvent.repeatCount > 0 || it.isCtrlPressed || it.isMetaPressed || it.key !in listOf(Key.Enter, Key.NumPadEnter)) false
        else if (dictation.busy) { dictation.stop(); true }
        else if (!hasText()) { begin(); true } else false
    }, footer = {
        Spacer(Modifier.weight(1f))
        when {
            dictation.busy -> {
                TextButton(dictation::cancel, Modifier.heightIn(min = 48.dp).testTag("dictate-cancel")) { Text("Cancel", color = PaletteTheme.secondary) }
                Spacer(Modifier.width(8.dp))
                Button({ dictation.stop() }, Modifier.heightIn(min = 48.dp).testTag("dictate-stop"), enabled = dictation.phase != Phase.FINISHING) { Text("Stop") }
            }
            hasText() -> {
                TextButton(::begin, Modifier.heightIn(min = 48.dp).testTag("dictate-start"), enabled = dictation.canStart) { Text("Dictate more") }
                Spacer(Modifier.width(8.dp))
                Button(::copyText, Modifier.heightIn(min = 48.dp).testTag("dictate-copy")) { Text("Copy") }
            }
            else -> Button(::begin, Modifier.heightIn(min = 48.dp).testTag("dictate-start"), enabled = dictation.canStart) { Text("Start listening") }
        }
    }) {
        if (dictation.busy) { ListeningBody(dictation); return@Shell }
        dictation.notice?.let { notice ->
            Text(notice.text, color = if (notice.problem) MaterialTheme.colorScheme.error else PaletteTheme.ink, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.testTag("dictate-notice").semantics { liveRegion = LiveRegionMode.Polite })
            if (notice.opensSettings) OutlinedButton({
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }, Modifier.padding(top = 8.dp).heightIn(min = 48.dp).testTag("dictate-app-settings")) { Text("Open app settings") }
            Spacer(Modifier.height(16.dp))
        }
        if (hasText() || dictation.text.text.isNotEmpty()) {
            OutlinedTextField(dictation.text, { dictation.text = it }, label = { Text("Text") }, shape = RoundedCornerShape(10.dp),
                textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp), keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences),
                modifier = Modifier.paletteFocusBookmark().fillMaxWidth().heightIn(min = 96.dp, max = 240.dp).testTag("dictate-text"))
            if (hasText()) FlowRow(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton({ save("notes", "Note saved") }, Modifier.heightIn(min = 48.dp).testTag("dictate-note")) { Text("Save as note") }
                OutlinedButton({ save("clips", "Clip saved") }, Modifier.heightIn(min = 48.dp).testTag("dictate-clip")) { Text("Save as clip") }
                OutlinedButton({
                    val query = DictationText.asSearch(dictation.text.text)
                    close(); store.filter("All"); store.search(query)
                }, Modifier.heightIn(min = 48.dp).testTag("dictate-search")) { Text("Search for this") }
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
        Text(when (dictation.phase) { Phase.LISTENING -> "Listening"; Phase.STARTING -> "Starting the microphone…"; else -> "Microphone off. Finishing the text…" },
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
    Text(dictation.preview.text.ifEmpty { "Your words appear here." }, fontSize = 16.sp, lineHeight = 24.sp,
        color = if (dictation.preview.text.isEmpty()) PaletteTheme.secondary else PaletteTheme.ink, modifier = Modifier.padding(top = 16.dp).testTag("dictate-partial"))
}

/** Which recognizer is used and what it needs before it can start. */
@Composable
private fun Recognizer(dictation: Dictation) {
    val service = dictation.service
    if (dictation.route == null) {
        if (service != null) ServiceChoice(dictation, service, if (Build.VERSION.SDK_INT >= 31) "This device has no on-device speech recognizer."
            else "On-device speech recognition needs Android 12 or later. This device has Android ${Build.VERSION.RELEASE}.")
        else Text("Android reports no speech recognizer on this device, so Droidcast can't dictate. Turn on or install a speech recognition service, then come back.",
            fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("dictate-unavailable"))
        return
    }
    val (tag, status) = dictation.language
    LanguagePicker(dictation, tag)
    if (dictation.route == SpeechRoute.SERVICE && service != null) {
        Detail("Speech goes to ${service.label}, which may send it over the internet.", "dictate-route")
        OutlinedButton({ dictation.allowService(null) }, Modifier.heightIn(min = 48.dp).testTag("dictate-service-off")) { Text("Stop using ${service.label}") }
    } else {
        Detail(when {
            dictation.downloading != null -> dictation.downloading!!.let { if (it < 0) "Downloading ${DictationLanguages.name(tag)}…" else "Downloading ${DictationLanguages.name(tag)}: $it%" }
            dictation.checking && dictation.languages == null -> "Checking which languages are on this device…"
            status == Status.DOWNLOADABLE -> "${DictationLanguages.name(tag)} isn't on this device yet. Your speech service can download it, and may ask you first."
            status == Status.PENDING -> "Android is still downloading ${DictationLanguages.name(tag)}."
            status == Status.UNSUPPORTED -> "${DictationLanguages.name(tag)} can't be recognized on this device. Choose another language."
            else -> "Speech is turned into text on this device."
        }, "dictate-route")
        val percent = dictation.downloading
        if (percent != null) { if (percent < 0) LinearProgressIndicator(Modifier.fillMaxWidth()) else LinearProgressIndicator({ percent / 100f }, Modifier.fillMaxWidth()) }
        else if (status == Status.DOWNLOADABLE) OutlinedButton(dictation::download, Modifier.heightIn(min = 48.dp).testTag("dictate-download")) { Text("Download language") }
        else if (status == Status.PENDING) OutlinedButton(dictation::refresh, Modifier.heightIn(min = 48.dp).testTag("dictate-recheck")) { Text("Check again") }
        else if (status == Status.UNSUPPORTED && service != null) { Spacer(Modifier.height(16.dp)); ServiceChoice(dictation, service, "Another speech service is installed.") }
    }
    Row(Modifier.padding(top = 8.dp).fillMaxWidth().heightIn(min = 48.dp).toggleable(dictation.adaptCapitals, role = Role.Switch, onValueChange = dictation::chooseCapitals)
        .testTag("dictate-capitals"), verticalAlignment = Alignment.CenterVertically) {
        Text("Capitalize to fit the sentence", fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.weight(1f))
        Spacer(Modifier.width(12.dp))
        Switch(dictation.adaptCapitals, null)
    }
}

@Composable
private fun Detail(text: String, tag: String) = Text(text, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
    modifier = Modifier.padding(vertical = 8.dp).testTag(tag).semantics { liveRegion = LiveRegionMode.Polite })

@Composable
private fun ServiceChoice(dictation: Dictation, service: SpeechService, reason: String) {
    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("dictate-service")) {
        Column(Modifier.padding(16.dp)) {
            Text("$reason ${service.label} can do it instead, but it may send your speech over the internet to its own servers. Its privacy policy applies, not Droidcast's.",
                fontSize = 14.sp, lineHeight = 21.sp)
            OutlinedButton({ dictation.allowService(service) }, Modifier.padding(top = 12.dp).heightIn(min = 48.dp).testTag("dictate-service-on")) { Text("Use ${service.label}") }
        }
    }
}

@Composable
private fun LanguagePicker(dictation: Dictation, tag: String) {
    var menu by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ menu = true }, Modifier.paletteFocusBookmark().heightIn(min = 48.dp).testTag("dictate-language"), enabled = dictation.downloading == null) {
            Text("Language: ${DictationLanguages.name(tag)}")
        }
        val choices = remember(dictation.languages, dictation.route, dictation.chosenLanguage) {
            val listed = dictation.languages?.all?.takeIf { it.isNotEmpty() && dictation.route == SpeechRoute.DEVICE }
                ?: LocaleList.getDefault().let { list -> (0 until list.size()).map { list[it].stripExtensions().toLanguageTag() } + DictationLanguages.common }
            listOf(PaletteChoice("dictate-language-device", "Device language", checked = dictation.chosenLanguage == null) { dictation.chooseLanguage(null) }) +
                listed.distinct().map { it to DictationLanguages.name(it) }.sortedBy { it.second }.map { (tag, name) ->
                    PaletteChoice("dictate-language-$tag", name, checked = dictation.chosenLanguage == tag) { dictation.chooseLanguage(tag) }
                }
        }
        PaletteChoiceMenu(menu, { menu = false }, choices, title = "Language", searchable = true, list = MenuList.LANGUAGES)
    }
}
