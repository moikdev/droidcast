package dev.tinycast.android

import android.view.KeyEvent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.input.key.onPreInterceptKeyBeforeSoftKeyboard
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.dp

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun EmojiKeywordEditor(entry: EmojiEntry, store: EmojiStore, current: () -> Boolean, saved: (Boolean) -> Unit, close: () -> Unit) {
    var original by rememberSaveable { mutableStateOf(store.customKeywordText(entry.id)) }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue(original)) }
    var conflict by rememberSaveable { mutableStateOf(false) }
    val error = remember(draft.text, Languages.shown) {
        runCatching { EmojiCatalog.cleanCustomKeywords(draft.text) }.exceptionOrNull()?.message
    }
    val menus = LocalPaletteMenus.current
    val view = LocalView.current
    val focus = remember { FocusRequester() }
    fun save() {
        val input = draft
        if (!current() || input.isConverting(view) || conflict) return
        // A key event can follow an edit before Compose updates the displayed error.
        val written = try {
            store.saveCustomKeywords(entry.id, original, input.text)
        } catch (_: IllegalArgumentException) {
            return
        }
        if (written) saved(input.text.isBlank()) else conflict = true
    }

    Shell(tr(R.string.calculator_custom_keywords), "${entry.glyph}  ${entry.label}", close,
        Modifier.onPreInterceptKeyBeforeSoftKeyboard {
            draft.takesEscapeFromKeyboard(it.nativeKeyEvent, view).also { taken -> if (taken) { menus.claimPress(it.nativeKeyEvent); close() } }
        }.onPreviewKeyEvent {
            val e = it.nativeKeyEvent
            val cancel = e.keyCode == KeyEvent.KEYCODE_ESCAPE
            val saveChord = e.keyCode == KeyEvent.KEYCODE_S && (e.isCtrlPressed xor e.isMetaPressed) && !e.isAltPressed && !e.isShiftPressed
            if (cancel || saveChord) {
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) {
                    menus.claimPress(e)
                    if (cancel) close() else save()
                }
                true
            } else false
        }, backLabel = tr(R.string.calculator_back_to_emoji_picker), footer = {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("emoji-keywords-cancel")) { Text(tr(R.string.cancel)) }
            Button(onClick = ::save, enabled = error == null && !conflict && !draft.isConverting(view),
                modifier = Modifier.heightIn(min = 48.dp).testTag("emoji-keywords-save")) { Text(tr(R.string.save)) }
        }) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        OutlinedTextField(draft, { draft = it }, label = { Text(tr(R.string.calculator_keywords)) },
            supportingText = { Text(error ?: tr(R.string.calculator_one_word_or_phrase_per_line_clear_all_lines)) },
            isError = error != null, minLines = 2, maxLines = 5,
            // Keywords are often not words, such as "lgtm", and a keyboard would rewrite them.
            keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth().paletteFocusBookmark(focus).testTag("emoji-keywords-field"))
        if (conflict) {
            // Save is off now, and with the keyboard open the reason could be below the visible part of the form.
            val shown = remember { BringIntoViewRequester() }
            LaunchedEffect(Unit) { withFrameNanos { }; shown.bringIntoView() }
            Column(Modifier.bringIntoViewRequester(shown)) {
                Text(tr(R.string.calculator_these_keywords_changed_in_another_window), color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                TextButton(onClick = {
                    if (current()) {
                        original = store.customKeywordText(entry.id)
                        draft = TextFieldValue(original)
                        conflict = false
                    }
                }, modifier = Modifier.heightIn(min = 48.dp).testTag("emoji-keywords-reload")) { Text(tr(R.string.calculator_load_saved_keywords)) }
            }
        }
    }
}
