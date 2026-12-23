@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.content.ClipboardManager
import android.content.Context
import android.text.format.DateFormat
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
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
        require(item.title.isNotBlank()) { "Give it a name first" }
        require(item.title.length <= MAX_TITLE) { "Use a name of up to $MAX_TITLE characters" }
        require(item.body.isNotBlank()) { "Add the text you want to reuse" }
        require(item.body.length <= MAX_BODY) { "This snippet is too long. Use up to $MAX_BODY characters." }
        require(item.alias.length <= MAX_KEYWORD && item.alias.none(Char::isWhitespace)) {
            "Keywords are one word of up to $MAX_KEYWORD characters"
        }
    }
}

internal sealed interface SnippetExpansion {
    class Ready(val result: TemplateEngine.Result) : SnippetExpansion { val text get() = result.text }
    class Incomplete(val result: TemplateEngine.Result) : SnippetExpansion
    class Failed(val message: String) : SnippetExpansion
}

/**
 * One use of a snippet. The clock, clipboard, UUIDs and library are captured when it opens,
 * so the preview, later edits to the fields and the copied text always agree.
 */
internal class SnippetSession(val item: SavedItem, private val library: List<SavedItem>, private val capture: Capture, val paste: Boolean = false) {
    class Capture(val now: ZonedDateTime, val locale: Locale, val timePattern: String?, val dateTimePattern: String?, clipboard: () -> List<String>) {
        val clipboard by lazy(LazyThreadSafetyMode.NONE, clipboard)
    }

    val values = mutableStateMapOf<String, String>()
    var selection by mutableStateOf("")
    private val uuids = ArrayList<String>()

    val expansion: SnippetExpansion by derivedStateOf { expand(values.toMap(), selection) }
    val arguments: List<TemplateEngine.Argument>
    val readsSelection: Boolean
    /** Something this snippet needs before it can be copied without asking. */
    val asksForInput: Boolean

    init {
        val first = when (val opened = expand(emptyMap(), "")) {
            is SnippetExpansion.Ready -> opened.result
            is SnippetExpansion.Incomplete -> opened.result
            is SnippetExpansion.Failed -> null
        }
        arguments = first?.arguments.orEmpty()
        readsSelection = first?.readsSelection == true
        asksForInput = first == null || first.missing.isNotEmpty() || first.readsSelection
        // A required choice starts on its first option, as upstream does.
        arguments.filter { it.required && it.options.isNotEmpty() }.forEach { values[it.name] = it.default ?: it.options.first() }
    }

    fun set(name: String, value: String) { if (value.isEmpty()) values.remove(name) else values[name] = value }
    val clipboardIsEmpty: Boolean get() = capture.clipboard.firstOrNull().isNullOrEmpty()

    private fun expand(values: Map<String, String>, selection: String): SnippetExpansion {
        var used = 0
        val context = TemplateEngine.Context({ capture.clipboard.getOrElse(it) { "" } }, selection, capture.now, capture.locale, {
            if (used == uuids.size) uuids += UUID.randomUUID().toString()
            uuids[used++]
        }, capture.timePattern, capture.dateTimePattern)
        return try {
            val result = TemplateEngine.expand(item, library, context, values)
            if (result.missing.isEmpty()) SnippetExpansion.Ready(result) else SnippetExpansion.Incomplete(result)
        } catch (e: TemplateEngine.TooLarge) { SnippetExpansion.Failed(e.message!!) }
    }

    companion object {
        fun capture(context: Context, clips: List<SavedItem>): Capture {
            val locale = context.resources.configuration.locales[0]
            val hours = if (DateFormat.is24HourFormat(context)) "Hm" else "hma"
            return Capture(ZonedDateTime.now(), locale, DateFormat.getBestDateTimePattern(locale, hours),
                DateFormat.getBestDateTimePattern(locale, "yMMMd$hours")) {
                // Android keeps no clipboard history, so older offsets read explicitly saved clips.
                // coerceToText would open a copied URI's provider here, on the main thread.
                val current = context.getSystemService(ClipboardManager::class.java).primaryClip
                    ?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.let { it.text ?: it.uri }?.toString().orEmpty()
                listOf(current) + clips.map { it.body }.filter { it != current }
            }
        }
    }
}

private val placeholders = listOf(
    "Clipboard text" to "{clipboard}", "Argument" to "{argument name=\"Name\"}",
    "Argument with choices" to "{argument name=\"Tone\" options=\"friendly, formal\"}", "Selected text" to "{selection}",
    "Date" to "{date}", "Time" to "{time}", "Date and time" to "{datetime}", "Weekday" to "{day}",
    "Custom date" to "{date format=\"yyyy-MM-dd\" offset=\"+1d\"}", "UUID" to "{uuid}",
    "Another snippet" to "{snippet:Name}", "Cursor position" to "{cursor}"
)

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
    OutlinedTextField(state.value, { val edited = it.text != state.value.text; state.value = it; if (edited) change(it.text) }, label = { Text("Text") },
        placeholder = { Text("Hi {argument name=\"Name\"}, …", fontSize = 13.sp) },
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().heightIn(min = 130.dp, max = 240.dp).testTag("editor-body"),
        textStyle = TextStyle(fontSize = 14.sp, lineHeight = 22.sp), shape = RoundedCornerShape(10.dp),
        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences))
}

/** Lives in the footer so it stays in reach while the keyboard covers the rest of the form. */
@Composable
internal fun SnippetInsertButton(state: SnippetText, change: (String) -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val modifier = Modifier.paletteFocusBookmark().testTag("snippet-insert")
    Box {
        if (LocalPaletteWide.current && LocalDensity.current.fontScale <= 1.3f)
            TextButton(onClick = { menu = true }, modifier = modifier.heightIn(min = 48.dp)) { Text("Insert placeholder…") }
        else IconButton(onClick = { menu = true }, modifier = modifier.size(48.dp).semantics { contentDescription = "Insert placeholder" }) { Glyph("snippet", PaletteTheme.ink, 22) }
        PaletteChoiceMenu(menu, { menu = false }, placeholders.map { (label, token) ->
            PaletteChoice("placeholder-$label", label) { state.insert(token); change(state.value.text); menu = false }
        }, title = "Insert placeholder")
    }
}

private const val PREVIEW_LIMIT = 4000

@Composable
internal fun SnippetFill(session: SnippetSession, copy: (String) -> Unit, close: () -> Unit) {
    val expansion = session.expansion
    val ready = expansion as? SnippetExpansion.Ready
    val palette = LocalActivity.current as? MainActivity
    // Turning the service off while this is open leaves an ordinary copy.
    val paste = session.paste && palette != null && PasteIntoApp.active(palette)
    fun submit(paste: Boolean) {
        val text = (session.expansion as? SnippetExpansion.Ready)?.text ?: return
        if (paste) palette?.pasteText(text) else copy(text)
        if (palette?.isFinishing != true) close()
    }
    val summary = when {
        expansion is SnippetExpansion.Failed -> if (paste) "This snippet can't be pasted yet." else "This snippet can't be copied yet."
        session.asksForInput -> if (paste) "Fill in the parts that change, then paste." else "Fill in the parts that change, then copy."
        else -> if (paste) "This is the text that will be pasted." else "This is the text that will be copied."
    }
    Shell(session.item.title, summary, close,
        Modifier.onPreviewKeyEvent {
            if (it.type == KeyEventType.KeyDown && it.key == Key.Enter && (it.isCtrlPressed xor it.isMetaPressed) && !it.isAltPressed && !it.isShiftPressed) { submit(paste); true } else false
        }, footer = {
            Spacer(Modifier.weight(1f))
            TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-cancel")) { Text("Cancel", color = PaletteTheme.secondary) }
            Spacer(Modifier.width(8.dp))
            if (paste) {
                TextButton(onClick = { submit(false) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-copy")) { Text("Copy") }
                Spacer(Modifier.width(8.dp))
                Button(onClick = { submit(true) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-paste")) { Text("Paste snippet") }
            } else Button(onClick = { submit(false) }, enabled = ready != null, modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-copy")) { Text("Copy snippet") }
        }) {
        val focus = remember { FocusRequester() }
        var fieldReady by remember { mutableStateOf(false) }
        LaunchedEffect(fieldReady) { if (fieldReady) focus.requestFocus() }
        val firstField = if (session.readsSelection) null else session.arguments.firstOrNull { it.options.isEmpty() && it.required }
        fun Modifier.initial(first: Boolean) = if (first) focusRequester(focus).onGloballyPositioned { fieldReady = true } else this
        if (session.readsSelection) {
            OutlinedTextField(session.selection, { session.selection = it }, label = { Text("Selected text", fontSize = 12.sp) },
                supportingText = { Text("Android doesn't share another app's selection. Type or paste the text here.") },
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp), maxLines = 5,
                modifier = Modifier.paletteFocusBookmark().initial(true).fillMaxWidth().testTag("snippet-selection"))
            Spacer(Modifier.height(12.dp))
        }
        session.arguments.forEach { argument ->
            if (argument.options.isNotEmpty()) {
                Text(argument.name, fontSize = 12.sp, color = PaletteTheme.secondary)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    val options = (listOfNotNull(argument.default) + argument.options).distinct()
                    options.forEach { option ->
                        FilterChip(selected = (session.values[argument.name] ?: argument.default) == option, onClick = { session.set(argument.name, option) },
                            label = { Text(option) }, colors = FilterChipDefaults.filterChipColors(labelColor = PaletteTheme.secondary,
                                selectedContainerColor = PaletteTheme.selection, selectedLabelColor = PaletteTheme.ink), modifier = Modifier.heightIn(min = 48.dp).testTag("snippet-option-${argument.name}-$option"))
                    }
                }
            } else OutlinedTextField(session.values[argument.name].orEmpty(), { session.set(argument.name, it) },
                label = { Text(argument.name, fontSize = 12.sp) }, placeholder = { if (argument.required) Text("Required", fontSize = 13.sp) }, singleLine = true,
                // A resting field hides its placeholder, so say what an empty one will use.
                supportingText = argument.default?.takeIf { !argument.required && it.isNotEmpty() }?.let { { Text("Leave empty to use “$it”", maxLines = 2, overflow = TextOverflow.Ellipsis) } },
                keyboardOptions = KeyboardOptions(imeAction = if (argument == session.arguments.last()) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onDone = { submit(paste) }),
                shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
                modifier = Modifier.paletteFocusBookmark().initial(argument == firstField).fillMaxWidth().testTag("snippet-argument-${argument.name}"))
            Spacer(Modifier.height(12.dp))
        }
        if (expansion is SnippetExpansion.Failed) {
            Text(expansion.message, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 18.sp,
                modifier = Modifier.testTag("snippet-error").semantics { liveRegion = LiveRegionMode.Polite })
            return@Shell
        }
        val result = ready?.result ?: (expansion as SnippetExpansion.Incomplete).result
        Text("Preview", fontSize = 12.sp, color = PaletteTheme.secondary)
        Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp),
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp)) {
            SelectionContainer { Text(result.text.take(PREVIEW_LIMIT), fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.padding(12.dp).testTag("snippet-preview-text")) }
        }
        val notes = buildList {
            if (result.text.length > PREVIEW_LIMIT) add("Showing the first $PREVIEW_LIMIT characters. The whole text is ${if (paste) "pasted" else "copied"}.")
            if (result.readsClipboard && session.clipboardIsEmpty) add("The clipboard has no text right now, so that part is empty.")
            if (result.cursor != null) add("Cursor position is left out. Android can't move the cursor after you paste.")
        }
        notes.forEach { Text(it, fontSize = 11.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 8.dp)) }
    }
}
