@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZonedDateTime
import java.util.Locale
import java.util.UUID

internal object SnippetRules {
    const val MAX_COUNT = 2000
    const val MAX_KEYWORD = 64
    private const val MAX_TITLE = 512
    private const val MAX_BODY = 131_072

    /** The editor and the backup reader share these, so a saved snippet can always be exported. */
    fun validate(item: SavedItem) {
        require(item.title.isNotBlank()) { tr(R.string.commands_give_it_a_name_first) }
        require(item.title.length <= MAX_TITLE) { tr(R.string.custom_use_a_name_of_up_to_characters, MAX_TITLE) }
        require(item.body.isNotBlank()) { tr(R.string.custom_add_the_text_you_want_to_reuse) }
        require(item.body.length <= MAX_BODY) { tr(R.string.custom_this_snippet_is_too_long_use_up_to, MAX_BODY) }
        require(item.alias.length <= MAX_KEYWORD && item.alias.none(Char::isWhitespace)) {
            tr(R.string.custom_keywords_are_one_word_of_up_to_characters, MAX_KEYWORD)
        }
    }
}

internal sealed interface SnippetExpansion {
    class Ready(val result: TemplateEngine.Result) : SnippetExpansion { val text get() = result.text }
    class Incomplete(val result: TemplateEngine.Result) : SnippetExpansion
    class Failed(val message: String, val result: TemplateEngine.Result? = null) : SnippetExpansion
}

/**
 * One use of a snippet, or of a quicklink when [link] is set. The clock, clipboard, UUIDs and library are captured when it opens,
 * so the preview, later edits to the fields and the copied text always agree.
 */
internal class SnippetSession(val item: SavedItem, snippets: List<SavedItem>, private val capture: Capture,
                              val link: Boolean = false, typed: String? = null, val paste: Boolean = false) {
    class Capture(val now: ZonedDateTime, val locale: Locale, val timePattern: String?, val dateTimePattern: String?, val clipboardIsSensitive: () -> Boolean = { false }, clipboard: () -> List<String>) {
        val clipboard by lazy(LazyThreadSafetyMode.NONE, clipboard)
    }

    private val library = TemplateEngine.Library(snippets)
    val values = mutableStateMapOf<String, String>()
    var selection by mutableStateOf("")
    private val uuids = ArrayList<String>()
    /** Some `{clipboard}` part, at whichever offset it asks for, has no text. Every expansion reads the same parts. */
    var clipboardIsEmpty = false; private set
    /** The text has clipboard text in it that its app marked as sensitive, so a copy of it must keep that mark. */
    var isSensitive = false; private set

    val expansion: SnippetExpansion by derivedStateOf { expand(values.toMap(), selection) }
    val arguments: List<TemplateEngine.Argument>
    val readsSelection: Boolean
    /** Something this needs, or lacks, before it can be copied or opened without asking. */
    val asksForInput: Boolean
    /** Ignores the app saved with a quicklink, for this opening only. */
    var defaultApp = false

    init {
        val first = when (val opened = expand(emptyMap(), "")) {
            is SnippetExpansion.Ready -> opened.result
            is SnippetExpansion.Incomplete -> opened.result
            is SnippetExpansion.Failed -> opened.result
        }
        arguments = first?.arguments.orEmpty()
        readsSelection = first?.readsSelection == true
        // A required choice starts on its first option, as upstream does.
        arguments.filter { it.required && it.options.isNotEmpty() }.forEach { values[it.name] = it.default ?: it.options.first() }
        // Text typed after an alias answers the first text field, then opens if nothing else is owed.
        val answered = typed?.takeIf(String::isNotBlank)?.let { text ->
            val fields = arguments.filter { it.options.isEmpty() }
            val field = fields.firstOrNull { it.required } ?: fields.firstOrNull()
            if (field != null) values[field.name] = text else if (readsSelection) selection = text
            field?.name
        }
        asksForInput = expansion !is SnippetExpansion.Ready || first?.missing.orEmpty().any { it != answered } ||
            (readsSelection && selection.isEmpty()) || clipboardIsEmpty || (link && arguments.isNotEmpty() && answered == null)
    }

    fun set(name: String, value: String) { if (value.isEmpty()) values.remove(name) else values[name] = value }
    /** A choice may be empty text, which is a value here and not a cleared field. */
    fun choose(name: String, option: String) { values[name] = option }
    /** Nothing is missing any more, so the link can open without the fill-in screen. */
    val opensNow: Boolean get() = expansion is SnippetExpansion.Ready && !clipboardIsEmpty

    private fun expand(values: Map<String, String>, selection: String): SnippetExpansion {
        var used = 0
        val context = TemplateEngine.Context({ offset -> capture.clipboard.getOrElse(offset) { "" }.also { if (it.isBlank()) clipboardIsEmpty = true; if (offset == 0 && capture.clipboardIsSensitive()) isSensitive = true } }, selection, capture.now, capture.locale, {
            if (used == uuids.size) uuids += UUID.randomUUID().toString()
            uuids[used++]
        }, capture.timePattern, capture.dateTimePattern)
        return try {
            val result = if (link) TemplateEngine.expand(item.body, context, values, encode = true)
                else TemplateEngine.expand(item, library, context, values)
            when {
                result.missing.isNotEmpty() || (link && result.readsSelection && selection.isEmpty()) -> SnippetExpansion.Incomplete(result)
                link -> checked(result)
                else -> SnippetExpansion.Ready(result)
            }
        } catch (e: TemplateEngine.TooLarge) { SnippetExpansion.Failed(when { !link -> e.message!!; e is TemplateEngine.TooManyFields -> CustomSpec.TOO_MANY_FIELDS; else -> LinkTarget.TOO_LONG }) }
    }
    private fun checked(result: TemplateEngine.Result): SnippetExpansion = try {
        require(result.text.length <= LinkTarget.MAX_LENGTH) { LinkTarget.TOO_LONG }
        LinkTarget.parse(result.text)
        SnippetExpansion.Ready(result)
    } catch (e: IllegalArgumentException) { SnippetExpansion.Failed(e.message!!, result) }

    companion object {
        /** [clipboard] is for [SnippetWatch], which has no window in front to read it with. */
        fun capture(context: Context, clips: List<SavedItem>, clipboard: (() -> ClipData?)? = null): Capture {
            val locale = Languages.device.first()
            // The clipboard is read later, and the session must not keep the activity alive until then.
            val application = context.applicationContext
            val hours = if (DateFormat.is24HourFormat(context)) "Hm" else "hma"
            var sensitive = false
            return Capture(ZonedDateTime.now(), locale, DateFormat.getBestDateTimePattern(locale, hours),
                DateFormat.getBestDateTimePattern(locale, "yMMMd$hours"), { sensitive }) {
                // Android keeps no clipboard history, so older offsets read explicitly saved clips.
                // coerceToText would open a copied URI's provider here, on the main thread.
                val clip = if (clipboard != null) clipboard() else application.getSystemService(ClipboardManager::class.java).primaryClip
                sensitive = clip?.isSensitive == true
                val current = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.let { it.text ?: it.uri }?.toString().orEmpty()
                listOf(current) + clips.map { it.body }.filter { it != current }
            }
        }
    }
}

private val placeholders = listOf(
    Placeholder("Clipboard text", R.string.custom_clipboard_text, "{clipboard}"), Placeholder("Argument", R.string.custom_argument, "{argument name=\"Name\"}"),
    Placeholder("Argument with choices", R.string.custom_argument_with_choices, "{argument name=\"Tone\" options=\"friendly, formal\"}"),
    Placeholder("Selected text", R.string.selected_text, "{selection}"), Placeholder("Date", R.string.date, "{date}"), Placeholder("Time", R.string.custom_time, "{time}"),
    Placeholder("Date and time", R.string.custom_date_and_time, "{datetime}"), Placeholder("Weekday", R.string.custom_weekday, "{day}"),
    Placeholder("Custom date", R.string.custom_custom_date, "{date format=\"yyyy-MM-dd\" offset=\"+1d\"}"), Placeholder("UUID", R.string.custom_uuid, "{uuid}"),
    Placeholder("Another snippet", R.string.custom_another_snippet, "{snippet:Name}"), Placeholder("Cursor position", R.string.custom_cursor_position, "{cursor}")
)
private val snippetOnly = setOf("{snippet:Name}", "{cursor}")

/** The editor's text with its caret, shared by the field and the footer's Insert menu. */
internal class SnippetText(body: String) {
    var value by mutableStateOf(TextFieldValue(body, TextRange(body.length)))
    fun insert(token: String) {
        val at = value.selection
        value = TextFieldValue(value.text.replaceRange(at.min, at.max, token), TextRange(at.min + token.length))
    }
}

@Composable
internal fun SnippetBodyField(state: SnippetText, change: (String) -> Unit) {
    OutlinedTextField(state.value, { val edited = it.text != state.value.text; state.value = it; if (edited) change(it.text) }, label = { Text(tr(R.string.text)) },
        placeholder = { Text(tr(R.string.custom_hi_argument_name_name), fontSize = 13.sp) },
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().heightIn(min = 130.dp, max = 240.dp).testTag("editor-body"),
        textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp), shape = RoundedCornerShape(10.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
}

/** Lives in the footer so it stays in reach while the keyboard covers the rest of the form. */
@Composable
internal fun SnippetInsertButton(state: SnippetText, link: Boolean, change: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val modifier = Modifier.paletteFocusBookmark().testTag("snippet-insert")
    Box {
        if (LocalPaletteWide.current && LocalDensity.current.fontScale <= 1.3f)
            TextButton(onClick = { menu = true }, modifier = modifier.heightIn(min = 48.dp)) { Text(tr(R.string.custom_insert_placeholder_2)) }
        else IconButton(onClick = { menu = true }, modifier = modifier.size(48.dp).semantics { contentDescription = tr(R.string.custom_insert_placeholder) }) { Glyph("snippet", PaletteTheme.ink, 22) }
        PaletteChoiceMenu(menu, { menu = false }, placeholders.filterNot { link && it.token in snippetOnly }.map { placeholder ->
            PaletteChoice("placeholder-${placeholder.id}", placeholder.label) { state.insert(placeholder.token); change(state.value.text); menu = false }
        }, title = tr(R.string.custom_insert_placeholder))
    }
}

private const val PREVIEW_LIMIT = 4000

@Composable
internal fun SnippetFill(session: SnippetSession, current: () -> Boolean, open: (String) -> Unit, close: () -> Unit) {
    val expansion = session.expansion
    val ready = expansion as? SnippetExpansion.Ready
    val palette = LocalActivity.current as? MainActivity
    // Turning the service off while this is open leaves an ordinary copy.
    val paste = session.paste && palette != null && PasteIntoApp.active(palette)
    val view = LocalView.current
    fun submit(paste: Boolean) {
        // A press can still arrive after another quicklink, shared text or another app has replaced this screen.
        if (!current() || !view.hasWindowFocus()) return
        val text = (session.expansion as? SnippetExpansion.Ready)?.text ?: return
        if (session.link) open(text)
        else if (!paste) { palette?.copyText(text, session.isSensitive); close() }
        else { palette?.pasteText(text, session.isSensitive); if (palette?.isFinishing != true) close() }
    }
    val summary = when {
        expansion is SnippetExpansion.Failed -> if (session.link) tr(R.string.custom_this_quicklink_cant_open_yet) else if (paste) tr(R.string.custom_this_snippet_cant_be_pasted_yet) else tr(R.string.custom_this_snippet_cant_be_copied_yet)
        session.link -> if (session.arguments.isEmpty() && !session.readsSelection) tr(R.string.custom_check_the_link_before_it_opens) else tr(R.string.custom_fill_in_the_parts_that_change_then_open)
        session.arguments.isNotEmpty() || session.readsSelection -> if (paste) tr(R.string.custom_fill_in_the_parts_that_change_then_paste) else tr(R.string.custom_fill_in_the_parts_that_change_then_copy)
        else -> if (paste) tr(R.string.custom_this_is_the_text_that_will_be_pasted) else tr(R.string.custom_this_is_the_text_that_will_be_copied)
    }
    Shell(session.item.title, summary, close,
        Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed) { submit(paste); true } else false
        }, footer = {
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-cancel")) { Text(tr(R.string.cancel), color = PaletteTheme.secondary) }
                if (paste) {
                    TextButton(onClick = { submit(false) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-copy")) { Text(tr(R.string.copy)) }
                    Button(onClick = { submit(true) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-paste")) { Text(tr(R.string.custom_paste_snippet)) }
                } else Button(onClick = { submit(false) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-copy")) { Text(if (session.link) tr(R.string.custom_open_quicklink) else tr(R.string.custom_copy_snippet)) }
            }
        }) {
        val focus = remember { FocusRequester() }
        var fieldReady by remember { mutableStateOf(false) }
        LaunchedEffect(fieldReady) { if (fieldReady) focus.requestFocus() }
        // Chosen once: filling it in must not move the focus.
        val firstField = remember(session) {
            val fields = session.arguments.filter { it.options.isEmpty() }
            if (session.readsSelection) null else fields.firstOrNull { it.required && session.values[it.name].isNullOrEmpty() }
                ?: fields.firstOrNull { it.required || session.link }
        }
        fun Modifier.initial(first: Boolean) = if (first) focusRequester(focus).onGloballyPositioned { fieldReady = true } else this
        if (session.readsSelection) {
            OutlinedTextField(session.selection, { session.selection = it }, label = { Text(tr(R.string.selected_text), fontSize = 12.sp) },
                supportingText = { Text(tr(R.string.custom_android_doesnt_share_another_apps_selection)) },
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp), maxLines = 5, keyboardOptions = KeyboardOptions(autoCorrectEnabled = !session.link),
                modifier = Modifier.paletteFocusBookmark().initial(true).fillMaxWidth().testTag("snippet-selection"))
            Spacer(Modifier.height(12.dp))
        }
        session.arguments.forEach { argument ->
            if (argument.options.isNotEmpty()) {
                Text(argumentLabel(argument.name), fontSize = 12.sp, color = PaletteTheme.secondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
                    val options = (listOfNotNull(argument.default) + argument.options).distinct()
                    options.forEach { option ->
                        FilterChip(selected = (session.values[argument.name] ?: argument.default) == option, onClick = { session.choose(argument.name, option) },
                            label = { Text(option.ifEmpty { tr(R.string.none) }) }, colors = FilterChipDefaults.filterChipColors(labelColor = PaletteTheme.secondary,
                                selectedContainerColor = PaletteTheme.selection, selectedLabelColor = PaletteTheme.ink), modifier = Modifier.heightIn(min = 48.dp).semantics { role = Role.RadioButton }.testTag("snippet-option-${argument.name}-$option"))
                    }
                }
            } else OutlinedTextField(session.values[argument.name].orEmpty(), { session.set(argument.name, it) },
                label = { Text(if (session.link) quicklinkFieldLabel(session.item.body, argument.name) else argumentLabel(argument.name), fontSize = 12.sp) }, singleLine = true,
                supportingText = (if (argument.required) tr(R.string.custom_required) else argument.default?.takeIf(String::isNotEmpty)?.let { tr(R.string.custom_leave_empty_to_use, it) })
                    ?.let { { Text(it, maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = !session.link, imeAction = if (argument == session.arguments.last()) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onDone = { submit(paste) }),
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
                modifier = Modifier.paletteFocusBookmark().initial(argument == firstField).fillMaxWidth().testTag("snippet-argument-${argument.name}"))
            Spacer(Modifier.height(12.dp))
        }
        if (expansion is SnippetExpansion.Failed) {
            Text(expansion.message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.testTag("snippet-error").semantics { liveRegion = LiveRegionMode.Polite })
            if (session.clipboardIsEmpty) Text(tr(R.string.custom_there_is_no_clipboard_text_to_fill_in_right), fontSize = 11.sp, lineHeight = 17.sp,
                color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp).testTag("snippet-error-clipboard"))
            return@Shell
        }
        val result = ready?.result ?: (expansion as SnippetExpansion.Incomplete).result
        Text(tr(R.string.preview), fontSize = 12.sp, color = PaletteTheme.secondary)
        Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            SelectionContainer { Text((if (session.link) quicklinkText(result.text) else result.text).take(PREVIEW_LIMIT), fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(12.dp).testTag("snippet-preview-text")) }
        }
        val notes = buildList {
            if (result.text.length > PREVIEW_LIMIT) add(if (session.link) tr(R.string.custom_showing_the_first_characters_the_whole_link, PREVIEW_LIMIT)
                else if (paste) tr(R.string.custom_showing_the_first_characters_the_whole_text, PREVIEW_LIMIT) else tr(R.string.custom_showing_the_first_characters_the_whole_text_2, PREVIEW_LIMIT))
            if (result.readsClipboard && session.clipboardIsEmpty) add(tr(R.string.custom_there_is_no_clipboard_text_to_fill_in_right))
            if (result.cursor != null && !session.link) add(tr(R.string.custom_cursor_position_is_left_out_android_cant))
        }
        notes.forEach { Text(it, fontSize = 11.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp)) }
    }
}
