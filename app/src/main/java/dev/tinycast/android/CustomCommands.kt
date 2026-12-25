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
import androidx.annotation.StringRes
import androidx.compose.runtime.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

internal enum class CustomAction(@StringRes private val title: Int) {
    APP(R.string.custom_open_an_app), SHORTCUT(R.string.custom_open_an_app_shortcut), SEND(R.string.custom_send_text), INTENT(R.string.custom_start_an_intent);

    val label get() = tr(title)
}

internal enum class ExtraType(@StringRes private val title: Int) {
    TEXT(R.string.text), INT(R.string.custom_whole_number_int), LONG(R.string.custom_whole_number_long),
    FLOAT(R.string.custom_decimal_float), DOUBLE(R.string.custom_decimal_double), BOOLEAN(R.string.custom_true_or_false);

    val label get() = tr(title)
    fun problem(name: String): String = when (this) {
        INT, LONG -> tr(R.string.custom_needs_a_whole_number, name)
        BOOLEAN -> tr(R.string.custom_needs_true_or_false, name)
        else -> tr(R.string.custom_needs_a_number, name)
    }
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
    fun parsed(): Any = requireNotNull(type.parse(value)) { type.problem(name) }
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
            CustomAction.APP -> require(packageName.isNotEmpty() && className.isNotEmpty()) { tr(R.string.custom_choose_an_app_2) }
            CustomAction.SHORTCUT -> require(packageName.isNotEmpty() && shortcutId.isNotBlank()) { tr(R.string.custom_choose_an_app_shortcut_2) }
            CustomAction.SEND -> require(text.isNotBlank()) { tr(R.string.custom_add_the_text_to_send) }
            CustomAction.INTENT -> {
                require(className.isEmpty() || packageName.isNotEmpty()) { tr(R.string.custom_add_the_package_this_activity_belongs_to) }
                require(intentAction.isNotEmpty() || className.isNotEmpty()) { tr(R.string.custom_add_an_action_or_a_package_and_activity) }
            }
        }
        require(packageName.isEmpty() || (packageName.length <= 255 && PACKAGE.matches(packageName))) { tr(R.string.custom_package_names_look_like_com_example_app) }
        // Android lets an app open its own private screens, so this would bypass their protection.
        require(packageName != BuildConfig.APPLICATION_ID) { tr(R.string.custom_choose_another_app_a_command_cant_open) }
        require(className.isEmpty() || (className.length <= 512 && CLASS.matches(className))) { tr(R.string.custom_activity_names_look_like_com_example_app) }
        require(intentAction.length <= 255 && intentAction.none { it.isWhitespace() || it.isISOControl() }) { tr(R.string.custom_actions_look_like_android_intent_action_view) }
        require(shortcutId.length <= 1024 && shortcutLabel.length <= 512) { tr(R.string.custom_this_app_shortcut_cant_be_saved) }
        require(text.length <= MAX_TEXT) { tr(R.string.custom_use_up_to_characters_of_text, MAX_TEXT) }
        if (data.isNotEmpty()) {
            require(data.length <= MAX_VALUE) { tr(R.string.custom_use_up_to_characters_of_data, MAX_VALUE) }
            val scheme = SCHEME.find(data)?.groupValues?.get(1)
            requireNotNull(scheme) { tr(R.string.custom_start_the_data_with_a_fixed_scheme_such_as) }
            require(!scheme.equals("file", true)) { tr(R.string.custom_android_doesnt_let_apps_share_file_addresses) }
            // Android adds read access to the data of any send intent that carries text, even when Droidcast didn't ask for it.
            require(!scheme.equals("content", true) || !intentAction.startsWith(Intent.ACTION_SEND)) { tr(R.string.custom_a_send_action_cant_use_a_content_address) }
        }
        require(extras.size <= MAX_EXTRAS) { tr(R.string.custom_use_up_to_extras, MAX_EXTRAS) }
        require(extras.map { it.name }.distinct().size == extras.size) { tr(R.string.custom_give_each_extra_a_different_name) }
        extras.forEach {
            require(it.name.isNotBlank() && it.name.length <= 255) { tr(R.string.custom_give_each_extra_a_name) }
            require(it.value.length <= MAX_VALUE) { tr(R.string.custom_is_too_long_use_up_to_characters, it.name, MAX_VALUE) }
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

    fun details(appName: (String) -> String = { it }): List<CustomDetail> = buildList {
        fun add(id: String, label: String, value: String) = add(CustomDetail(id, label, value))
        add("Does", tr(R.string.custom_does), action.label)
        if (action == CustomAction.SHORTCUT) add("Shortcut", tr(R.string.custom_shortcut), "$shortcutLabel ($shortcutId)")
        if (intentAction.isNotEmpty()) add("Action", tr(R.string.custom_action), intentAction)
        if (packageName.isNotEmpty()) add("App", tr(R.string.custom_app), appName(packageName))
        else if (action == CustomAction.SEND) add("App", tr(R.string.custom_app), tr(R.string.custom_you_choose_each_time))
        if (className.isNotEmpty()) add("Activity", tr(R.string.custom_activity_class), className)
        if (data.isNotEmpty()) add("Data", tr(R.string.custom_data), data)
        if (text.isNotEmpty() || action == CustomAction.SEND) add("Text", tr(R.string.text), text)
        extras.forEach { add("Extra ${it.name}", tr(R.string.custom_extra, it.name, it.type.label), it.value) }
    }

    /** For lists of many commands, where one long value would hold up scrolling. */
    fun preview(): String = details().joinToString("\n") { spellHidden("${it.label}: ${pieces(it.value, 200).firstOrNull().orEmpty()}", lines = true) + if (it.value.length > 200) "…" else "" }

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
        private val TOO_LONG get() = tr(R.string.custom_this_is_too_much_text_to_send_shorten_it_to, MAX_SENT)
        val TOO_MANY_FIELDS get() = tr(R.string.custom_this_asks_for_too_many_values_use_up_to, TemplateEngine.MAX_ARGUMENTS, TemplateEngine.MAX_CHOICES)
        private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)*")
        private val CLASS = Regex("[A-Za-z_$][A-Za-z0-9_$]*(\\.[A-Za-z_$][A-Za-z0-9_$]*)*")
        private val SCHEME = Regex("^([A-Za-z][A-Za-z0-9+.-]*):")
        private val KEYS = setOf("action", "package", "activity", "shortcutId", "shortcutLabel", "intentAction", "data", "text", "confirm", "extras")

        private fun fields(value: JSONObject, expected: Set<String>) =
            require(value.keys().asSequence().toSet() == expected) { tr(R.string.custom_unexpected_or_missing_custom_command_fields) }
        private fun string(value: JSONObject, key: String): String =
            requireNotNull(value.get(key) as? String) { tr(R.string.custom_invalid_custom_command, key) }

        fun decode(value: JSONObject): CustomSpec {
            fields(value, KEYS)
            val action = requireNotNull(CustomAction.entries.firstOrNull { it.name == string(value, "action") }) { tr(R.string.custom_unknown_custom_command_action) }
            val confirm = value.get("confirm")
            require(confirm == 0 || confirm == 1) { tr(R.string.custom_invalid_custom_command_confirmation) }
            val extras = value.getJSONArray("extras")
            require(extras.length() <= MAX_EXTRAS) { tr(R.string.custom_too_many_extras) }
            return CustomSpec(action, string(value, "package"), string(value, "activity"), string(value, "shortcutId"),
                string(value, "shortcutLabel"), string(value, "intentAction"), string(value, "data"), string(value, "text"),
                (0 until extras.length()).map { index ->
                    val extra = extras.getJSONObject(index)
                    fields(extra, setOf("name", "type", "value"))
                    CustomExtra(string(extra, "name"), requireNotNull(ExtraType.entries.firstOrNull { it.name == string(extra, "type") }) { tr(R.string.custom_unknown_extra_type) }, string(extra, "value"))
                }, confirm == 1).relevant().also { it.validate() }
        }
    }
}

/** One row of a review. [id] is the same in every language. */
internal class CustomDetail(val id: String, val label: String, val value: String)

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
    /** Reads its text again when the language changes. */
    var failure by mutableStateOf<(() -> String)?>(null)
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
        Command(it.id, it.title, if (on) tr(R.string.custom_command) else tr(R.string.off), Kind.CUSTOM, "terminal", payload = if (on) "" else OFF)
    }

    /** An open draft is saved once: a second tap or key can arrive before its editor is gone. */
    fun saveOpen(draft: CustomDraft): SavedItem? = if (this.draft !== draft) null else save(draft).also { this.draft = null }
    fun save(draft: CustomDraft): SavedItem {
        requireIdle()
        require(draft.id == null || items.any { it.id == draft.id }) { tr(R.string.custom_this_command_was_deleted_copy_what_you_need) }
        val item = SavedItem(draft.id ?: "$ITEMS:${UUID.randomUUID()}", draft.title.trim(), draft.spec().also { it.validate() }.encode().toString())
        validateTitle(item.title)
        val next = listOf(item) + items.filter { it.id != item.id }
        require(next.size <= MAX_COUNT) { tr(R.string.custom_delete_a_custom_command_first_droidcast, MAX_COUNT) }
        // A new command is the user's own work. Editing keeps a command off until it is turned on.
        write(next, if (draft.id == null) enabled + item.id else enabled)
        return item
    }
    /** Turns on exactly the version that was reviewed. */
    fun enable(reviewed: SavedItem) {
        requireIdle()
        require(reviewed in items) { tr(R.string.custom_this_command_changed_close_this_and_review) }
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

    private fun requireIdle() = require(!PalettePreferences.restoring) { tr(R.string.custom_wait_for_the_backup_to_finish) }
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
        const val CATEGORY = "Custom commands"
        private const val ITEMS = "custom"
        private const val ENABLED = "customEnabled"
        private const val MAX_COUNT = 2000
        private fun validateTitle(title: String) {
            require(title.isNotBlank()) { tr(R.string.commands_give_it_a_name_first) }
            require(title.length <= 512) { tr(R.string.custom_use_a_name_of_up_to_512_characters) }
        }

        fun encodeBackup(items: List<SavedItem>): JSONArray = JSONArray().also { array ->
            items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("command", JSONObject(it.body))) }
        }
        fun decodeBackup(array: JSONArray): List<SavedItem> {
            require(array.length() <= MAX_COUNT) { tr(R.string.custom_too_many_custom_commands) }
            return (0 until array.length()).map { index ->
                val entry = array.getJSONObject(index)
                require(entry.keys().asSequence().toSet() == setOf("id", "title", "command")) { tr(R.string.custom_unexpected_or_missing_custom_command_fields) }
                val id = entry.get("id"); val title = entry.get("title")
                require(id is String && Regex("$ITEMS:[A-Za-z0-9_-]{1,80}").matches(id) && title is String) { tr(R.string.custom_invalid_custom_command_2) }
                validateTitle(title)
                SavedItem(id, title, CustomSpec.decode(entry.getJSONObject("command")).encode().toString())
            }.also { require(it.map(SavedItem::id).distinct().size == it.size) { tr(R.string.custom_duplicate_custom_commands) } }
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
        val item = library.items.firstOrNull { it.id == id } ?: run { store.message = tr(R.string.custom_this_command_was_removed); return }
        val spec = item.customSpec() ?: run { store.message = tr(R.string.custom_this_command_cant_be_read_delete_it_and); return }
        if (!library.isEnabled(id)) { library.review = item; show("custom-review"); return }
        val session = CustomSession(item, spec, SnippetSession.capture(activity, store.clips))
        library.session = session
        if (session.asksFirst) show("custom-run") else run()
    }
    fun run() {
        val session = library.session ?: return
        val expansion = session.expansion
        if (activity.isFinishing || !expansion.ready) return
        val failure: (() -> String)? = if (session.item !in library.items || !library.isEnabled(session.item.id)) ({ tr(R.string.custom_this_command_changed_or_was_turned_off_open) })
            else launch(expansion.spec)
        session.failure = failure
        if (failure == null) { store.used(session.item.id); activity.finish() }
        else if (store.dialog != "custom-run") show("custom-run")
    }

    private fun launch(spec: CustomSpec): (() -> String)? = try {
        if (spec.action == CustomAction.SHORTCUT) {
            val launcher = activity.getSystemService(LauncherApps::class.java)
            if (!launcher.hasShortcutHostPermission()) ({ SHORTCUT_ACCESS })
            else { launcher.startShortcut(spec.packageName, spec.shortcutId, null, null, Process.myUserHandle()); null }
        } else { activity.startActivity(spec.intent().addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null }
    } catch (error: RuntimeException) { explain(spec, error) }

    private fun explain(spec: CustomSpec, error: RuntimeException): () -> String {
        val packages = activity.packageManager
        val name = spec.packageName
        if (name.isNotEmpty()) {
            try { packages.getApplicationInfo(name, 0) }
            catch (_: PackageManager.NameNotFoundException) { return { tr(R.string.custom_isnt_installed_or_android_hides_it_from, name) } }
        }
        if (spec.className.isNotEmpty()) {
            val target = try { packages.getActivityInfo(ComponentName(name, spec.className), 0) }
                catch (_: PackageManager.NameNotFoundException) { return { tr(R.string.custom_has_no_activity_called, name, spec.className) } }
            if (!target.exported) return { tr(R.string.custom_doesnt_let_other_apps_open, name, spec.className) }
            val permission = target.permission
            if (permission != null && activity.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED)
                return { tr(R.string.custom_opening_this_needs_the_permission_which, permission) }
        }
        return { when {
            error is SecurityException -> tr(R.string.custom_android_blocked_this_the_action_needs_a)
            error !is ActivityNotFoundException -> tr(R.string.custom_android_could_not_start_this_command)
            spec.action == CustomAction.SHORTCUT -> tr(R.string.custom_this_app_shortcut_is_no_longer_available)
            name.isNotEmpty() -> tr(R.string.custom_cant_handle_this_action, name)
            else -> tr(R.string.custom_no_installed_app_can_handle_this_action)
        } }
    }

    companion object {
        /** Android gives them to the digital assistant since version 9. */
        val SHORTCUT_ACCESS get() = if (Build.VERSION.SDK_INT < 28) tr(R.string.custom_before_android_9_only_your_home_app_can)
            else tr(R.string.custom_android_shows_app_shortcuts_only_to_your)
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
