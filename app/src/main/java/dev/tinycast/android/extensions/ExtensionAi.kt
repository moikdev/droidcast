package dev.tinycast.android.extensions

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.Ai
import dev.tinycast.android.AiConfig
import dev.tinycast.android.AiFailure
import dev.tinycast.android.AiFormat
import dev.tinycast.android.AiTurn
import dev.tinycast.android.CommandLinkPolicy
import dev.tinycast.android.PaletteFooter
import dev.tinycast.android.PaletteStore
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.aiProblem
import dev.tinycast.android.runAiCommand
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.job
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import java.net.URI

/** One `AI.ask` call: its ID, the prompt, and the creativity from 0 to 2. The command's own code wrote all of it. */
internal class ExtensionAiRequest(val id: String, val prompt: String, val creativity: Double?) {
    /** OpenAI's format takes 0 to 2, Anthropic's 0 to 1. */
    fun temperature(format: AiFormat) = if (format == AiFormat.ANTHROPIC) creativity?.div(2) else creativity

    companion object {
        const val MAX_PROMPT = 100_000
        private val names = listOf("none", "low", "medium", "high", "maximum")
        fun parse(a: JSONArray): ExtensionAiRequest {
            val prompt = a.opt(1) as? String
            require(!prompt.isNullOrBlank()) { "AI.ask needs a prompt" }
            require(prompt.length <= MAX_PROMPT) { "This prompt is too long. AI.ask takes up to ${"%,d".format(MAX_PROMPT)} characters on Android." }
            return ExtensionAiRequest(a.getString(0), prompt, when (val value = a.opt(2)) {
                is Number -> value.toDouble().takeIf(Double::isFinite)?.coerceIn(0.0, 2.0)
                is String -> names.indexOf(value).takeIf { it >= 0 }?.div(2.0)
                else -> null
            })
        }
    }
}

/** Turns "the whole reply so far" into the pieces a `data` listener gets. Together they are exactly the reply. */
internal class ExtensionAiChunks(private val send: (String) -> Unit) {
    var sent = 0; private set
    fun accept(reply: String) {
        // Leading white space can still turn out to belong to hidden reasoning.
        if (reply.isBlank()) return
        // Half of a surrogate pair would not survive the trip into JavaScript.
        val end = if (reply.last().isHighSurrogate()) reply.length - 1 else reply.length
        if (end > sent) { val piece = reply.substring(sent, end); sent = end; send(piece) }
    }
}

/** The provider a person agreed to for an extension. Another provider or address needs a new answer. */
internal val AiConfig.consentId get() = "${provider.id} ${endpoint.base}"
/** The name of a known service at its own address, otherwise the host the text goes to. */
internal val AiConfig.receiver get() = if (URI(provider.address).host == endpoint.host) provider.label else endpoint.host

/** The extension wrote its own [title], so characters in it that hide or reorder text are spelled out. */
internal fun extensionAiQuestion(title: String, receiver: String): ExtensionPrompt {
    val name = CommandLinkPolicy.visible(title.take(100))
    return ExtensionPrompt("Let $name use your AI?",
        "$name wants to send text to $receiver, with the key from your AI settings. The text can include what you type or select here, and each request can cost money. The extension can’t see your key or your chats. You can undo this in Raycast Store, under Installed.",
        "Allow", "Cancel", cautious = true)
}

/** A failure in words for the extension: neither the provider's address nor its own message, which can name the account. */
internal fun extensionAiProblem(failure: Exception, host: String) = aiProblem(failure).english.lineSequence().first().replace(host, "the AI provider")

/**
 * `AI.ask` for one running command, through the provider set up in Droidcast. The extension gets reply text and nothing else.
 * Used on the main thread only, apart from [available]. [scope] is the command's: closing it ends the question and every request.
 */
internal class ExtensionAi(private val ai: Ai, private val catalog: ExtensionCatalog, private val extension: InstalledExtension, private val scope: CoroutineScope) {
    private val asks = mutableMapOf<String, Job>()
    private val sending = Semaphore(MAX_SENDING)
    // Outlives the request that caused it: an extension that asks again on every keystroke must not make it flicker.
    private var question: Deferred<Boolean>? = null
    private var temperatureRefused = false
    private val refused get() = extension.listing.id in catalog.aiRefused

    /** Whether asking can work in this run. */
    val available get() = ai.config != null && !refused

    fun offerSetup() { if (ai.config == null) catalog.needsAi = true }

    /** Returns once the whole reply has gone to [data]. */
    suspend fun ask(request: ExtensionAiRequest, data: (String) -> Unit) = coroutineScope {
        check(request.id !in asks && asks.size < MAX_OPEN) { "Too many AI requests at once. Wait for one to finish." }
        asks[request.id] = coroutineContext.job
        try {
            val config = allowed()
            sending.withPermit {
                // Both can change while this waits for an answer or for its turn.
                check(ai.config == config && catalog.access[extension.listing.id].ai == config.consentId) { "The AI settings changed. Run this command again." }
                withTimeoutOrNull(REPLY_MILLIS) { reply(config, request, ExtensionAiChunks(data)); true } ?: error("This reply took too long, so Droidcast stopped it.")
            }
        } finally { asks.remove(request.id) }
    }
    fun abort(id: String) { asks[id]?.cancel() }

    private suspend fun allowed(): AiConfig {
        val config = ai.config
        if (config == null) { offerSetup(); error("No AI provider is set up. Choose Set up AI in Droidcast.") }
        val id = extension.listing.id
        if (catalog.access[id].ai == config.consentId) return config
        check(!refused) { REFUSED }
        val asked = question ?: scope.async {
            val yes = catalog.prompts.ask(extensionAiQuestion(extension.listing.title, config.receiver))
            if (yes) catalog.access.setAi(id, config.consentId) else catalog.aiRefused += id
            question = null
            yes
        }.also { question = it }
        check(asked.await()) { REFUSED }
        return config
    }

    private suspend fun reply(config: AiConfig, request: ExtensionAiRequest, chunks: ExtensionAiChunks) {
        val turns = listOf(AiTurn(true, request.prompt))
        val temperature = request.temperature(config.endpoint.format).takeUnless { temperatureRefused }
        val outcome = try {
            try { ai.ask(turns, null, null, temperature, chunks::accept) } catch (failure: AiFailure) {
                // Many reasoning models refuse a temperature. An answer without it is better than none.
                if (temperature == null || !failure.refused || !failure.said.english.contains("temperature", true)) throw failure
                temperatureRefused = true
                check(ai.config == config)
                ai.ask(turns, null, null, null, chunks::accept)
            }
        } catch (failure: Exception) { error(extensionAiProblem(failure, config.endpoint.host)) }
        check(outcome.complete && chunks.sent > 0) { outcome.note?.english ?: "The provider sent an empty reply." }
    }

    private companion object {
        const val REFUSED = "You chose not to let this extension use AI"
        const val MAX_SENDING = 3
        const val MAX_OPEN = 32
        const val REPLY_MILLIS = 5 * 60_000L
    }
}

/** Under a command that wanted AI while none is set up. Extensions often blame a missing subscription instead. */
@Composable
internal fun ExtensionAiSetupBar(store: PaletteStore) {
    val catalog = store.extensions
    if (!catalog.needsAi) return
    Box(Modifier.testTag("extension-ai-setup")) {
        HorizontalDivider(color = PaletteTheme.separator)
        PaletteFooter(metadata = { modifier ->
            Column(modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
                Text("This command can use AI", fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.ink)
                Text("Droidcast has no AI provider yet.", fontSize = 12.sp, lineHeight = 16.sp, color = PaletteTheme.secondary)
            }
        }) {
            @OptIn(ExperimentalLayoutApi::class)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End)) {
                TextButton({ catalog.needsAi = false }, Modifier.heightIn(min = 48.dp).testTag("extension-ai-dismiss")) { Text("Not now", fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.secondary) }
                TextButton({ catalog.close(); store.extensionReturnTo = null; store.runAiCommand("ai-setup") }, Modifier.heightIn(min = 48.dp).testTag("extension-ai-open-setup")) { Text("Set up AI", fontSize = 13.sp, lineHeight = 18.sp, color = PaletteTheme.ink) }
            }
        }
    }
}

/** Takes back the answer to "Let … use your AI?". Hidden until there is one. */
@Composable
internal fun ExtensionAiAccessButton(store: PaletteStore, extension: InstalledExtension, isCurrent: () -> Boolean) {
    val access = store.extensions.access
    if (access[extension.listing.id].ai == null) return
    TextButton({ if (isCurrent()) { access.setAi(extension.listing.id, null); store.message = "${extension.listing.title} must ask before it uses AI again" } },
        Modifier.heightIn(min = 48.dp).testTag("reset-ai-${extension.listing.name}"), enabled = isCurrent()) { Text("Stop AI access", fontSize = 14.sp, lineHeight = 20.sp) }
}
