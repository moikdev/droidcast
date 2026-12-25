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
    Shell("Open from a link?", "Another app or a web page asked for this. Continue only if you trust where the link came from.", cancel, backLabel = "Cancel", footer = {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
            TextButton(onClick = cancel, modifier = Modifier.focusRequester(focus).heightIn(min = 48.dp).testTag("link-cancel")) { Text("Cancel") }
            if (decision.mayAlwaysAllow) TextButton(onClick = { approve(true) }, enabled = ready,
                modifier = Modifier.heightIn(min = 48.dp).testTag("link-always")) { Text("Always allow") }
            Button(onClick = { approve(false) }, enabled = ready, modifier = Modifier.heightIn(min = 48.dp).testTag("link-once")) {
                Text(if (question.link.hasInput) "Continue" else "Open once")
            }
        }
    }) {
        // A stray Enter must cancel, so Cancel takes the keyboard focus.
        LaunchedEffect(Unit) { withFrameNanos { }; runCatching { focus.requestFocus() } }
        LinkCard {
            Text(question.command?.let { CommandLinkPolicy.visible(it.title) } ?: "Search Droidcast", fontSize = 16.sp, lineHeight = 22.sp,
                fontWeight = FontWeight.Medium, modifier = Modifier.testTag("link-title"))
            question.command?.let { command ->
                Text(CommandLinkPolicy.visible(command.linkDetail(question.details, fills = question.link.hasInput), lines = command.kind in setOf(Kind.SNIPPET, Kind.CUSTOM)), color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 4.dp).testTag("link-detail"))
            }
        }
        // Before the notes, so large text sizes don't push what the link brought out of sight.
        decision.values.forEach { (name, value) ->
            Text(CommandLinkPolicy.visible(name), color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 16.dp, bottom = 6.dp))
            LinkCard {
                Text(CommandLinkPolicy.visible(value.take(SHOWN), lines = true).ifEmpty { "Empty" }, fontSize = 14.sp, lineHeight = 21.sp, modifier = Modifier.testTag("link-value-$name"))
            }
            if (value.length > SHOWN) Text("Showing the first $SHOWN of ${value.length} characters.", color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
        }
        val notes = when {
            question.link.hasInput && question.command?.id == "new-note" -> listOf("This text goes into a new note, which saves itself. Droidcast asks every time a link brings text.")
            question.link.hasInput -> listOf("Droidcast only fills this text in. You decide what happens next. It asks every time a link brings text.")
            decision.mayAlwaysAllow -> listOf("Always allow lets any app or web page open this without asking. You can undo it in Settings, under General.")
            else -> listOf("Droidcast asks every time for this command.")
        } + listOfNotNull("This closes the form you have open. Anything typed there is lost.".takeIf { unsavedForm })
        val note = Modifier.padding(top = 12.dp)
        notes.forEach { Text(it, color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp, modifier = note) }
        // Only this one arrives while the question is open.
        if (question.ignored > 0) Text("Another link was ignored while this was open.", color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 19.sp,
            modifier = note.semantics { liveRegion = LiveRegionMode.Polite })
    }
}

@Composable
private fun LinkCard(content: @Composable ColumnScope.() -> Unit) = Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator),
    shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth()) { Column(Modifier.clipToBounds().padding(12.dp), content = content) }

/** Names what will really open, since a title can say anything. */
internal fun Command.linkDetail(details: List<Pair<String, String>>?, fills: Boolean = false) = when (kind) {
    Kind.APP -> "Application · ${payload.substringBefore('/')}"
    Kind.LINK -> "Quicklink · ${start(payload)}"
    // With text from the link its fields open, and nothing is copied yet.
    Kind.SNIPPET -> (if (fills) "Snippet · Fills in this text:\n" else "Snippet · Copies this text to your clipboard:\n") + start(payload)
    Kind.EXTENSION -> "Extension · $subtitle"
    Kind.CUSTOM -> listOfNotNull("Custom command" + if (payload == CustomCommands.OFF) " · Off, so it opens for review" else "",
        details?.joinToString("\n") { (label, value) -> "${oneRow(label)}: ${oneRow(start(value))}" }).joinToString("\n")
    else -> kind.label.removeSuffix("s")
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
        add("Copy link" to { copy(url) })
        if (pins) add("Add to home screen" to {
            if (!PinnedCommands.request(context, command)) store.message = "Your home screen app didn't add the shortcut."
        })
    }
}

/** The rows of Settings → General → Links. */
@Composable
internal fun AllowedLinks(store: PaletteStore) {
    val links = store.commandLinks
    Text(if (links.allowed.isEmpty()) "None yet. Links from other apps and web pages ask before they open a command."
        else "Any app or web page can open these commands without asking.", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 17.sp,
        modifier = Modifier.testTag("settings-links-summary"))
    links.allowed.forEach { (id, fingerprint) -> key(id) {
        val command = store.command(id)
        val title = command?.let { CommandLinkPolicy.visible(it.title) } ?: if (store.loading) "Loading…" else "Unavailable command"
        HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(top = 8.dp))
        Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium)
                Text(CommandLink.url(id) ?: id, color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
                if (command != null && links.fingerprint(store, command) != fingerprint)
                    Text("Changed since you allowed it, so links ask again.", color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
            }
            TextButton(onClick = { links.remove(id) }, modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Stop always allowing $title" }
                .testTag("settings-link-remove-$id")) { Text("Remove", fontSize = 12.sp) }
        }
    } }
}
