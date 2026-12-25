package dev.tinycast.android

import android.content.Intent
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.tinycast.android.extensions.ExtensionCommand
import dev.tinycast.android.extensions.InstalledExtension
import dev.tinycast.android.extensions.objects
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.util.Locale
import org.json.JSONException
import org.json.JSONObject

/** Something a link may fill in. A field with [options] takes only one of them, and a [secret] one takes nothing. */
internal data class LinkField(val name: String, val options: List<String> = emptyList(), val secret: Boolean = false)

/**
 * A `droidcast://` link, following Tinycast's DeepLink.swift (AGPL-3.0): `<kind>/<rest of the command ID>`, with
 * `command` for IDs that have no kind. Any app or web page can write one, so anything unexpected refuses the whole link.
 */
internal data class CommandLink(val target: String? = null, val text: String? = null, val arguments: Map<String, String> = emptyMap()) {
    val hasInput get() = text != null || arguments.isNotEmpty()

    /** The link's input by field name, or null when these fields can't take all of it. */
    fun fill(fields: List<LinkField>): Map<String, String>? {
        val given = if (text == null) arguments
            else mapOf((fields.singleOrNull { it.options.isEmpty() && !it.secret } ?: return null).name to text)
        return given.takeIf { it.all { (name, value) ->
            fields.any { field -> field.name == name && !field.secret && (field.options.isEmpty() || value in field.options) }
        } }
    }

    companion object {
        const val MAX_LINK = 32_768
        const val MAX_TEXT = 8_192
        private const val MAX_ARGUMENTS = 64
        private const val PREFIX = "droidcast://"
        private const val BUILT_IN = "command"
        private val kind = Regex("[a-z][a-z0-9-]*")
        // Files are granted to Droidcast alone, and saved clips are private text rather than commands.
        private val unlinked = listOf("files:", "clips:", "global:", dev.tinycast.android.extensions.ExtensionDrafts.PREFIX)

        fun canLink(id: String) = ShortcutRules.targetAllowed(id) && unlinked.none(id::startsWith)

        fun url(id: String): String? {
            if (!canLink(id)) return null
            val url = PREFIX + if (':' in id) id.replaceFirst(':', '/') else "$BUILT_IN/$id"
            return url.takeIf { parse(it)?.target == id }
        }

        fun parse(raw: String?): CommandLink? = try { read(requireNotNull(raw)) }
            catch (_: IllegalArgumentException) { null } catch (_: IOException) { null } catch (_: JSONException) { null }

        private fun read(raw: String): CommandLink {
            require(raw.length <= MAX_LINK && raw.startsWith(PREFIX, ignoreCase = true) && '#' !in raw && raw.none(Char::isISOControl))
            val rest = raw.substring(PREFIX.length)
            val address = rest.substringBefore('?')
            val host = address.substringBefore('/').lowercase(Locale.ROOT)
            val path = decode(address.substringAfter('/', ""))
            val target = if (path.isEmpty()) { require(host.isEmpty() || host == "search"); null } else {
                require(kind.matches(host) && (host != BUILT_IN || ':' !in path))
                (if (host == BUILT_IN) path else "$host:$path").also { require(canLink(it)) }
            }
            var text: String? = null
            var arguments = emptyMap<String, String>()
            val seen = mutableSetOf<String>()
            val query = rest.substringAfter('?', "")
            if (query.isNotEmpty()) query.split('&').forEach { part ->
                require('=' in part)
                val name = decode(part.substringBefore('=')).lowercase(Locale.ROOT)
                val value = decode(part.substringAfter('='))
                require(seen.add(name))
                when (name) {
                    "fallbacktext" -> text = value(value).ifEmpty { null }
                    "arguments" -> arguments = arguments(value)
                    else -> throw IllegalArgumentException()
                }
            }
            require(text == null || arguments.isEmpty())
            return CommandLink(target, text, arguments)
        }

        private fun value(raw: String): String {
            val text = raw.replace("\r\n", "\n")
            require(text.length <= MAX_TEXT && text.none { it.isISOControl() && it != '\n' && it != '\t' })
            return text
        }

        /** Strict on purpose: java.net.URLDecoder turns `+` into a space and hides broken bytes. */
        private fun decode(value: String): String {
            val bytes = ByteArrayOutputStream()
            var at = 0
            while (at < value.length) {
                if (value[at] == '%') {
                    require(at + 2 < value.length)
                    val high = HEX.indexOf(value[at + 1].lowercaseChar()); val low = HEX.indexOf(value[at + 2].lowercaseChar())
                    require(high >= 0 && low >= 0)
                    bytes.write(high * 16 + low); at += 3
                } else {
                    val end = value.indexOf('%', at).let { if (it < 0) value.length else it }
                    bytes.write(value.substring(at, end).toByteArray()); at = end
                }
            }
            return Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        }

        /** One flat JSON object. The check runs first because org.json recurses into nesting and accepts loose syntax. */
        private fun arguments(raw: String): Map<String, String> {
            val json = raw.trim(' ', '\t', '\n', '\r')
            var quoted = false
            var escaped = false
            // The object with one quote in place of each string.
            val shape = buildString {
                json.forEach { c ->
                    if (quoted) when { escaped -> escaped = false; c == '\\' -> escaped = true; c == '"' -> quoted = false }
                    else { quoted = c == '"'; append(c) }
                }
            }
            require(shape.startsWith('{') && shape.endsWith('}') && !quoted)
            val members = shape.substring(1, shape.lastIndex)
            require(members.isBlank() || members.split(',').all(MEMBER::matches))
            val values = JSONObject(json)
            require(values.length() <= MAX_ARGUMENTS)
            return values.keys().asSequence().associate { name ->
                value(name) to value(when (val value = values.get(name)) {
                    is String -> value
                    is Number, is Boolean -> value.toString()
                    JSONObject.NULL -> ""
                    else -> throw IllegalArgumentException()
                })
            }
        }
        private const val HEX = "0123456789abcdef"
        private val MEMBER = Regex("""[ \t\n\r]*"[ \t\n\r]*:[ \t\n\r]*("|true|false|null|-?[0-9]+([.][0-9]+)?([eE][+-]?[0-9]+)?)[ \t\n\r]*""")
    }
}

internal sealed interface LinkDecision {
    data class Refuse(val message: String) : LinkDecision
    data class Run(val values: Map<String, String>) : LinkDecision
    data class Ask(val values: Map<String, String>, val mayAlwaysAllow: Boolean) : LinkDecision
}

internal object CommandLinkPolicy {
    val INVALID get() = tr(R.string.commands_this_link_isnt_valid_nothing_was_run)
    val UNAVAILABLE get() = tr(R.string.commands_this_links_command_isnt_available_nothing)
    val NO_INPUT get() = tr(R.string.commands_this_command_cant_take_the_text_in_this_link)
    val CHANGED get() = tr(R.string.commands_this_command_changed_open_the_link_again)
    val EXPIRED get() = tr(R.string.commands_this_shortcut_expired_tap_it_again)

    /**
     * [tapped] is Droidcast's own home screen shortcut, which counts as a tap on the row. With an [unsavedForm] open even
     * an allowed link asks, because running it closes the form.
     */
    fun decide(link: CommandLink, tapped: Boolean, available: Boolean, fields: List<LinkField>, fingerprint: String?, allowed: String?,
               unsavedForm: Boolean = false): LinkDecision {
        if (link.target != null && !available) return LinkDecision.Refuse(UNAVAILABLE)
        val values = link.fill(fields) ?: return LinkDecision.Refuse(NO_INPUT)
        val mayAlwaysAllow = !link.hasInput && link.target != null && fingerprint != null
        val opensPalette = link.target == null && !link.hasInput
        return if (tapped || opensPalette || mayAlwaysAllow && allowed == fingerprint && !unsavedForm) LinkDecision.Run(values)
            else LinkDecision.Ask(values, mayAlwaysAllow)
    }

    /**
     * What Always allow covers: this command doing what it does now. Null asks every time. That is the default for a
     * kind added later, and for quicklinks into other apps, which could also lead back to a Droidcast link.
     */
    fun fingerprint(command: Command, extensionVersion: String?): String? {
        val definition = when (command.kind) {
            Kind.COMMAND, Kind.APP, Kind.NOTE -> ""
            Kind.SNIPPET -> command.payload
            // A template may hold the clipboard, which a page must not be able to send off without a question.
            Kind.LINK -> command.payload.takeIf { (it.startsWith("https://", true) || it.startsWith("http://", true)) && '{' !in it }
            Kind.EXTENSION -> extensionVersion
            else -> null
        } ?: return null
        return MessageDigest.getInstance("SHA-256").digest("${command.kind.name}\n$definition".toByteArray())
            .joinToString("") { "%02x".format(Locale.ROOT, it) }
    }

    private val blank = setOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180C, 0x180D, 0x180F, 0x2800, 0x3164, 0xFFA0)

    /** Spells out characters that hide or reorder text, so a question reads the way its text is stored. */
    fun visible(text: String, lines: Boolean = false): String = buildString {
        text.codePoints().forEach { c ->
            val joins = c == 0x200C || c == 0x200D // Persian, Indic scripts and emoji need these.
            val hidden = when (Character.getType(c).toByte()) {
                Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR ->
                    !joins && !(lines && c == '\n'.code)
                // Letters and marks that draw nothing.
                else -> c in blank || c in 0xE0100..0xE01EF
            }
            if (hidden) append("[U+%04X]".format(Locale.ROOT, c)) else appendCodePoint(c)
        }
    }
}

/** The links this palette is handling, and the ones that may run without asking. */
internal class CommandLinks(private val prefs: SharedPreferences) {
    class Request(val link: CommandLink, val tapped: Boolean)
    class Question(val link: CommandLink, val command: Command?, val decision: LinkDecision.Ask, val fingerprint: String?,
                   /** What a custom command does, since its row does not say. */
                   val details: List<Pair<String, String>>? = null) {
        /** Links that arrived while this one was still open. They never replace it. */
        var ignored by mutableIntStateOf(0)
    }

    var request by mutableStateOf<Request?>(null)
    var question by mutableStateOf<Question?>(null); private set
    /** Command ID to fingerprint. Never part of a backup: consent stays on the device where it was given. */
    var allowed by mutableStateOf(read()); private set

    private fun read() = PalettePreferences.decodeAliases(prefs.all[KEY] as? String)
    fun reload(key: String?) { if (key == null || key == KEY) allowed = read() }
    private fun write(next: Map<String, String>) { PalettePreferences.write(prefs, KEY, JSONObject(next).toString()); allowed = next }
    fun remove(id: String) = write(allowed - id)
    fun clear() { request = null; question = null }

    /** Takes the intent if it is a link or a home screen shortcut. Nothing runs before [resolve]. */
    fun receive(store: PaletteStore, intent: Intent): Boolean {
        if (!isLink(intent)) return false
        if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return true
        val shortcut = intent.action == PinnedCommands.ACTION
        // Any app can send that action, so only a valid token makes it a tap.
        val tapped = if (shortcut) PinnedCommands.consume(intent) else null
        question?.let { if (tapped == null) { it.ignored++; return true } }
        clear()
        // An unsaved form waits behind the question, so opening a link never discards it.
        if (!hasForm(store)) store.reset()
        val link = if (shortcut) tapped?.let { CommandLink(it) } else CommandLink.parse(intent.dataString)
        if (link != null) request = Request(link, shortcut)
        else store.message = if (shortcut) CommandLinkPolicy.EXPIRED else CommandLinkPolicy.INVALID
        return true
    }

    /** Call once commands are loaded and the window has focus. */
    fun resolve(store: PaletteStore, run: (Command) -> Unit) {
        val current = request ?: return
        request = null
        val link = current.link
        val command = link.target?.let(store::command)
        val fingerprint = command?.let { fingerprint(store, it) }
        val fields = if (link.hasInput) fields(store, command) else emptyList()
        when (val decision = CommandLinkPolicy.decide(link, current.tapped, command != null, fields, fingerprint, allowed[link.target], hasForm(store))) {
            is LinkDecision.Refuse -> store.message = decision.message
            is LinkDecision.Ask -> { store.message = null; question = Question(link, command, decision, fingerprint, command?.let { details(store, it) }) }
            is LinkDecision.Run -> if (command != null) perform(store, run, command, decision.values)
        }
    }

    fun approve(store: PaletteStore, run: (Command) -> Unit, asked: Question, always: Boolean) {
        if (question !== asked) return
        question = null
        val command = asked.command?.let { store.command(it.id) }
        if (command != asked.command || command?.let { fingerprint(store, it) } != asked.fingerprint ||
            command?.let { details(store, it) } != asked.details) {
            store.message = CommandLinkPolicy.CHANGED; return
        }
        if (always && asked.decision.mayAlwaysAllow) write(allowed + (command!!.id to asked.fingerprint!!))
        perform(store, run, command, asked.decision.values)
    }

    /** Runs the command as a tap would, then fills in the link's text. Whatever acts on that text is still up to the user. */
    private fun perform(store: PaletteStore, run: (Command) -> Unit, command: Command?, values: Map<String, String>) {
        store.reset()
        val text = values.values.firstOrNull().orEmpty()
        val line = text.replace('\n', ' ')
        if (command == null) { store.search(line); return }
        // A snippet or quicklink that needs nothing acts at once, so one with text opens its fields instead.
        // The app behind may be the one that sent the link, so a snippet is only ever copied, never pasted into it.
        run(when {
            command.kind == Kind.SNIPPET -> if (values.isEmpty()) PasteIntoApp.copyCommand(command)
                else Command("snippet-preview", command.title, "", payload = command.id, argument = PasteIntoApp.COPY)
            command.kind == Kind.LINK && values.isNotEmpty() -> Command("link-fill", command.title, "", payload = command.id)
            else -> command
        })
        if (values.isEmpty()) return
        when (command.kind) {
            Kind.EXTENSION -> store.extensions.arguments = values
            Kind.SNIPPET, Kind.LINK -> store.snippetSession?.let { session -> values.forEach(session::set) }
            else -> when (command.id) {
                "calculator" -> store.search("= $line")
                "emoji" -> store.emoji.search(line)
                "search-files", "search-snippets" -> store.search(line)
                "new-note" -> store.editing = SavedItem(store.noteDrafts.start(text).key, "", "")
                else -> store.editing = SavedItem("", "", text)
            }
        }
    }

    private fun details(store: PaletteStore, command: Command): List<Pair<String, String>>? =
        if (command.kind == Kind.CUSTOM) store.custom.items.firstOrNull { it.id == command.id }?.customSpec()?.details() else null

    fun fingerprint(store: PaletteStore, command: Command): String? =
        CommandLinkPolicy.fingerprint(command, extension(store, command)?.let { (owner, entry) ->
            listOf(owner.listing.sha, owner.listing.downloadUrl, entry.definition).joinToString("\n")
        })

    private fun extension(store: PaletteStore, command: Command): Pair<InstalledExtension, ExtensionCommand>? {
        if (command.kind != Kind.EXTENSION) return null
        val owner = store.extensions.installed.firstOrNull { it.listing.id == command.payload.substringBefore('/') } ?: return null
        return owner.commands.firstOrNull { it.name == command.payload.substringAfter('/') }?.let { owner to it }
    }

    private fun fields(store: PaletteStore, command: Command?): List<LinkField> = when (command?.kind) {
        null -> typed
        Kind.COMMAND -> if (command.id in textCommands) typed else emptyList()
        Kind.LINK, Kind.SNIPPET -> (if (command.kind == Kind.LINK) store.links else store.snippets).firstOrNull { it.id == command.id }?.let { item ->
            // Nobody has agreed to this link yet, so it must not read the clipboard.
            SnippetSession(item, store.snippets, SnippetSession.Capture(ZonedDateTime.now(), Locale.ROOT, null, null) { emptyList() }, link = command.kind == Kind.LINK)
                .arguments.map { LinkField(it.name, if (it.options.isEmpty()) emptyList() else it.options + listOfNotNull(it.default)) }
        }.orEmpty()
        Kind.EXTENSION -> extension(store, command)?.second?.definition?.optJSONArray("arguments").objects().map { argument ->
            LinkField(argument.optString("name"), argument.optJSONArray("data").objects().map { it.optString("value") }, argument.optString("type") == "password")
        }
        else -> emptyList()
    }

    companion object {
        const val KEY = "allowedLinks"
        // Links name this field, so it is not translated.
        private val typed = listOf(LinkField("Text"))
        // A note is not here, because it saves itself.
        private val forms = setOf("link", "clip", "clip-image", "snippet", "snippet-fill", "custom-edit", "custom-run", "ai-setup", "ai-library", "ai-chat", "ai-text", "dictate")
        private val textCommands = setOf("calculator", "emoji", "search-files", "search-snippets", "new-note", "new-link", "new-snippet")
        /** A finished quicklink form can wait under the screen that says its app is missing. */
        fun hasForm(store: PaletteStore) = store.dialog in forms || (store.dialog == "link-problem" && store.snippetSession != null)
        fun isLink(intent: Intent) = intent.action == Intent.ACTION_VIEW || intent.action == PinnedCommands.ACTION
    }
}
