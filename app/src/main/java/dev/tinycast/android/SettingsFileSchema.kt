package dev.tinycast.android

import android.view.KeyEvent

/** Where a value sits in the file, such as `emoji` → `gridColumns`. */
internal typealias SettingsPath = List<String>
/** Every mirrored value in its one canonical form, so two sides can be compared. A missing record field means "not set". */
internal typealias MirroredSettings = Map<SettingsPath, Json>

internal data class FileIssue(val line: Int, val key: String, val said: KeptText) {
    val message get() = said.text
    /** The whole issue in one line. */
    val summary get() = if (line > 0) KeptText(R.string.backup_line, line, key, said) else KeptText(R.string.backup_names_a_problem, key, said)
}
/** [unusable] means the file's value can't be used. */
internal data class SettingChange(val key: String, private val mine: Json?, private val theirs: Json?, private val unusable: Boolean = false) {
    val app get() = SettingsFileSchema.show(mine)
    val file get() = SettingsFileSchema.show(theirs).let { if (unusable) tr(R.string.backup_cant_be_used, it) else it }
}
internal enum class SettingsSide { APP, FILE }

/** The settings Droidcast stores, including entries for the user's own items, which never reach the file. */
internal data class AppSettings(
    val shortcuts: Map<String, KeyChord> = emptyMap(), val pins: Set<String> = emptySet(),
    val aliases: Map<String, String> = emptyMap(), val emojiFavorites: List<String> = emptyList(), val emojiColumns: Int? = null
) {
    fun mirrored(): MirroredSettings = buildMap {
        put(SettingsFileSchema.LAUNCHER_SHORTCUT, shortcuts[ShortcutRules.PALETTE]?.let { Json.Text(ChordSpelling.write(it)) } ?: Json.NULL)
        put(SettingsFileSchema.PINS, SettingsFileSchema.texts(pins.filter { SettingsFileSchema.recordPath(it) != null }.sorted()))
        (shortcuts.keys + aliases.keys).sorted().forEach { id ->
            val record = SettingsFileSchema.recordPath(id) ?: return@forEach
            shortcuts[id]?.let { put(record + "shortcut", Json.Text(ChordSpelling.write(it))) }
            aliases[id]?.let { put(record + "alias", if (it.isEmpty()) Json.NULL else Json.Text(it)) }
        }
        put(SettingsFileSchema.GRID, emojiColumns?.let { Json.Number(it.toString()) } ?: Json.Text(SettingsFileSchema.AUTOMATIC))
        put(SettingsFileSchema.FAVORITES, SettingsFileSchema.texts(emojiFavorites))
    }

    /** Takes the mirrored values and keeps everything the file does not carry. */
    fun with(values: MirroredSettings): AppSettings {
        val records = values.filterKeys { it.size == 4 }.entries.associate { (path, value) ->
            (SettingsFileSchema.records.getValue(path.take(2)) + path[2] to path[3]) to (value as? Json.Text)?.value.orEmpty()
        }
        fun fields(name: String) = records.filterKeys { it.second == name }.mapKeys { it.key.first }
        fun texts(path: SettingsPath) = (values.getValue(path) as Json.Items).values.map { (it as Json.Text).value }
        val palette = (values.getValue(SettingsFileSchema.LAUNCHER_SHORTCUT) as? Json.Text)?.let { mapOf(ShortcutRules.PALETTE to it.value) }.orEmpty()
        fun local(id: String) = SettingsFileSchema.recordPath(id) == null && id != ShortcutRules.PALETTE
        return AppSettings(
            shortcuts.filterKeys(::local) + (palette + fields("shortcut")).mapValues { ChordSpelling.read(it.value)!! },
            pins.filter(::local).toSet() + texts(SettingsFileSchema.PINS),
            aliases.filterKeys(::local) + fields("alias"),
            texts(SettingsFileSchema.FAVORITES), (values.getValue(SettingsFileSchema.GRID) as? Json.Number)?.raw?.toInt()
        )
    }
}

/**
 * The keys of the file. Names and record shapes follow Tinycast's settings.json where Droidcast has the same setting.
 * This is an allowlist: a setting is mirrored only when it is listed here.
 */
internal object SettingsFileSchema {
    val LAUNCHER_SHORTCUT = listOf("general", "launcherShortcut")
    val PINS = listOf("launcher", "pins")
    val GRID = listOf("emoji", "gridColumns")
    val FAVORITES = listOf("emoji", "favorites")
    const val AUTOMATIC = "automatic"
    /** Record maps and the command ID prefix each one leaves out. */
    val records = linkedMapOf(listOf("commands", "builtIn") to "", listOf("systemSettings", "panes") to "system:",
        listOf("systemActions", "actions") to SystemActions.PREFIX, listOf("applications", "apps") to "app:")
    private val fixed = listOf(LAUNCHER_SHORTCUT, PINS, GRID, FAVORITES)
    private val sections = listOf("general", "launcher", "commands", "systemSettings", "systemActions", "applications", "emoji")
    private const val MAX_ENTRIES = 5000
    private val builtIn = Regex("[a-z0-9][a-z0-9-]{0,127}")
    private val alias = Regex("[a-z][a-z0-9_-]{0,23}")
    private val emoji = Regex("[a-z0-9][a-z0-9_-]{0,127}")

    fun texts(values: List<String>) = Json.Items(values.map(Json::Text))

    /** Null for notes, clips, snippets, quicklinks, files, extensions and anything else that is not a plain command. */
    fun recordPath(id: String): SettingsPath? {
        if (!ShortcutRules.targetAllowed(id)) return null
        val (map, prefix) = records.entries.firstOrNull { it.value.isNotEmpty() && id.startsWith(it.value) && id.length > it.value.length }
            ?: records.entries.first().takeIf { builtIn.matches(id) } ?: return null
        return map + id.removePrefix(prefix)
    }

    class Contents(val root: Json.Object, val values: MirroredSettings, val unusable: Map<SettingsPath, Json>, val issues: List<FileIssue>)

    /** A key the file leaves out, or holds a bad value for, keeps the value from [base]. */
    fun read(root: Json.Object, base: MirroredSettings, knownCommands: Set<String>): Contents {
        val values = base.toMutableMap()
        val unusable = mutableMapOf<SettingsPath, Json>()
        val issues = mutableListOf<FileIssue>()
        fun note(node: Json, path: SettingsPath, message: KeptText) { issues += FileIssue(node.line, path.joinToString("."), message) }
        fun reject(node: Json, path: SettingsPath, message: KeptText) { unusable[path] = node; note(node, path, message) }
        fun unknownCommand(node: Json, path: SettingsPath, id: String) {
            if (!id.startsWith("app:") && id !in knownCommands) note(node, path, KeptText(R.string.backup_droidcast_has_no_command_called_the_entry_is, id))
        }
        fun list(node: Json, path: SettingsPath, check: (String) -> KeptText?): List<String>? {
            val items = (node as? Json.Items)?.values ?: run { reject(node, path, KeptText(R.string.backup_use_a_list_such_as_calculator)); return null }
            if (items.size > MAX_ENTRIES) throw SettingsFileError(KeptText(R.string.backup_line_has_more_than_entries, node.line, path.joinToString("."), MAX_ENTRIES))
            val found = linkedSetOf<String>()
            items.forEach { item ->
                val text = (item as? Json.Text)?.value
                val problem = when { text == null -> KeptText(R.string.backup_use_text_in_double_quotes); text in found -> KeptText(R.string.backup_is_listed_twice, text); else -> check(text) }
                if (problem == null) found += text!! else { unusable[path] = node; note(item, path, problem) }
            }
            return found.toList()
        }
        fun shortcut(node: Json, path: SettingsPath): Json? {
            if (node == Json.NULL) return Json.NULL
            val chord = (node as? Json.Text)?.let { ChordSpelling.read(it.value) }
                ?: run { reject(node, path, KeptText(R.string.backup_write_a_shortcut_like_ctrl_alt_c_or_double)); return null }
            ShortcutRules.problem(chord)?.let { reject(node, path, KeptText(R.string.backup_sentence, it)); return null }
            return Json.Text(ChordSpelling.write(chord))
        }
        fun record(node: Json, path: SettingsPath) {
            val shortcutPath = path + "shortcut"; val aliasPath = path + "alias"
            val fields = (node as? Json.Object)?.members ?: run { reject(node, path, KeptText(R.string.backup_use_with_a_shortcut_or_an_alias_inside)); return }
            fields.forEach { (name, field) ->
                when (name) {
                    "shortcut" -> shortcut(field, shortcutPath)?.let { if (it == Json.NULL) values -= shortcutPath else values[shortcutPath] = it }
                    "alias" -> {
                        val text = if (field == Json.NULL) "" else (field as? Json.Text)?.value
                        if (text == null || (text.isNotEmpty() && !alias.matches(text)))
                            reject(field, aliasPath, KeptText(R.string.backup_use_one_lowercase_word_of_up_to_24_letters))
                        else values[aliasPath] = if (text.isEmpty()) Json.NULL else Json.Text(text)
                    }
                    else -> note(field, path + name, KeptText(R.string.backup_droidcast_doesnt_know_this_setting_it_is))
                }
            }
        }
        fun entry(node: Json, path: SettingsPath) {
            val prefix = records[path]
            when {
                path == LAUNCHER_SHORTCUT -> shortcut(node, path)?.let { values[path] = it }
                path == PINS -> list(node, path) { id ->
                    if (recordPath(id) == null) KeptText(R.string.backup_cant_be_pinned_from_this_file_only_commands, id.take(80)) else null
                }?.let { ids ->
                    values[path] = texts(ids.sorted())
                    (node as Json.Items).values.forEach { item -> (item as? Json.Text)?.value?.takeIf(ids::contains)?.let { unknownCommand(item, path, it) } }
                }
                path == GRID -> {
                    val columns = (node as? Json.Number)?.raw?.toIntOrNull()
                    if (node == Json.Text(AUTOMATIC)) values[path] = Json.Text(AUTOMATIC)
                    else if (columns != null && columns in 1..10) values[path] = Json.Number(columns.toString())
                    else reject(node, path, KeptText(R.string.backup_use_a_number_from_1_to_10_or_automatic))
                }
                path == FAVORITES -> list(node, path) { if (emoji.matches(it)) null else KeptText(R.string.backup_is_not_an_emoji_name, it.take(80)) }
                    ?.let { values[path] = texts(it) }
                prefix != null -> {
                    val entries = (node as? Json.Object)?.members ?: run { reject(node, path, KeptText(R.string.backup_use_with_one_entry_for_each_command)); return }
                    if (entries.size > MAX_ENTRIES) throw SettingsFileError(KeptText(R.string.backup_line_has_more_than_entries, node.line, path.joinToString("."), MAX_ENTRIES))
                    // A record left out has no shortcut and no alias of its own.
                    values.keys.removeAll { it.size == 4 && it.take(2) == path && it[2] !in entries }
                    entries.forEach { (name, value) ->
                        val id = prefix + name
                        if (recordPath(id) != path + name) note(value, path + name.take(80), KeptText(R.string.backup_this_is_not_a_command_droidcast_keeps_in))
                        else { unknownCommand(value, path + name, id); record(value, path + name) }
                    }
                }
                else -> note(node, path.map { it.take(80) }, KeptText(R.string.backup_droidcast_doesnt_know_this_setting_it_is))
            }
        }
        root.members.forEach { (section, node) ->
            when {
                section !in sections -> note(node, listOf(section.take(80)), KeptText(R.string.backup_droidcast_doesnt_know_this_setting_it_is))
                node !is Json.Object -> reject(node, listOf(section), KeptText(R.string.backup_use_with_settings_inside))
                else -> node.members.forEach { (name, value) -> entry(value, listOf(section, name)) }
            }
        }
        return Contents(root, values, unusable, issues)
    }

    /** Changes only the paths that differ, so unknown keys and unused values stay in the file. Edits [root] in place. */
    fun write(root: Json.Object, from: MirroredSettings, to: MirroredSettings): String {
        fun child(parent: Json.Object, name: String) = parent.members[name] as? Json.Object ?: Json.Object().also { parent.members[name] = it }
        fun at(path: SettingsPath) = path.fold(root, ::child)
        // A record left out of a map means "none", so a map the file lacks has to be written whole.
        val absent = records.keys.filter { (root.members[it[0]] as? Json.Object)?.members?.get(it[1]) !is Json.Object }
        if (root.members.isEmpty()) { sections.forEach { child(root, it) }; records.keys.forEach(::at) }
        val differing = (from.keys + to.keys).filter { from[it] != to[it] }
        val whole = differing.filter { it.size == 4 }.map { it.take(2) }.toSet().intersect(absent.toSet())
        val changed = (differing + to.keys.filter { it.size == 4 && it.take(2) in whole }).distinct()
        changed.forEach { path ->
            val value = to[path]
            if (value != null) at(path.dropLast(1)).members[path.last()] = value else at(path.dropLast(1)).members.remove(path.last())
        }
        changed.filter { it.size == 4 }.map { it.dropLast(1) }.distinct().forEach { path ->
            val fields = at(path).members
            // A field left out means "unchanged" to another reader, so an unset shortcut is written as null.
            if (fields.all { it.key == "shortcut" && it.value == Json.NULL }) at(path.dropLast(1)).members.remove(path.last())
            else if ("shortcut" !in fields) {
                val rest = LinkedHashMap(fields)
                fields.clear(); fields["shortcut"] = to[path + "shortcut"] ?: Json.NULL; fields.putAll(rest)
            }
        }
        return SettingsFileFormat.print(root)
    }
    fun write(values: MirroredSettings) = write(Json.Object(), emptyMap(), values)

    fun show(value: Json?): String = when (value) {
        null -> tr(R.string.backup_not_set)
        Json.NULL -> tr(R.string.none)
        is Json.Text -> value.value
        is Json.Items -> value.values.joinToString(", ") { show(it) }.ifEmpty { tr(R.string.empty) }
        else -> SettingsFileFormat.print(value).trim()
    }.let { if (it.length > 200) it.take(200) + "…" else it }

    fun changes(from: MirroredSettings, to: MirroredSettings): List<SettingChange> =
        (from.keys + to.keys).filter { from[it] != to[it] }.map { SettingChange(it.joinToString("."), from[it], to[it]) }
}

/** Shortcuts as typed text, after Tinycast's HotKeySpelling. Android's Alt and Meta stand in for Option and Command. */
internal object ChordSpelling {
    private const val DOUBLE_TAP = "double-tap "
    private val written = listOf("ctrl" to ShortcutRules.CTRL, "alt" to ShortcutRules.ALT, "shift" to ShortcutRules.SHIFT, "meta" to ShortcutRules.META)
    private val modifiers = written.toMap() + mapOf("control" to ShortcutRules.CTRL, "option" to ShortcutRules.ALT, "opt" to ShortcutRules.ALT,
        "cmd" to ShortcutRules.META, "command" to ShortcutRules.META)
    private val names: Map<Int, String> = buildMap {
        ('a'..'z').forEachIndexed { i, c -> put(KeyEvent.KEYCODE_A + i, c.toString()) }
        (0..9).forEach { put(KeyEvent.KEYCODE_0 + it, it.toString()) }
        (1..12).forEach { put(KeyEvent.KEYCODE_F1 + it - 1, "f$it") }
        "`-=[]\\;'/".forEachIndexed { i, c -> put(KeyEvent.KEYCODE_GRAVE + i, c.toString()) }
        put(KeyEvent.KEYCODE_COMMA, ","); put(KeyEvent.KEYCODE_PERIOD, ".")
        put(KeyEvent.KEYCODE_SPACE, "space"); put(KeyEvent.KEYCODE_TAB, "tab"); put(KeyEvent.KEYCODE_ESCAPE, "escape")
        put(KeyEvent.KEYCODE_ENTER, "enter"); put(KeyEvent.KEYCODE_NUMPAD_ENTER, "keypad-enter")
        put(KeyEvent.KEYCODE_DEL, "backspace"); put(KeyEvent.KEYCODE_FORWARD_DEL, "delete")
        put(KeyEvent.KEYCODE_MOVE_HOME, "home"); put(KeyEvent.KEYCODE_MOVE_END, "end")
        put(KeyEvent.KEYCODE_PAGE_UP, "page-up"); put(KeyEvent.KEYCODE_PAGE_DOWN, "page-down")
        put(KeyEvent.KEYCODE_DPAD_UP, "up"); put(KeyEvent.KEYCODE_DPAD_DOWN, "down")
        put(KeyEvent.KEYCODE_DPAD_LEFT, "left"); put(KeyEvent.KEYCODE_DPAD_RIGHT, "right")
    }
    private val keys = names.entries.associate { it.value to it.key }

    fun write(chord: KeyChord): String {
        if (chord.trigger == ShortcutTrigger.DOUBLE_TAP) {
            val side = if (chord.side == ModifierSide.ANY) "" else chord.side.name.lowercase() + " "
            return DOUBLE_TAP + side + written.first { it.second == ShortcutRules.modifierFamily(chord.keyCode) }.first
        }
        return (written.filter { chord.modifiers and it.second != 0 }.map { it.first } + names.getValue(chord.keyCode)).joinToString("+")
    }
    /** Null when the text is not a shortcut. [ShortcutRules.error] still decides whether it is allowed. */
    fun read(text: String): KeyChord? {
        val spelled = text.trim().lowercase()
        if (spelled.startsWith(DOUBLE_TAP)) {
            val words = spelled.removePrefix(DOUBLE_TAP).split(' ').filter(String::isNotEmpty)
            val side = when (words.size) { 1 -> ModifierSide.ANY; 2 -> ModifierSide.entries.drop(1).find { it.name.lowercase() == words[0] }; else -> null } ?: return null
            return modifiers[words.last()]?.let { ShortcutRules.doubleTap(it, side) }
        }
        val parts = spelled.split('+').map(String::trim)
        val held = parts.dropLast(1).map { modifiers[it] ?: return null }
        return keys[parts.last()]?.let { KeyChord(it, held.fold(0, Int::or)) }
    }
}
