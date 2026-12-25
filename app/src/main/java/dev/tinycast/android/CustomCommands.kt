package dev.tinycast.android

import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Process
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal enum class CustomAction(val label: String) {
    APP("Open an app"), SHORTCUT("Open an app shortcut"), SEND("Send text"), INTENT("Start an intent")
}

internal enum class ExtraType(val label: String, val needs: String) {
    TEXT("Text", "text"), INT("Whole number (int)", "a whole number"), LONG("Whole number (long)", "a whole number"),
    FLOAT("Decimal (float)", "a number"), DOUBLE("Decimal (double)", "a number"), BOOLEAN("True or false", "true or false");

    fun parse(text: String): Any? {
        val value = text.trim()
        return when (this) {
            TEXT -> text
            INT -> value.toIntOrNull()
            LONG -> value.toLongOrNull()
            FLOAT -> value.toFloatOrNull()?.takeIf { it.isFinite() }
            DOUBLE -> value.toDoubleOrNull()?.takeIf { it.isFinite() }
            BOOLEAN -> value.lowercase(Locale.ROOT).toBooleanStrictOrNull()
        }
    }
}

internal data class CustomExtra(val name: String, val type: ExtraType, val value: String) {
    fun parsed(): Any = requireNotNull(type.parse(value)) { "“$name” needs ${type.needs}" }
}

/** What a custom command does. `data`, `text` and extra values are templates; everything else is literal. */
internal data class CustomSpec(
    val action: CustomAction, val packageName: String = "", val className: String = "",
    val shortcutId: String = "", val shortcutLabel: String = "", val intentAction: String = "",
    val data: String = "", val text: String = "", val extras: List<CustomExtra> = emptyList(), val confirm: Boolean = false
) {
    /** Only what this action uses, so a review never leaves out something the command holds. */
    fun relevant(): CustomSpec = when (action) {
        CustomAction.APP -> CustomSpec(action, packageName, className, confirm = confirm)
        CustomAction.SHORTCUT -> CustomSpec(action, packageName, shortcutId = shortcutId, shortcutLabel = shortcutLabel, confirm = confirm)
        CustomAction.SEND -> CustomSpec(action, packageName, text = text, confirm = confirm)
        CustomAction.INTENT -> copy(shortcutId = "", shortcutLabel = "", text = "",
            className = if (className.startsWith('.')) packageName + className else className)
    }

    fun validate() {
        when (action) {
            CustomAction.APP -> require(packageName.isNotEmpty() && className.isNotEmpty()) { "Choose an app" }
            CustomAction.SHORTCUT -> require(packageName.isNotEmpty() && shortcutId.isNotBlank()) { "Choose an app shortcut" }
            CustomAction.SEND -> require(text.isNotBlank()) { "Add the text to send" }
            CustomAction.INTENT -> {
                require(className.isEmpty() || packageName.isNotEmpty()) { "Add the package this activity belongs to" }
                require(intentAction.isNotEmpty() || className.isNotEmpty()) { "Add an action, or a package and activity" }
            }
        }
        require(packageName.isEmpty() || (packageName.length <= 255 && PACKAGE.matches(packageName))) { "Package names look like com.example.app" }
        // Android lets an app open its own private screens, so this would bypass their protection.
        require(packageName != BuildConfig.APPLICATION_ID) { "Choose another app. A command can't open Droidcast itself." }
        require(className.isEmpty() || (className.length <= 512 && CLASS.matches(className))) { "Activity names look like com.example.app.MainActivity" }
        require(intentAction.length <= 255 && intentAction.none { it.isWhitespace() || it.isISOControl() }) { "Actions look like android.intent.action.VIEW" }
        require(shortcutId.length <= 1024 && shortcutLabel.length <= 512) { "This app shortcut can't be saved" }
        require(text.length <= MAX_TEXT) { "Use up to $MAX_TEXT characters of text" }
        if (data.isNotEmpty()) {
            require(data.length <= MAX_VALUE) { "Use up to $MAX_VALUE characters of data" }
            val scheme = SCHEME.find(data)?.groupValues?.get(1)
            requireNotNull(scheme) { "Start the data with a fixed scheme, such as https: or tel:" }
            require(!scheme.equals("file", true)) { "Android doesn't let apps share file: addresses" }
            // Android adds read access to the data of any send intent that carries text, even when Droidcast didn't ask for it.
            require(!scheme.equals("content", true) || !intentAction.startsWith(Intent.ACTION_SEND)) { "A send action can't use a content: address, because it would share access to a file" }
        }
        require(extras.size <= MAX_EXTRAS) { "Use up to $MAX_EXTRAS extras" }
        require(extras.map { it.name }.distinct().size == extras.size) { "Give each extra a different name" }
        extras.forEach {
            require(it.name.isNotBlank() && it.name.length <= 255) { "Give each extra a name" }
            require(it.value.length <= MAX_VALUE) { "“${it.name}” is too long. Use up to $MAX_VALUE characters." }
            if ('{' !in it.value) it.parsed()
        }
    }

    /** Each template is filled on its own: a value can only ever become the field it was typed for. */
    fun expand(values: Map<String, String>, context: (percentEncodeValues: Boolean) -> TemplateEngine.Context): CustomExpansion {
        val results = ArrayList<TemplateEngine.Result>()
        fun fill(template: String, uri: Boolean = false) =
            TemplateEngine.expand(template, context(uri), values).also { results += it }.text
        val filled = try {
            copy(data = fill(data, uri = true), text = fill(text), extras = extras.map { it.copy(value = fill(it.value)) })
        } catch (error: TemplateEngine.TooLarge) { return failed(if (error is TemplateEngine.TooManyFields) TOO_MANY_FIELDS else TOO_LONG) }
        val arguments = results.flatMap { it.arguments }.groupBy { it.name }.map { (name, uses) ->
            TemplateEngine.Argument(name, uses.firstOrNull { it.options.isNotEmpty() }?.options.orEmpty(),
                uses.firstNotNullOfOrNull { it.default }, uses.any { it.required })
        }
        // The engine's own limits cover one template, and a command can have 21.
        if (arguments.size > TemplateEngine.MAX_ARGUMENTS || arguments.sumOf { it.options.size } > TemplateEngine.MAX_CHOICES) return failed(TOO_MANY_FIELDS)
        val missing = results.flatMap { it.missing }.toSet()
        val problem = when {
            missing.isNotEmpty() -> null
            filled.data.length + filled.text.length + filled.extras.sumOf { it.value.length } > MAX_SENT -> TOO_LONG
            else -> runCatching { filled.extras.forEach { it.parsed() } }.exceptionOrNull()?.message
        }
        return CustomExpansion(filled, arguments, missing, results.any { it.readsSelection }, problem)
    }

    private fun failed(problem: String) = CustomExpansion(this, emptyList(), emptySet(), false, problem)

    fun details(appName: (String) -> String = { it }): List<Pair<String, String>> = buildList {
        add("Does" to action.label)
        if (action == CustomAction.SHORTCUT) add("Shortcut" to "$shortcutLabel ($shortcutId)")
        if (intentAction.isNotEmpty()) add("Action" to intentAction)
        if (packageName.isNotEmpty()) add("App" to appName(packageName))
        else if (action == CustomAction.SEND) add("App" to "You choose each time")
        if (className.isNotEmpty()) add("Activity" to className)
        if (data.isNotEmpty()) add("Data" to data)
        if (text.isNotEmpty() || action == CustomAction.SEND) add("Text" to text)
        extras.forEach { add("Extra ${it.name} · ${it.type.label}" to it.value) }
    }

    /** For lists of many commands, where one long value would hold up scrolling. */
    fun preview(): String = details().joinToString("\n") { (label, value) -> spellHidden("$label: ${pieces(value, 200).firstOrNull().orEmpty()}", lines = true) + if (value.length > 200) "…" else "" }

    fun encode(): JSONObject = JSONObject().put("action", action.name).put("package", packageName).put("activity", className)
        .put("shortcutId", shortcutId).put("shortcutLabel", shortcutLabel).put("intentAction", intentAction)
        .put("data", data).put("text", text).put("confirm", if (confirm) 1 else 0)
        .put("extras", JSONArray().also { array ->
            extras.forEach { array.put(JSONObject().put("name", it.name).put("type", it.type.name).put("value", it.value)) }
        })

    companion object {
        const val MAX_EXTRAS = 20
        private const val MAX_VALUE = 8192
        private const val MAX_TEXT = 32_768
        // Android rejects an intent near 1 MB; this leaves room for two-byte text and overhead.
        private const val MAX_SENT = 100_000
        private const val TOO_LONG = "This is too much text to send. Shorten it to $MAX_SENT characters."
        private const val TOO_MANY_FIELDS = "This asks for too many values. Use up to ${TemplateEngine.MAX_ARGUMENTS} arguments and ${TemplateEngine.MAX_CHOICES} choices."
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        private val CLASS = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
        private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
        private val KEYS = setOf("action", "package", "activity", "shortcutId", "shortcutLabel", "intentAction", "data", "text", "confirm", "extras")

        private fun fields(value: JSONObject, expected: Set<String>) =
            require(value.keys().asSequence().toSet() == expected) { "Unexpected or missing custom command fields" }
        private fun string(value: JSONObject, key: String): String =
            requireNotNull(value.get(key) as? String) { "Invalid custom command $key" }

        fun decode(value: JSONObject): CustomSpec {
            fields(value, KEYS)
            val action = requireNotNull(CustomAction.entries.firstOrNull { it.name == string(value, "action") }) { "Unknown custom command action" }
            val confirm = value.get("confirm")
            require(confirm == 0 || confirm == 1) { "Invalid custom command confirmation" }
            val extras = value.getJSONArray("extras")
            require(extras.length() <= MAX_EXTRAS) { "Too many extras" }
            return CustomSpec(action, string(value, "package"), string(value, "activity"), string(value, "shortcutId"),
                string(value, "shortcutLabel"), string(value, "intentAction"), string(value, "data"), string(value, "text"),
                (0 until extras.length()).map { index ->
                    val extra = extras.getJSONObject(index)
                    fields(extra, setOf("name", "type", "value"))
                    CustomExtra(string(extra, "name"), requireNotNull(ExtraType.entries.firstOrNull { it.name == string(extra, "type") }) { "Unknown extra type" }, string(extra, "value"))
                }, confirm == 1).relevant().also { it.validate() }
        }
    }
}

internal class CustomExpansion(val spec: CustomSpec, val arguments: List<TemplateEngine.Argument>, val missing: Set<String>,
                               val readsSelection: Boolean, val problem: String?) {
    val ready get() = missing.isEmpty() && problem == null
}

/** Spells out characters that hide or reorder text, so a review reads the way the command is stored. */
internal fun spellHidden(text: String, lines: Boolean = false): String = buildString {
    text.codePoints().forEach { c ->
        val hidden = when (Character.getType(c).toByte()) {
            // Persian, Indic scripts and emoji need the two joiners.
            Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR ->
                c != 0x200C && c != 0x200D && !(lines && (c == '\n'.code || c == '\t'.code))
            // Letters and marks that draw nothing.
            else -> c in BLANK || c in 0xE0100..0xE01EF
        }
        if (hidden) append("[U+%04X]".format(Locale.ROOT, c)) else appendCodePoint(c)
    }
}
/** Parts of at most [size] characters that together are the whole text, without cutting a character in two. */
internal fun pieces(text: String, size: Int): List<String> = buildList {
    var start = 0
    while (start < text.length) {
        var end = minOf(start + size, text.length)
        if (end < text.length && end - start > 1 && text[end - 1].isHighSurrogate() && text[end].isLowSurrogate()) end--
        add(text.substring(start, end)); start = end
    }
}
private val BLANK = setOf(0x034F, 0x115F, 0x1160, 0x17B4, 0x17B5, 0x180B, 0x180C, 0x180D, 0x180F, 0x2800, 0x3164, 0xFFA0)

internal fun SavedItem.customSpec(): CustomSpec? = runCatching { CustomSpec.decode(JSONObject(body)) }.getOrNull()

/** One use of a command. Everything it reads is captured when it opens, so what is shown is what is sent. */
internal class CustomSession(val item: SavedItem, spec: CustomSpec, private val capture: SnippetSession.Capture) {
    /** Only sent text is prose. An intent's values are addresses, searches and names. */
    val prose = spec.action == CustomAction.SEND
    val values = mutableStateMapOf<String, String>()
    var selection by mutableStateOf("")
    var failure by mutableStateOf<String?>(null)
    var clipboardIsEmpty = false; private set
    private val uuids = ArrayList<String>()
    val expansion: CustomExpansion by derivedStateOf {
        var used = 0
        spec.expand(values.toMap()) { encode ->
            TemplateEngine.Context({ offset -> capture.clipboard.getOrElse(offset) { "" }.also { if (it.isBlank()) clipboardIsEmpty = true } }, selection, capture.now, capture.locale, {
                if (used == uuids.size) uuids += UUID.randomUUID().toString()
                uuids[used++]
            }, capture.timePattern, capture.dateTimePattern, encode)
        }
    }
    val arguments = expansion.arguments
    val readsSelection = expansion.readsSelection
    val asksFirst = spec.confirm || arguments.isNotEmpty() || readsSelection || clipboardIsEmpty || expansion.problem != null

    init { arguments.filter { it.required && it.options.isNotEmpty() }.forEach { values[it.name] = it.default ?: it.options.first() } }
    fun set(name: String, value: String) { failure = null; if (value.isEmpty()) values.remove(name) else values[name] = value }
    /** A choice may be empty text, which is a value here and not a cleared field. */
    fun choose(name: String, option: String) { failure = null; values[name] = option }
}

internal class ExtraDraft(extra: CustomExtra = CustomExtra("", ExtraType.TEXT, "")) {
    var name by mutableStateOf(extra.name)
    var type by mutableStateOf(extra.type)
    var value by mutableStateOf(extra.value)
}

internal class CustomDraft(val id: String? = null, title: String = "", spec: CustomSpec = CustomSpec(CustomAction.APP)) {
    var title by mutableStateOf(title)
    var action by mutableStateOf(spec.action); private set
    var packageName by mutableStateOf(spec.packageName)
    var className by mutableStateOf(spec.className)
    var shortcutId by mutableStateOf(spec.shortcutId)
    var shortcutLabel by mutableStateOf(spec.shortcutLabel)
    var intentAction by mutableStateOf(spec.intentAction)
    var data by mutableStateOf(spec.data)
    var text by mutableStateOf(spec.text)
    val extras = spec.extras.map(::ExtraDraft).toMutableStateList()
    var confirm by mutableStateOf(spec.confirm)
    var picking by mutableStateOf(false)

    fun choose(next: CustomAction) {
        if (next == action) return
        action = next; packageName = ""; className = ""; shortcutId = ""; shortcutLabel = ""
    }
    fun spec() = CustomSpec(action, packageName.trim(), className.trim(), shortcutId, shortcutLabel, intentAction.trim(), data.trim(), text,
        extras.map { CustomExtra(it.name.trim(), it.type, it.value) }, confirm).relevant()
}

/**
 * The saved library. Which commands are on is kept apart from the commands and is never exported,
 * so no backup can turn one on.
 */
internal class CustomCommands(private val prefs: SharedPreferences) {
    var items by mutableStateOf(read()); private set
    private var enabled by mutableStateOf(readEnabled())
    var draft by mutableStateOf<CustomDraft?>(null)
    var session by mutableStateOf<CustomSession?>(null)
    var review by mutableStateOf<SavedItem?>(null)

    fun isEnabled(id: String) = id in enabled
    fun close() { draft = null; session = null; review = null }
    fun reload(key: String?) {
        if (writing) return
        if (key == null || key == ITEMS) items = read()
        if (key == null || key == ENABLED) enabled = readEnabled()
    }
    fun commands(): List<Command> = items.map {
        val on = isEnabled(it.id)
        Command(it.id, it.title, if (on) "Custom command" else "Off", Kind.CUSTOM, "terminal", payload = if (on) "" else OFF)
    }

    /** An open draft is saved once: a second tap or key can arrive before its editor is gone. */
    fun saveOpen(draft: CustomDraft): SavedItem? = if (this.draft !== draft) null else save(draft).also { this.draft = null }
    fun save(draft: CustomDraft): SavedItem {
        requireIdle()
        require(draft.id == null || items.any { it.id == draft.id }) { "This command was deleted. Copy what you need, then create a new one." }
        val item = SavedItem(draft.id ?: "$ITEMS:${UUID.randomUUID()}", draft.title.trim(), draft.spec().also { it.validate() }.encode().toString())
        validateTitle(item.title)
        val next = listOf(item) + items.filter { it.id != item.id }
        require(next.size <= MAX_COUNT) { "Delete a custom command first. Droidcast keeps up to $MAX_COUNT." }
        // A new command is the user's own work. Editing keeps a command off until it is turned on.
        write(next, if (draft.id == null) enabled + item.id else enabled)
        return item
    }
    /** Turns on exactly the version that was reviewed. */
    fun enable(reviewed: SavedItem) {
        requireIdle()
        require(reviewed in items) { "This command changed. Close this and review it again." }
        switch(enabled + reviewed.id)
    }
    /** Allowed during a restore, because it can only stop something. It leaves the commands to the restore, which may have to put them back. */
    fun disable(id: String) = switch(enabled - id)
    fun remove(id: String) {
        if (items.none { it.id == id }) return
        requireIdle()
        write(items.filter { it.id != id }, enabled - id)
    }

    /** A merge keeps existing commands as they are; anything the backup brings in arrives off. */
    fun restored(next: List<SavedItem>, policy: RestorePolicy): Map<String, Any> = mapOf(ITEMS to encode(next),
        ENABLED to if (policy == RestorePolicy.MERGE) enabled intersect items.map { it.id }.toSet() else emptySet<String>())

    private fun requireIdle() = require(!PalettePreferences.restoring) { WAIT }
    private var writing = false
    private fun write(next: List<SavedItem>, on: Set<String>) { store(mapOf(ITEMS to encode(next), ENABLED to on)); items = next; enabled = on }
    private fun switch(on: Set<String>) { store(mapOf(ENABLED to on)); enabled = on }
    /** This library knows what it writes. Reading it back would parse every command again. */
    private fun store(values: Map<String, Any>) { writing = true; try { PalettePreferences.write(prefs, values) } finally { writing = false } }
    private fun encode(items: List<SavedItem>): String = JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body)) }
    }.toString()
    private fun read(): List<SavedItem> = runCatching {
        val array = JSONArray(prefs.getString(ITEMS, "[]"))
        (0 until array.length()).map { array.getJSONObject(it).let { o -> SavedItem(o.getString("id"), o.getString("title"), o.getString("body")) } }
    }.getOrDefault(emptyList())
    private fun readEnabled(): Set<String> = prefs.getStringSet(ENABLED, emptySet())!!.toSet()

    companion object {
        const val OFF = "off"
        const val WAIT = "Wait for the backup to finish"
        const val CATEGORY = "Custom commands"
        private const val ITEMS = "custom"
        private const val ENABLED = "customEnabled"
        private const val MAX_COUNT = 2000
        private fun validateTitle(title: String) {
            require(title.isNotBlank()) { "Give it a name first" }
            require(title.length <= 512) { "Use a name of up to 512 characters" }
        }

        fun encodeBackup(items: List<SavedItem>): JSONArray = JSONArray().also { array ->
            items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("command", JSONObject(it.body))) }
        }
        fun decodeBackup(array: JSONArray): List<SavedItem> {
            require(array.length() <= MAX_COUNT) { "Too many custom commands" }
            return (0 until array.length()).map { index ->
                val entry = array.getJSONObject(index)
                require(entry.keys().asSequence().toSet() == setOf("id", "title", "command")) { "Unexpected or missing custom command fields" }
                val id = entry.get("id"); val title = entry.get("title")
                require(id is String && Regex("$ITEMS:[A-Za-z0-9_-]{1,80}").matches(id) && title is String) { "Invalid custom command" }
                validateTitle(title)
                SavedItem(id, title, CustomSpec.decode(entry.getJSONObject("command")).encode().toString())
            }.also { require(it.map(SavedItem::id).distinct().size == it.size) { "Duplicate custom commands" } }
        }
    }
}

/** The only way a command runs, whether it came from a row, a pin, an alias or a keyboard shortcut. */
internal class CustomCommandRunner(private val activity: MainActivity) {
    private val store get() = activity.store
    private val library get() = store.custom

    private fun show(dialog: String) { store.focusEpoch++; store.dialog = dialog }
    fun open(id: String) {
        library.close()
        val item = library.items.firstOrNull { it.id == id } ?: run { store.message = "This command was removed"; return }
        val spec = item.customSpec() ?: run { store.message = "This command can't be read. Delete it and create it again."; return }
        if (!library.isEnabled(id)) { library.review = item; show("custom-review"); return }
        val session = CustomSession(item, spec, SnippetSession.capture(activity, store.clips))
        library.session = session
        if (session.asksFirst) show("custom-run") else run()
    }
    fun run() {
        val session = library.session ?: return
        val expansion = session.expansion
        if (activity.isFinishing || !expansion.ready) return
        val failure = if (session.item !in library.items || !library.isEnabled(session.item.id)) "This command changed or was turned off. Open it again."
            else launch(expansion.spec)
        session.failure = failure
        if (failure == null) { store.used(session.item.id); activity.finish() }
        else if (store.dialog != "custom-run") show("custom-run")
    }

    private fun launch(spec: CustomSpec): String? = try {
        if (spec.action == CustomAction.SHORTCUT) {
            val launcher = activity.getSystemService(LauncherApps::class.java)
            if (!launcher.hasShortcutHostPermission()) SHORTCUT_ACCESS
            else { launcher.startShortcut(spec.packageName, spec.shortcutId, null, null, Process.myUserHandle()); null }
        } else { activity.startActivity(spec.intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null }
    } catch (error: RuntimeException) { explain(spec, error) }

    private fun explain(spec: CustomSpec, error: RuntimeException): String {
        val packages = activity.packageManager
        val name = spec.packageName
        if (name.isNotEmpty()) {
            try { packages.getApplicationInfo(name, 0) }
            catch (_: PackageManager.NameNotFoundException) { return "$name isn't installed, or Android hides it from Droidcast." }
        }
        if (spec.className.isNotEmpty()) {
            val target = try { packages.getActivityInfo(ComponentName(name, spec.className), 0) }
                catch (_: PackageManager.NameNotFoundException) { return "$name has no activity called ${spec.className}." }
            if (!target.exported) return "$name doesn't let other apps open ${spec.className}."
            val permission = target.permission
            if (permission != null && activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
                return "Opening this needs the permission $permission, which Droidcast doesn't have."
        }
        return when {
            error is SecurityException -> "Android blocked this. The action needs a permission Droidcast doesn't have, or the app doesn't allow it."
            error !is ActivityNotFoundException -> "Android could not start this command."
            spec.action == CustomAction.SHORTCUT -> "This app shortcut is no longer available. Edit the command to choose another."
            name.isNotEmpty() -> "$name can't handle this action."
            else -> "No installed app can handle this action."
        }
    }

    companion object {
        /** Android gives them to the digital assistant since version 9. */
        val SHORTCUT_ACCESS = if (Build.VERSION.SDK_INT < 28) "Before Android 9, only your home app can see app shortcuts. Choose another action."
            else "Android shows app shortcuts only to your home app or digital assistant. Choose Droidcast as the assistant in Preferences, then try again."
    }
}

/** Only an activity launch: no broadcasts, no services and no URI permission flags. */
internal fun CustomSpec.intent(): Intent = when (action) {
    CustomAction.APP -> Intent.makeMainActivity(ComponentName(packageName, className))
    CustomAction.SEND -> Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text).let {
        if (packageName.isEmpty()) Intent.createChooser(it, null) else it.setPackage(packageName)
    }
    CustomAction.INTENT -> Intent().also { intent ->
        if (intentAction.isNotEmpty()) intent.action = intentAction
        if (data.isNotEmpty()) intent.data = Uri.parse(data).normalizeScheme()
        if (className.isNotEmpty()) intent.setClassName(packageName, className) else if (packageName.isNotEmpty()) intent.setPackage(packageName)
        extras.forEach { extra ->
            when (val value = extra.parsed()) {
                is Int -> intent.putExtra(extra.name, value)
                is Long -> intent.putExtra(extra.name, value)
                is Float -> intent.putExtra(extra.name, value)
                is Double -> intent.putExtra(extra.name, value)
                is Boolean -> intent.putExtra(extra.name, value)
                else -> intent.putExtra(extra.name, value as String)
            }
        }
    }
    CustomAction.SHORTCUT -> error("App shortcuts start through LauncherApps")
}
