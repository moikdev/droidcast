package dev.tinycast.android

import android.app.Application
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal val DICTIONARY_CREDIT get() = tr(R.string.mcp_open_english_wordnet_2026_cc_by_4_0_based_on)

/** The word in "define word", or in "d word" once the command has the alias d. Never touches the dictionary. */
internal fun wordToDefine(query: String, alias: String): String? {
    val text = query.trim()
    val command = text.substringBefore(' ')
    if (!command.equals("define", true) && (alias.isBlank() || !command.equals(alias, true))) return null
    return text.substringAfter(' ', "").trim().ifEmpty { null }
}

/** The command's own name, also the English one, finds the command. It asks for no definition of "word". */
internal fun wordToDefine(query: String, define: Command): String? =
    wordToDefine(query, define.alias)?.takeUnless { query.trim().equals(define.title, true) || query.trim().equals(define.englishName, true) }

/** What the screen lists. Senses and suggestions can be selected; headings cannot. */
internal sealed interface DictionaryRow {
    data class Word(val entry: DictionaryEntry) : DictionaryRow
    data class Part(val part: WordPart) : DictionaryRow
    data class Sense(val word: String, val number: Int, val sense: DictionarySense) : DictionaryRow
    data class Suggestion(val word: String) : DictionaryRow
}

internal fun DictionaryResult.rows(): List<DictionaryRow> = when (this) {
    is DictionaryResult.Missing -> suggestions.map(DictionaryRow::Suggestion)
    is DictionaryResult.Found -> entries.flatMap { entry ->
        listOf(DictionaryRow.Word(entry)) + entry.parts.flatMap { (part, senses) ->
            listOf(DictionaryRow.Part(part)) + senses.mapIndexed { index, sense -> DictionaryRow.Sense(entry.word, index + 1, sense) }
        }
    }
}

/** The whole entry as plain text, one line per block. */
internal fun DictionaryResult.Found.text(): String = rows().joinToString("\n") { row ->
    when (row) {
        is DictionaryRow.Word -> row.entry.word
        is DictionaryRow.Part -> row.part.label
        is DictionaryRow.Sense -> (listOf("${row.number}. ${row.sense.definition}") + row.sense.examples.map { "   “$it”" } +
            listOfNotNull(row.sense.synonyms.takeIf { it.isNotEmpty() }?.let { "   " + tr(R.string.mcp_similar, it.joinToString()) })).joinToString("\n")
        is DictionaryRow.Suggestion -> row.word
    }
}

/** One open dictionary. Held by the store so the word, selection and way back survive rotation. */
internal class DictionarySession(application: Application, private val scope: CoroutineScope) {
    internal var source: () -> DictionaryFile = { DictionaryFile.get(application) }
    var term by mutableStateOf(""); private set
    /** The last page that resolved. It stays up while the next word is looked up. */
    var result by mutableStateOf<DictionaryResult?>(null); private set
    var failed by mutableStateOf(false); private set
    var selected by mutableIntStateOf(0)
    var opening by mutableIntStateOf(0); private set
    private val trail = mutableStateListOf<String>()
    private var job: Job? = null

    val rows: List<DictionaryRow> by derivedStateOf { result?.rows().orEmpty() }
    val choices: List<DictionaryRow> by derivedStateOf { rows.filter { it is DictionaryRow.Sense || it is DictionaryRow.Suggestion } }
    val choice: DictionaryRow? get() = choices.getOrNull(selected)
    val canGoBack get() = trail.isNotEmpty()
    /** False while the page still shows an earlier word than the one in the search field. */
    val current get() = result?.term == term.trim()

    fun open(word: String) { trail.clear(); result = null; opening++; look(word) }
    fun type(text: String) { trail.clear(); look(text, 120) }
    fun follow(word: String) { trail += term; look(word) }
    fun back() { trail.removeLastOrNull()?.let { look(it) } }
    fun move(by: Int) { selected = (selected + by).coerceIn(0, choices.lastIndex.coerceAtLeast(0)) }

    private fun look(word: String, wait: Long = 0) {
        term = word
        job?.cancel()
        if (word.isBlank()) { result = null; failed = false; return }
        job = scope.launch {
            delay(wait)
            val found = try { withContext(Dispatchers.IO) { source().lookup(word) { ensureActive() } } } catch (_: IOException) { null }
            selected = 0; failed = found == null; result = found
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DictionaryScreen(session: DictionarySession, run: (Command) -> Unit, copy: (String) -> Unit, close: () -> Unit) {
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val menus = LocalPaletteMenus.current
    val view = LocalView.current
    val windowFocused = LocalWindowInfo.current.isWindowFocused
    var field by remember { mutableStateOf(TextFieldValue(session.term, TextRange(session.term.length))) }
    // Following a word replaces the text; typing keeps its own caret and composition.
    val shown = if (field.text == session.term) field else TextFieldValue(session.term, TextRange(session.term.length))
    SideEffect { if (field != shown) field = shown }
    var actions by remember { mutableStateOf(false) }
    var searching by remember { mutableStateOf(false) }
    // Only a tap, or opening without a word, asks for the keyboard. Otherwise the definition needs the room.
    var keyboardRequested by remember(session.opening) { mutableStateOf(false) }
    val touches = remember { MutableInteractionSource() }
    LaunchedEffect(touches) { touches.interactions.collect { if (it is PressInteraction.Press) keyboardRequested = true } }
    val list = remember(session.result) { LazyListState() }
    fun type(value: TextFieldValue) { field = value; if (value.text != session.term) session.type(value.text) }
    fun follow(word: String) { keyboardRequested = false; session.follow(word) }
    // The field asks for the keyboard again when Actions closes, so a keyboard closed with Back stays closed.
    fun openActions() { keyboardRequested = keyboardRequested && view.showsKeyboard(); actions = true }
    fun activate() {
        when (val choice = session.choice) {
            is DictionaryRow.Sense -> copy(choice.sense.definition)
            is DictionaryRow.Suggestion -> follow(choice.word)
            else -> Unit
        }
    }
    fun copyEntry() { (session.result as? DictionaryResult.Found)?.let { copy(it.text()) } }
    fun searchWeb() = run(Command("web", tr(R.string.commands_search_the_web), session.term, payload = "https://www.google.com/search?q=${android.net.Uri.encode("define ${session.term}")}"))
    fun back() { if (session.canGoBack) session.back() else close() }
    fun key(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN || menus.current != null || event.isAltPressed || event.isShiftPressed) return false
        val ctrl = event.isCtrlPressed xor event.isMetaPressed
        if (!ctrl && (event.isCtrlPressed || event.isMetaPressed)) return false
        val enter = event.keyCode == KeyEvent.KEYCODE_ENTER || event.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
        when {
            // On Back, Clear or another button, Enter belongs to that button.
            enter && !ctrl && !searching -> return false
            // Right after typing, the page is still the previous word's.
            enter -> if (!field.isConverting(view) && event.repeatCount == 0 && session.current) { if (ctrl) copyEntry() else activate() }
            ctrl && event.keyCode == KeyEvent.KEYCODE_K -> if (session.choice != null) openActions()
            ctrl && event.keyCode == KeyEvent.KEYCODE_L -> { focus.requestFocus(); field = field.copy(selection = TextRange(0, field.text.length)) }
            ctrl -> return false
            event.keyCode == KeyEvent.KEYCODE_ESCAPE -> back()
            event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> session.move(1)
            event.keyCode == KeyEvent.KEYCODE_DPAD_UP -> session.move(-1)
            else -> return false
        }
        return true
    }

    PaletteFrame(close, Modifier.onPreviewKeyEvent { key(it.nativeKeyEvent) }, tag = "dictionary") {
        BackHandler(session.canGoBack) { session.back() }
        val wide = LocalPaletteWide.current
        val imeVisible = WindowInsets.isImeVisible
        LaunchedEffect(session.opening) {
            if (!wide && session.term.isBlank()) keyboardRequested = true
            focus.requestFocus()
        }
        LaunchedEffect(imeVisible, keyboardRequested, menus.current == null, windowFocused) {
            // The palette's own keyboard can still be opening, which undoes a single request. Hiding it ends this effect.
            if (imeVisible && !keyboardRequested && menus.current == null && windowFocused) repeat(20) {
                withFrameNanos { }
                keyboard?.hide()
                ViewCompat.getWindowInsetsController(view)?.hide(WindowInsetsCompat.Type.ime())
                delay(100)
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = ::back, modifier = Modifier.size(48.dp).semantics { contentDescription = if (session.canGoBack) tr(R.string.mcp_back_to_the_previous_word) else tr(R.string.back_to_commands) }.testTag("dictionary-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Spacer(Modifier.width(2.dp))
            BasicTextField(shown, ::type, singleLine = true, interactionSource = touches,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).paletteFocusBookmark(focus).onFocusChanged { searching = it.isFocused }
                    .onSearchFieldClick { if (menus.current == null) { keyboardRequested = true; focus.requestFocus(); keyboard?.show() } }.testTag("dictionary-search"),
                textStyle = TextStyle(color = PaletteTheme.ink, fontSize = 20.sp, lineHeight = 26.sp), cursorBrush = SolidColor(PaletteTheme.accent),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search, showKeyboardOnFocus = keyboardRequested || (!wide && session.term.isBlank())),
                // The touch keyboard's Search key shows the page instead of copying something the reader has not seen.
                keyboardActions = KeyboardActions(onSearch = { if (session.choice is DictionaryRow.Suggestion && session.current) activate(); keyboardRequested = false }),
                decorationBox = { inner -> Box(Modifier.fillMaxWidth().heightIn(min = 48.dp), contentAlignment = Alignment.CenterStart) {
                    if (session.term.isEmpty()) Text(tr(R.string.mcp_define_a_word), color = PaletteTheme.secondary, fontSize = 20.sp, lineHeight = 26.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                } })
            val owner = Triple(session, session.opening, windowFocused)
            SearchClearButton(session.term.isNotEmpty(), owner, "dictionary-clear", current = { view.hasWindowFocus() && menus.current == null }) { type(TextFieldValue("")) }
            if (wide) SearchKeyboardButton(imeVisible, owner, "dictionary-keyboard", focus, searching,
                current = { menus.current == null }, requested = { keyboardRequested = it })
        }
        HorizontalDivider(color = PaletteTheme.separator)
        val result = session.result
        val rows = session.rows
        when {
            session.term.isBlank() -> DictionaryNotice(tr(R.string.mcp_type_a_word_to_see_its_definition), tr(R.string.mcp_works_offline, DICTIONARY_CREDIT))
            session.failed -> DictionaryNotice(tr(R.string.mcp_the_dictionary_cant_be_read), tr(R.string.mcp_reinstalling_droidcast_usually_fixes_this), ::searchWeb)
            result == null -> DictionaryNotice(tr(R.string.mcp_looking_up, session.term), "")
            rows.isEmpty() -> DictionaryNotice(tr(R.string.mcp_no_definition_found), tr(R.string.mcp_check_the_spelling_or_search_the_web_for, result.term), ::searchWeb)
            else -> {
                val current = rows.indexOfFirst { it === session.choice }
                // The suggestions have a line of their own above them.
                val lead = if (result is DictionaryResult.Missing) 1 else 0
                LaunchedEffect(list, current) {
                    val target = if (session.selected == 0) 0 else current + lead
                    list.reveal(target)
                    // An opening keyboard shortens the list and could cover the selection.
                    var height = list.layoutInfo.viewportSize.height
                    snapshotFlow { list.layoutInfo.viewportSize.height }.collect {
                        if (it < height) list.reveal(target)
                        height = it
                    }
                }
                LazyColumn(state = list, modifier = Modifier.fillMaxWidth().weight(1f).testTag("dictionary-list"), contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)) {
                    if (result is DictionaryResult.Missing) item {
                        Text(tr(R.string.mcp_no_definition_for_close_matches, result.term), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }.testTag("dictionary-suggestions"))
                    }
                    itemsIndexed(rows) { index, row ->
                        fun select() { session.selected = session.choices.indexOfFirst { it === row } }
                        when (row) {
                            is DictionaryRow.Word -> WordHeading(row.entry, first = index == 0)
                            is DictionaryRow.Part -> Text(row.part.label, color = PaletteTheme.accent, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                                modifier = Modifier.padding(start = 10.dp, end = 10.dp, top = 8.dp, bottom = 2.dp).semantics { heading() })
                            is DictionaryRow.Sense -> SenseRow(row, index == current, ::select) { select(); openActions() }
                            is DictionaryRow.Suggestion -> ChoiceRow(index == current, { follow(row.word) }, { select(); openActions() }, "dictionary-suggestion-${row.word}") {
                                Text(row.word, fontSize = 15.sp, lineHeight = 22.sp)
                            }
                        }
                    }
                    item {
                        Text("$DICTIONARY_CREDIT.", color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 17.sp, modifier = Modifier.padding(horizontal = 10.dp, vertical = 14.dp).testTag("dictionary-credit"))
                    }
                }
            }
        }
        val choice = session.choice
        if (choice != null) PaletteFooter {
            Box {
                val sense = (choice as? DictionaryRow.Sense)?.sense
                PaletteActionCapsule(if (sense != null) tr(R.string.mcp_copy_definition_button) else tr(R.string.mcp_look_up), ::activate, ::openActions, "dictionary-primary", "dictionary-actions", compact = !wide)
                PaletteChoiceMenu(actions, { actions = false }, buildList {
                    if (choice is DictionaryRow.Sense) {
                        add(PaletteChoice("dictionary-copy", tr(R.string.mcp_copy_definition), shortcut = listOf("↵"), icon = "clipboard") { copy(choice.sense.definition) })
                        add(PaletteChoice("dictionary-copy-entry", tr(R.string.mcp_copy_whole_entry), shortcut = listOf("Ctrl", "↵"), icon = "clipboard", chord = KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.CTRL)) { copyEntry() })
                        add(PaletteChoice("dictionary-copy-word", tr(R.string.mcp_copy_word), icon = "clipboard") { copy(choice.word) })
                        if (choice.sense.synonyms.isNotEmpty()) add(PaletteChoice("dictionary-copy-similar", tr(R.string.mcp_copy_similar_words), icon = "clipboard") { copy(choice.sense.synonyms.joinToString()) })
                        choice.sense.synonyms.forEachIndexed { index, word -> add(PaletteChoice("dictionary-follow-$word", tr(R.string.mcp_look_up_2, word), icon = "book", separator = index == 0) { follow(word) }) }
                    } else if (choice is DictionaryRow.Suggestion) add(PaletteChoice("dictionary-follow", tr(R.string.mcp_look_up_2, choice.word), shortcut = listOf("↵"), icon = "book") { follow(choice.word) })
                    add(PaletteChoice("dictionary-web", tr(R.string.commands_search_the_web), icon = "search", separator = true) { searchWeb() })
                }, title = (choice as? DictionaryRow.Sense)?.word ?: session.term, returnFocus = focus, searchable = true)
            }
        }
    }
}

/** Scroll no further than it takes to show the whole row. */
private suspend fun LazyListState.reveal(index: Int) {
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return scrollToItem(index)
    val below = row.offset + row.size - layoutInfo.viewportEndOffset
    val above = row.offset
    if (above < 0) scrollBy(above.toFloat()) else if (below > 0) scrollBy(minOf(below, above).toFloat())
}

@Composable
private fun ColumnScope.DictionaryNotice(title: String, detail: String, searchWeb: (() -> Unit)? = null) {
    Column(Modifier.weight(1f).fillMaxWidth().verticalScroll(rememberScrollState()).padding(24.dp).testTag("dictionary-notice"),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = 15.sp, lineHeight = 22.sp, textAlign = TextAlign.Center, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (detail.isNotEmpty()) Text(detail, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp))
        if (searchWeb != null) TextButton(onClick = searchWeb, modifier = Modifier.padding(top = 8.dp).heightIn(min = 48.dp).testTag("dictionary-web")) { Text(tr(R.string.commands_search_the_web)) }
    }
}

@Composable
private fun WordHeading(entry: DictionaryEntry, first: Boolean) {
    Column(Modifier.padding(start = 10.dp, end = 10.dp, top = if (first) 6.dp else 22.dp).semantics(mergeDescendants = true) { heading() }) {
        Text(entry.word, fontSize = 24.sp, lineHeight = 31.sp, fontWeight = FontWeight.SemiBold)
        if (entry.inflection != null) Text(tr(R.string.mcp_is_a_form_of, entry.inflection, entry.word), color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp)
    }
}

@Composable
private fun SenseRow(row: DictionaryRow.Sense, active: Boolean, select: () -> Unit, actions: () -> Unit) =
    ChoiceRow(active, select, actions, "dictionary-sense") {
        Row {
            Text("${row.number}", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 22.sp, modifier = Modifier.widthIn(min = 26.dp).padding(end = 8.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(row.sense.definition, fontSize = 15.sp, lineHeight = 22.sp)
                row.sense.examples.forEach { Text("“$it”", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp, fontStyle = FontStyle.Italic) }
                if (row.sense.synonyms.isNotEmpty()) Text(tr(R.string.mcp_similar, row.sense.synonyms.joinToString()), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp)
            }
        }
    }

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun ChoiceRow(active: Boolean, click: () -> Unit, actions: () -> Unit, tag: String, content: @Composable RowScope.() -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(PaletteTheme.rowRadius))
        .background(if (active) PaletteTheme.selection else Color.Transparent)
        .combinedClickable(onClick = click, onLongClick = actions, onLongClickLabel = tr(R.string.open_actions), role = Role.Button)
        .semantics { selected = active }.testTag(tag).padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically, content = content)
}
