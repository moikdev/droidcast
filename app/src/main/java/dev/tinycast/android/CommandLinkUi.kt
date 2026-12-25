@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

private const val SHOWN = 2_000
/** A page can open a link just as you tap, so the question ignores its first moment on screen. */
private const val SETTLE_MS = 700L

/** Handles arriving links. Returns true while a question replaces the rest of the palette. */
@Composable
internal fun commandLinkHost(store: PaletteStore, run: (Command) -> Unit, dismiss: () -> Unit): Boolean {
    val links = store.commandLinks
    val focused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(links.request, store.loading, store.backupBusy, focused) {
        if (!store.loading && !store.backupBusy && focused) links.resolve(store, run)
    }
    val question = links.question ?: return false
    key(question) {
        LinkQuestion(question, focused, CommandLinks.hasForm(store), { links.approve(store, run, question, it) }) {
            links.clear()
            // Back to whatever sent the link, unless a form is waiting underneath.
            if (store.dialog == null) dismiss()
        }
    }
    return true
}

@Composable
private fun LinkQuestion(question: CommandLinks.Question, focused: Boolean, unsavedForm: Boolean, approve: (Boolean) -> Unit, cancel: () -> Unit) {
    val decision = question.decision
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(focused, question.ignored) { ready = false; if (focused) { delay(SETTLE_MS); ready = true } }
    val root = LocalView.current.rootView
    DisposableEffect(root) {
        // Another app must not be able to draw over this question and borrow the tap.
        root.filterTouchesWhenObscured = true
        onDispose { root.filterTouchesWhenObscured = false }
    }
    val focus = remember { FocusRequester() }
    Shell(tr(R.string.launcher_open_from_a_link), tr(R.string.launcher_another_app_or_a_web_page_asked_for_this), cancel, backLabel = tr(R.string.cancel), footer = {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = cancel, modifier = Modifier.focusRequester(focus).heightIn(min = 48.dp).testTag("link-cancel")) { Text(tr(R.string.cancel)) }
            if (decision.mayAlwaysAllow) TextButton(onClick = { approve(true) }, enabled = ready,
                modifier = Modifier.heightIn(min = 48.dp).testTag("link-always")) { Text(tr(R.string.always_allow)) }
            Button(onClick = { approve(false) }, enabled = ready, modifier = Modifier.heightIn(min = 48.dp).testTag("link-once")) {
                Text(if (question.link.hasInput) tr(R.string.continue_text) else tr(R.string.launcher_open_once))
            }
        }
    }) {
        // A stray Enter must cancel, so Cancel takes the keyboard focus.
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        LinkCard {
            Text(question.command?.let { CommandLinkPolicy.visible(it.title) } ?: tr(R.string.launcher_search_droidcast), fontSize = 16.sp, lineHeight = 22.sp,
                fontWeight = FontWeight.Medium, modifier = Modifier.testTag("link-title"))
            question.command?.let { command ->
                Text(CommandLinkPolicy.visible(command.linkDetail(question.custom?.details()?.map { it.label to it.value }, fills = question.link.hasInput), lines = command.kind in setOf(Kind.SNIPPET, Kind.CUSTOM)), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 4.dp).testTag("link-detail"))
            }
        }
        // Before the notes, so large text sizes don't push what the link brought out of sight.
        decision.values.forEach { (name, value) ->
            Text(if (question.command == null || question.command.kind == Kind.COMMAND) tr(R.string.text) else CommandLinkPolicy.visible(name), color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            LinkCard {
                Text(CommandLinkPolicy.visible(value.take(SHOWN), lines = true).ifEmpty { tr(R.string.empty) }, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("link-value-$name"))
            }
            if (value.length > SHOWN) Text(tr(R.string.launcher_showing_the_first_of_characters, SHOWN, value.length), color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        val notes = when {
            question.link.hasInput && question.command?.id == "new-note" -> listOf(tr(R.string.launcher_this_text_goes_into_a_new_note_which_saves))
            question.link.hasInput -> listOf(tr(R.string.launcher_droidcast_only_fills_this_text_in_you_decide))
            decision.mayAlwaysAllow -> listOf(tr(R.string.launcher_always_allow_lets_any_app_or_web_page_open))
            else -> listOf(tr(R.string.launcher_droidcast_asks_every_time_for_this_command))
        } + listOfNotNull(tr(R.string.launcher_this_closes_the_form_you_have_open_anything).takeIf { unsavedForm })
        val note = Modifier.padding(top = 12.dp)
        notes.forEach { Text(it, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp, modifier = note) }
        // Only this one arrives while the question is open.
        if (question.ignored > 0) Text(tr(R.string.launcher_another_link_was_ignored_while_this_was_open), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
            modifier = note.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun LinkCard(content: @Composable ColumnScope.() -> Unit) = Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator),
    shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.clipToBounds().padding(12.dp), content = content) }

/** Names what will really open, since a title can say anything. */
internal fun Command.linkDetail(details: List<Pair<String, String>>?, fills: Boolean = false) = when (kind) {
    Kind.APP -> "${kind.single} · ${payload.substringBefore('/')}"
    Kind.LINK -> "${kind.single} · ${start(payload)}"
    // With text from the link its fields open, and nothing is copied yet.
    Kind.SNIPPET -> "${kind.single} · " + (if (fills) tr(R.string.launcher_fills_in_this_text) else tr(R.string.launcher_copies_this_text_to_your_clipboard)) + "\n${start(payload)}"
    Kind.EXTENSION -> "${kind.single} · $subtitle"
    Kind.CUSTOM -> listOfNotNull(kind.single + if (payload == CustomCommands.OFF) " · " + tr(R.string.launcher_off_so_it_opens_for_review) else "",
        details?.joinToString("\n") { (label, value) -> "${oneRow(label)}: ${oneRow(start(value))}" }).joinToString("\n")
    else -> kind.single
}

/** So a line break inside a value cannot pass for another row of the question. */
private fun oneRow(text: String) = text.replace("\r\n", "\n").replace("\n", " ↵ ")

private fun start(text: String) = if (text.length > SHOWN) text.take(SHOWN) + "…" else text

@Composable
internal fun commandLinkActions(store: PaletteStore, command: Command, copy: (String) -> Unit): List<Pair<String, () -> Unit>> {
    val context = LocalContext.current
    val url = remember(command.id) { CommandLink.url(command.id) } ?: return emptyList()
    val pins = remember(context) { PinnedCommands.supported(context) }
    return buildList {
        add(tr(R.string.launcher_copy_link) to { copy(url) })
        if (pins) add(tr(R.string.launcher_add_to_home_screen) to {
            if (!PinnedCommands.request(context, command)) store.message = tr(R.string.launcher_your_home_screen_app_didnt_add_the_shortcut)
        })
    }
}

/** The rows of Settings → General → Links. */
@Composable
internal fun AllowedLinks(store: PaletteStore) {
    val links = store.commandLinks
    Text(if (links.allowed.isEmpty()) tr(R.string.launcher_none_yet_links_from_other_apps_and_web_pages)
        else tr(R.string.launcher_any_app_or_web_page_can_open_these_commands), color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp,
        modifier = Modifier.testTag("settings-links-summary"))
    links.allowed.forEach { (id, fingerprint) -> key(id) {
        val command = store.command(id)
        val title = command?.let { CommandLinkPolicy.visible(it.title) } ?: if (store.loading) tr(R.string.loading) else tr(R.string.launcher_unavailable_command)
        HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                Text(CommandLink.url(id) ?: id, color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
                if (command != null && links.fingerprint(store, command) != fingerprint)
                    Text(tr(R.string.launcher_changed_since_you_allowed_it_so_links_ask), color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
            }
            TextButton(onClick = { links.remove(id) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = tr(R.string.launcher_stop_always_allowing, title) }
                .testTag("settings-link-remove-$id")) { Text(tr(R.string.remove), fontSize = 12.sp) }
        }
    } }
}
