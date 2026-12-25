package dev.tinycast.android.extensions

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import dev.tinycast.android.CommandLinkPolicy
import dev.tinycast.android.KeptText
import dev.tinycast.android.PaletteStore
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.R
import dev.tinycast.android.ScaledDialog
import dev.tinycast.android.ofWindow
import dev.tinycast.android.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject

/** A name as a question shows it. Characters that hide or reorder text are spelled out, so it cannot pass for something else. */
internal fun shownName(name: String) = CommandLinkPolicy.visible(name.take(100))

/**
 * One native question from the running command. [answer] is true only when the person picks [confirm].
 * The command chooses when a question appears, so a [cautious] one must not take an Enter or a tap meant for something else.
 */
internal class ExtensionPrompt(private val titleSaid: KeptText, private val messageSaid: KeptText, private val confirmSaid: KeptText, private val dismissSaid: KeptText,
                               val destructive: Boolean = false, val cautious: Boolean = destructive,
                               /** Text the answer is about, shown apart from Droidcast's own words. */
                               val text: String? = null) {
    constructor(title: String, message: String, confirm: String, dismiss: String, destructive: Boolean = false, cautious: Boolean = destructive, text: String? = null) :
        this(KeptText.raw(title), KeptText.raw(message), KeptText.raw(confirm), KeptText.raw(dismiss), destructive, cautious, text)
    val title get() = titleSaid.text
    val message get() = messageSaid.text
    val confirm get() = confirmSaid.text
    val dismiss get() = dismissSaid.text
    val answer = CompletableDeferred<Boolean>()
    /** When the question reached the screen, or a key was last typed over it, in uptime milliseconds. */
    var shownAt: Long? = null
    /** Tab or an arrow typed for the screen below can move to [confirm], so an Enter right after it is not a yes either. */
    fun typed(now: Long) { if (shownAt != null) shownAt = now }
    /** A tap on its way to the screen below must not agree to a [cautious] question that appears under it. */
    fun agree(now: Long) { if (!cautious || shownAt.let { it != null && now - it >= SETTLE_MILLIS }) answer.complete(true) }

    companion object {
        private const val SETTLE_MILLIS = 500L
        /** `confirmAlert`, bounded so a long title or message still fits the dialog. */
        fun alert(options: JSONObject): ExtensionPrompt {
            fun text(source: JSONObject?, name: String, limit: Int) = (source?.opt(name) as? String)?.trim()?.take(limit)?.ifEmpty { null }?.let(KeptText::raw)
            val primary = options.optJSONObject("primaryAction")
            return ExtensionPrompt(text(options, "title", 200) ?: KeptText(R.string.extensions_continue_text), text(options, "message", 4000) ?: KeptText.raw(""),
                text(primary, "title", 80) ?: KeptText(R.string.extensions_confirm), text(options.optJSONObject("dismissAction"), "title", 80) ?: KeptText(R.string.cancel),
                primary?.opt("style") == "destructive")
        }
        /** `launchCommand` for another extension. */
        fun launch(source: String, target: String, command: String, sendsData: Boolean) = ExtensionPrompt(KeptText(R.string.extensions_run, shownName(command)),
            if (sendsData) KeptText(R.string.extensions_wants_to_run_this_command_from_it_also_sends, shownName(source), shownName(target))
            else KeptText(R.string.extensions_wants_to_run_this_command_from, shownName(source), shownName(target)), KeptText(R.string.extensions_run_command), KeptText(R.string.cancel), cautious = true)
        /** Drawing takes seconds once spelled-out characters make the text much longer than a paste can be. */
        private const val SHOWN_MAX = 80_000
        /** `Clipboard.paste` that does not follow from the person's own action. Null when [text] is too much to show whole. */
        fun paste(source: String, app: String, text: String): ExtensionPrompt? {
            val shown = CommandLinkPolicy.visible(text, lines = true)
            return if (shown.length > SHOWN_MAX) null else ExtensionPrompt(KeptText(R.string.extensions_paste_into, shownName(app)),
                KeptText(R.string.extensions_wants_to_paste_this_text, shownName(source)), KeptText(R.string.extensions_paste), KeptText(R.string.cancel), cautious = true, text = shown)
        }
    }
}

/** Shows questions one at a time. Cancelling the caller, as closing the command does, removes its question. */
internal class ExtensionPrompts {
    private val turn = Mutex()
    var current by mutableStateOf<ExtensionPrompt?>(null); private set
    suspend fun ask(prompt: ExtensionPrompt): Boolean = turn.withLock {
        current = prompt
        try { prompt.answer.await() } finally { current = null }
    }
}

private val PRESSES_BUTTONS = setOf(Key.Enter, Key.NumPadEnter, Key.DirectionCenter, Key.Spacebar)

@Composable
internal fun ExtensionPromptDialog(prompt: ExtensionPrompt, extension: String) {
    ScaledDialog(onDismissRequest = { prompt.answer.complete(false) }, properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false)) {
        FormPickerBackdrop()
        val focus = remember(prompt) { FocusRequester() }
        val windowFocused = LocalWindowInfo.current.isWindowFocused
        // Buttons cannot hold focus in touch mode, so ask again when a key ends it.
        val inputMode = LocalInputModeManager.current.inputMode
        LaunchedEffect(prompt, windowFocused, inputMode) { if (windowFocused) focus.requestFocus() }
        LaunchedEffect(prompt) { prompt.shownAt = SystemClock.uptimeMillis() }
        // A key that was already down when the question appeared was pressed for something else.
        val pressed = remember(prompt) { mutableSetOf<Key>() }
        Surface(Modifier.onPreviewKeyEvent { event -> when (event.type) {
            KeyEventType.KeyDown -> if (event.nativeKeyEvent.repeatCount == 0) {
                if (event.key !in PRESSES_BUTTONS) prompt.typed(SystemClock.uptimeMillis())
                pressed += event.key; false
            } else event.key !in pressed
            KeyEventType.KeyUp -> !pressed.remove(event.key)
            else -> false
        } }.padding(12.dp).widthIn(max = 480.dp).fillMaxWidth()
            .heightIn(max = (LocalConfiguration.current.screenHeightDp - 48).coerceAtLeast(160).dp.ofWindow()).testTag("extension-prompt"),
            shape = MaterialTheme.shapes.extraLarge, color = PaletteTheme.surface) {
            Column(Modifier.padding(20.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(prompt.title, fontSize = 18.sp, lineHeight = 26.sp, color = PaletteTheme.ink, modifier = Modifier.semantics { heading() })
                    if (prompt.message.isNotEmpty()) Text(prompt.message, fontSize = 14.sp, lineHeight = 22.sp, color = PaletteTheme.secondary)
                    prompt.text?.let { Text(it, Modifier.fillMaxWidth().background(PaletteTheme.control, RoundedCornerShape(10.dp)).padding(12.dp).testTag("extension-prompt-text"), fontSize = 14.sp, lineHeight = 22.sp, color = PaletteTheme.ink) }
                    Text(tr(R.string.extensions_from, shownName(extension)), fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary)
                }
                @OptIn(ExperimentalLayoutApi::class)
                FlowRow(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, androidx.compose.ui.Alignment.End)) {
                    // Enter must not confirm something destructive, or give access, by default.
                    TextButton({ prompt.answer.complete(false) }, Modifier.heightIn(min = 48.dp)
                        .then(if (prompt.cautious) Modifier.focusRequester(focus) else Modifier).testTag("extension-prompt-dismiss")) { Text(prompt.dismiss, fontSize = 14.sp) }
                    Button({ prompt.agree(SystemClock.uptimeMillis()) }, Modifier.heightIn(min = 48.dp)
                        .then(if (prompt.cautious) Modifier else Modifier.focusRequester(focus)).testTag("extension-prompt-confirm"),
                        colors = if (prompt.destructive) ButtonDefaults.buttonColors(containerColor = PaletteTheme.destructive) else ButtonDefaults.buttonColors()) {
                        Text(prompt.confirm, fontSize = 14.sp)
                    }
                }
            }
        }
    }
}

/** Takes back what an extension was given. Hidden until there is something to take back. */
@Composable
internal fun ExtensionAccessButton(store: PaletteStore, extension: InstalledExtension, isCurrent: () -> Boolean) {
    val grants = store.extensions.access[extension.listing.id]
    if (!grants.signedIn && !grants.apps) return
    TextButton({ if (isCurrent()) store.resetExtensionAccess(extension) }, Modifier.heightIn(min = 48.dp).testTag("reset-access-${extension.listing.name}"), enabled = isCurrent()) {
        Text(when { grants.signedIn && grants.apps -> tr(R.string.extensions_sign_out_and_stop_sharing_app_list); grants.signedIn -> tr(R.string.extensions_sign_out); else -> tr(R.string.extensions_stop_sharing_app_list) }, fontSize = 14.sp, lineHeight = 20.sp)
    }
}
