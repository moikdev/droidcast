package dev.tinycast.android

import androidx.annotation.StringRes
import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

enum class BackupCategory(@StringRes val title: Int) {
    NOTES(R.string.notes), LINKS(R.string.quicklinks), CLIPS(R.string.saved_clips), SNIPPETS(R.string.snippets), PREFERENCES(R.string.backup_pins_and_aliases), LEARNING(R.string.backup_usage_ranking), SHORTCUTS(R.string.keyboard_shortcuts), EMOJI(R.string.backup_emoji_favorites_and_grid), CUSTOM(R.string.custom_commands),
    CALCULATIONS(R.string.backup_calculator_history), FILE_RULES(R.string.backup_file_search_rules), AI(R.string.backup_ai_actions_presets_and_instructions);

    val label: String get() = tr(title)
}

data class PortableEmojiSettings(val favorites: List<String> = emptyList(), val gridColumns: Int? = null)

data class BackupData(
    val notes: List<SavedItem> = emptyList(), val links: List<SavedItem> = emptyList(),
    val clips: List<SavedItem> = emptyList(), val pins: Set<String> = emptySet(),
    val aliases: Map<String, String> = emptyMap(), val usage: Map<String, Int> = emptyMap(), val shortcuts: ShortcutConfiguration = ShortcutConfiguration(),
    val emoji: PortableEmojiSettings = PortableEmojiSettings(), val snippets: List<SavedItem> = emptyList(),
    val custom: List<SavedItem> = emptyList(),
    val calculations: List<SavedCalculation> = emptyList(),
    /** Carried by [BackupCategory.PREFERENCES]. Null when the backup has no widget layout. */
    val widgets: WidgetLayout? = null,
    val fileRules: FileSearchRules = FileSearchRules(),
    val ai: AiContent = AiContent()
) {
    fun count(category: BackupCategory): Int = when (category) {
        BackupCategory.NOTES -> notes.size; BackupCategory.LINKS -> links.size; BackupCategory.CLIPS -> clips.size; BackupCategory.SNIPPETS -> snippets.size
        BackupCategory.PREFERENCES -> pins.size + aliases.size; BackupCategory.LEARNING -> usage.size; BackupCategory.SHORTCUTS -> shortcuts.bindings.size
        BackupCategory.CUSTOM -> custom.size
        BackupCategory.AI -> ai.size
        BackupCategory.EMOJI -> emoji.favorites.size + if (emoji.gridColumns == null) 0 else 1
        BackupCategory.CALCULATIONS -> calculations.size
        BackupCategory.FILE_RULES -> fileRules.added.size + fileRules.removedDefaults.size + if (fileRules.includeHidden) 1 else 0
    }
}

/** [source] names the other app a foreign import came from, and [skipped] what it left out. */
data class BackupDocument(val data: BackupData, val categories: Set<BackupCategory>, val source: String? = null, val skipped: List<ImportSkip> = emptyList())
enum class RestorePolicy { MERGE, REPLACE }
data class RestorePlan(
    val data: BackupData, val added: Int, val skipped: Int, val removed: Int,
    val categories: Set<BackupCategory>
) {
    private companion object {
        val collectionCategories = setOf(BackupCategory.NOTES, BackupCategory.LINKS, BackupCategory.CLIPS, BackupCategory.SNIPPETS, BackupCategory.CUSTOM, BackupCategory.CALCULATIONS)
    }

    fun reviewSummary(): String {
        val settings = buildList {
            if (BackupCategory.PREFERENCES in categories) {
                add(trCount(R.plurals.backup_pins, data.pins.size))
                add(trCount(R.plurals.backup_alias_overrides, data.aliases.size))
                data.widgets?.let { add(trCount(R.plurals.backup_widgets, it.slots.size)) }
            }
            if (BackupCategory.EMOJI in categories) {
                add(trCount(R.plurals.backup_emoji_favorites, data.emoji.favorites.size))
                add(data.emoji.gridColumns?.let { trCount(R.plurals.backup_grid_columns, it) } ?: tr(R.string.backup_automatic_grid_size))
            }
            if (BackupCategory.FILE_RULES in categories) add(trCount(R.plurals.backup_file_search_rules_2, data.fileRules.patterns.size))
            if (BackupCategory.AI in categories) {
                add(trCount(R.plurals.backup_ai_actions, data.ai.actions.size))
                add(trCount(R.plurals.backup_chat_presets, data.ai.presets.size))
                add(if (data.ai.instructions.isEmpty()) tr(R.string.backup_no_custom_instructions) else tr(R.string.backup_custom_instructions))
            }
            if (BackupCategory.LEARNING in categories) add(trCount(R.plurals.backup_usage_ranking_entries, data.usage.size))
            if (BackupCategory.SHORTCUTS in categories) add(trCount(R.plurals.backup_keyboard_shortcuts, data.shortcuts.bindings.size))
        }
        return buildList {
            if (categories.any { it in collectionCategories }) {
                add(trCount(R.plurals.backup_collection_items_to_apply_duplicates_kept_to, skipped, added, removed))
            }
            if (settings.isNotEmpty()) add(tr(R.string.backup_portable_settings_after_restore, settings.joinToString(", ")))
        }.joinToString("\n")
    }

    fun completionMessage(): String {
        if (categories.all { it in collectionCategories }) {
            val applied = trCount(R.plurals.backup_items_applied, added)
            val kept = trCount(R.plurals.backup_duplicates_kept, skipped)
            return tr(R.string.backup_backup_restored, applied, kept)
        }
        return categories.singleOrNull()?.let { tr(R.string.backup_backup_restored_2, it.label) }
            ?: trCount(R.plurals.backup_backup_restored_categories, categories.size)
    }
}

/** Closed, versioned Android format. No code, capabilities, file grants or extension data. */
object BackupCodec {
    const val MAX_BYTES = 5 * 1024 * 1024
    private val emojiId = Regex("[a-z0-9][a-z0-9_-]{0,127}")
    private val aliasPattern = Regex("[a-z][a-z0-9_-]{0,23}")
    private val referencePattern = Regex("[A-Za-z0-9._:/$-]{1,1024}")
    private fun reference(id: String): Boolean = referencePattern.matches(id) && !id.startsWith("files:")
    private fun keys(value: JSONObject, allowed: Set<String>) {
        allow(value.keys().asSequence().toSet() == allowed) { KeptText(R.string.backup_unexpected_or_missing_backup_fields) }
    }
    private fun string(value: JSONObject, key: String, max: Int): String {
        val text = value.get(key)
        allow(text is String && text.length <= max) { KeptText(R.string.backup_invalid, key) }
        return text
    }
    private fun parse(reader: android.util.JsonReader, depth: Int = 0): Any {
        allow(depth <= 8) { KeptText(R.string.backup_backup_is_nested_too_deeply) }
        return when (reader.peek()) {
            android.util.JsonToken.BEGIN_OBJECT -> JSONObject().also { result ->
                reader.beginObject()
                while (reader.hasNext()) {
                    allow(result.length() < 5000) { KeptText(R.string.backup_too_many_backup_fields) }
                    val name = reader.nextName()
                    allow(name.length <= 1024 && !result.has(name)) { KeptText(R.string.backup_invalid_or_duplicate_backup_field) }
                    result.put(name, parse(reader, depth + 1))
                }
                reader.endObject()
            }
            android.util.JsonToken.BEGIN_ARRAY -> JSONArray().also { result ->
                reader.beginArray()
                while (reader.hasNext()) {
                    allow(result.length() < 5000) { KeptText(R.string.backup_too_many_backup_entries) }
                    result.put(parse(reader, depth + 1))
                }
                reader.endArray()
            }
            android.util.JsonToken.STRING -> reader.nextString().also { allow(it.length <= 131072) { KeptText(R.string.backup_backup_text_is_too_long) } }
            android.util.JsonToken.NUMBER -> reader.nextString().let { number ->
                allow(Regex("0|[1-9][0-9]*").matches(number)) { KeptText(R.string.backup_backup_numbers_must_be_nonnegative_integers) }
                number.toIntOrNull() ?: throw ImportFailure(KeptText(R.string.backup_backup_number_is_too_large))
            }
            else -> throw ImportFailure(KeptText(R.string.backup_invalid_backup_value))
        }
    }
    /** Widgets and history are also read from this device's own storage, where nobody sees the reason, so theirs is English. */
    private inline fun <T> readable(read: () -> T): T = try { read() } catch (_: IllegalArgumentException) { throw ImportFailure(KeptText(R.string.backup_invalid_droidcast_backup)) }
    internal fun widgets(value: JSONObject) = readable { WidgetLayout.decode(value) }
    internal fun calculations(array: JSONArray) = readable { CalculationRules.decodeBackup(array) }
    fun read(input: InputStream): BackupDocument {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() <= MAX_BYTES) {
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        allow(bytes.size <= MAX_BYTES) { KeptText(R.string.backup_backup_exceeds_the_5_mib_limit) }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        return decode(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString())
    }
    fun decode(text: String): BackupDocument {
        allow(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { KeptText(R.string.backup_backup_exceeds_the_5_mib_limit) }
        try {
            val root = android.util.JsonReader(java.io.StringReader(text)).use { reader ->
                reader.isLenient = false
                val value = parse(reader) as? JSONObject ?: throw ImportFailure(KeptText(R.string.backup_choose_a_droidcast_json_backup))
                allow(reader.peek() == android.util.JsonToken.END_DOCUMENT) { KeptText(R.string.backup_unexpected_data_after_backup) }
                value
            }
            keys(root, setOf("format", "version", "categories"))
            allow(root.get("format") == "dev.droidcast.backup") { KeptText(R.string.backup_choose_a_droidcast_json_backup) }
            val version = root.get("version")
            allow(version is Int && version in 1..7) { KeptText(R.string.backup_unsupported_backup_version) }
            val sections = root.getJSONObject("categories")
            val names = sections.keys().asSequence().toSet()
            allow(names.isNotEmpty() && names.all { name -> BackupCategory.entries.any { it.name == name } }) { KeptText(R.string.backup_unknown_or_empty_backup_categories) }
            val categories = names.map { BackupCategory.valueOf(it) }.toSet()
            allow((version as Int) >= 2 || BackupCategory.EMOJI !in categories) { KeptText(R.string.backup_emoji_settings_require_backup_version_2) }
            allow(version >= 3 || BackupCategory.SNIPPETS !in categories) { KeptText(R.string.backup_snippets_require_backup_version_3) }
            allow(version >= 4 || BackupCategory.CUSTOM !in categories) { KeptText(R.string.backup_custom_commands_require_backup_version_4) }
            allow(version >= 5 || BackupCategory.CALCULATIONS !in categories) { KeptText(R.string.backup_calculator_history_requires_backup_version_5) }
            allow(version >= 6 || BackupCategory.AI !in categories) { KeptText(R.string.backup_ai_actions_require_backup_version_6) }
            allow(version >= 7 || BackupCategory.FILE_RULES !in categories) { KeptText(R.string.backup_file_search_rules_require_backup_version_7) }
            fun items(category: BackupCategory, prefix: String): List<SavedItem> {
                if (category !in categories) return emptyList()
                val array = sections.getJSONArray(category.name)
                allow(array.length() <= if (category == BackupCategory.CLIPS) 100 else 2000) { KeptText(R.string.backup_too_many, KeptText(category.title)) }
                return (0 until array.length()).map { index ->
                    val item = array.getJSONObject(index)
                    // Additive within every version, as widgets are. Older readers reject a backup that has them.
                    val look = if (category == BackupCategory.LINKS) listOf("icon", "hidden").filter(item::has) else emptyList()
                    keys(item, setOf("id", "title", "body", "alias") + look)
                    if ("icon" in look) allow(QuicklinkIcons.valid(string(item, "icon", QuicklinkIcons.MAX_NAME))) { KeptText(R.string.backup_invalid, "icon") }
                    if ("hidden" in look) allow(item.get("hidden") == 1) { KeptText(R.string.backup_invalid, "hidden") }
                    SavedItem(string(item, "id", 100), string(item, "title", 512), string(item, "body", 131072), string(item, "alias", if (category == BackupCategory.SNIPPETS) SnippetRules.MAX_KEYWORD else 24), item.optString("icon"), "hidden" in look).also {
                        allow(Regex("$prefix:[A-Za-z0-9_-]{1,80}").matches(it.id) && it.title.isNotBlank()) { KeptText(R.string.backup_invalid_item, KeptText(category.title)) }
                        if (category == BackupCategory.SNIPPETS) SnippetRules.validate(it)
                        else allow(it.alias.isEmpty() || (category == BackupCategory.LINKS && aliasPattern.matches(it.alias))) { KeptText(R.string.backup_invalid_item_alias) }
                        if (category == BackupCategory.LINKS) LinkTarget.parse(it.body)
                    }
                }.also { allow(it.map(SavedItem::id).toSet().size == it.size) { KeptText(R.string.backup_duplicate_item_identities) } }
            }
            var widgets: WidgetLayout? = null
            var pins = emptySet<String>(); var aliases = emptyMap<String, String>()
            if (BackupCategory.PREFERENCES in categories) {
                val preferences = sections.getJSONObject("PREFERENCES")
                // Additive within every version, as SHORTCUTS was. Older readers reject a backup that has it.
                if (preferences.has("widgets")) widgets = widgets(preferences.getJSONObject("widgets"))
                keys(preferences, setOf("pins", "aliases") + listOf("widgets").filter(preferences::has))
                val array = preferences.getJSONArray("pins")
                allow(array.length() <= 5000) { KeptText(R.string.backup_too_many_pins) }
                pins = (0 until array.length()).map { allow(array.get(it) is String) { KeptText(R.string.backup_invalid_pin_reference) }; array.getString(it).also { id -> allow(reference(id)) { KeptText(R.string.backup_invalid_pin_reference) } } }.toSet()
                val map = preferences.getJSONObject("aliases")
                allow(map.length() <= 5000) { KeptText(R.string.backup_too_many_aliases) }
                aliases = map.keys().asSequence().associateWith { id ->
                    allow(reference(id)) { KeptText(R.string.backup_invalid_alias_reference) }
                    string(map, id, 24).also { allow(it.isEmpty() || aliasPattern.matches(it)) { KeptText(R.string.backup_invalid_alias) } }
                }
            }
            var usage = emptyMap<String, Int>()
            if (BackupCategory.LEARNING in categories) {
                val map = sections.getJSONObject("LEARNING")
                allow(map.length() <= 5000) { KeptText(R.string.backup_too_many_ranking_entries) }
                usage = map.keys().asSequence().associateWith { id ->
                    allow(reference(id) && map.get(id) is Int && map.getInt(id) >= 0) { KeptText(R.string.backup_invalid_ranking_entry) }
                    map.getInt(id)
                }
            }
            val shortcuts = if (BackupCategory.SHORTCUTS in categories) ShortcutCodec.decode(sections.getJSONObject("SHORTCUTS")) else ShortcutConfiguration()
            allow(shortcuts.bindings.keys.none { it.startsWith("files:") }) { KeptText(R.string.backup_document_shortcuts_cannot_be_imported) }
            val emoji = if (BackupCategory.EMOJI in categories) {
                val settings = sections.getJSONObject("EMOJI")
                keys(settings, setOf("favorites", "gridColumns"))
                val columns = settings.get("gridColumns")
                allow(columns is Int && columns in 0..10) { KeptText(R.string.backup_invalid_emoji_grid_size) }
                val array = settings.getJSONArray("favorites")
                val ids = (0 until array.length()).map { index ->
                    val id = array.get(index)
                    allow(id is String && emojiId.matches(id)) { KeptText(R.string.backup_invalid_emoji_favorite) }
                    id
                }
                allow(ids.distinct().size == ids.size) { KeptText(R.string.backup_duplicate_emoji_favorite) }
                PortableEmojiSettings(ids, columns.takeIf { it > 0 })
            } else PortableEmojiSettings()
            val fileRules = if (BackupCategory.FILE_RULES in categories) FileSearchRules.decode(sections.getJSONObject("FILE_RULES")) else FileSearchRules()
            val calculations = if (BackupCategory.CALCULATIONS in categories) calculations(sections.getJSONArray("CALCULATIONS")) else emptyList()
            return BackupDocument(BackupData(items(BackupCategory.NOTES, "notes"), items(BackupCategory.LINKS, "links"), items(BackupCategory.CLIPS, "clips"), pins, aliases, usage, shortcuts, emoji, items(BackupCategory.SNIPPETS, "snippets"),
                if (BackupCategory.CUSTOM in categories) CustomCommands.decodeBackup(sections.getJSONArray("CUSTOM")) else emptyList(), calculations, widgets, fileRules,
                if (BackupCategory.AI in categories) AiLibraryCodec.decode(sections.getJSONObject("AI")) else AiContent()), categories)
        } catch (e: IllegalArgumentException) { throw e }
        catch (_: Exception) { throw ImportFailure(KeptText(R.string.backup_invalid_droidcast_backup)) }
    }
    fun encode(data: BackupData, categories: Set<BackupCategory>): String {
        allow(categories.isNotEmpty()) { KeptText(R.string.backup_select_at_least_one_category) }
        val sections = JSONObject()
        categories.forEach { category ->
            when (category) {
                BackupCategory.NOTES, BackupCategory.LINKS, BackupCategory.CLIPS, BackupCategory.SNIPPETS -> {
                    val items = when (category) { BackupCategory.NOTES -> data.notes; BackupCategory.LINKS -> data.links; BackupCategory.SNIPPETS -> data.snippets; else -> data.clips }
                    val array = JSONArray()
                    items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("alias", it.alias).putLook(it, 1)) }
                    sections.put(category.name, array)
                }
                BackupCategory.PREFERENCES -> sections.put(category.name, JSONObject().put("pins", JSONArray(data.pins.filterNot { it.startsWith("files:") }.sorted())).put("aliases", JSONObject(data.aliases.filterKeys { !it.startsWith("files:") })).putOpt("widgets", data.widgets?.encode()))
                BackupCategory.CUSTOM -> sections.put(category.name, CustomCommands.encodeBackup(data.custom))
                BackupCategory.LEARNING -> sections.put(category.name, JSONObject(data.usage.filterKeys { !it.startsWith("files:") }))
                BackupCategory.EMOJI -> sections.put(category.name, JSONObject()
                    .put("favorites", JSONArray(data.emoji.favorites)).put("gridColumns", data.emoji.gridColumns ?: 0))
                BackupCategory.FILE_RULES -> sections.put(category.name, data.fileRules.encode())
                BackupCategory.AI -> sections.put(category.name, AiLibraryCodec.encode(data.ai))
                BackupCategory.CALCULATIONS -> sections.put(category.name, CalculationRules.encode(data.calculations))
                BackupCategory.SHORTCUTS -> sections.put(category.name, ShortcutCodec.encode(ShortcutConfiguration(data.shortcuts.bindings.filterKeys { !it.startsWith("files:") })))
            }
        }
        val text = JSONObject().put("format", "dev.droidcast.backup").put("version", if (BackupCategory.FILE_RULES in categories) 7 else if (BackupCategory.AI in categories) 6 else if (BackupCategory.CALCULATIONS in categories) 5 else if (BackupCategory.CUSTOM in categories) 4 else if (BackupCategory.SNIPPETS in categories) 3 else if (BackupCategory.EMOJI in categories) 2 else 1).put("categories", sections).toString(2)
        decode(text) // Export must meet the same limits and schema as import.
        return text
    }
}

object BackupPlanner {
    /** Merge preserves existing identities/content. Replacement affects only selected categories. */
    fun plan(current: BackupData, document: BackupDocument, selected: Set<BackupCategory>, policy: RestorePolicy, defaults: Map<String, String>, preservedShortcuts: Map<String, KeyChord> = emptyMap()): RestorePlan {
        allow(selected.isNotEmpty() && document.categories.containsAll(selected)) { KeptText(R.string.backup_select_available_categories) }
        var added = 0; var skipped = 0; var removed = 0
        val remap = mutableMapOf<String, String>()
        fun items(category: BackupCategory, old: List<SavedItem>, incoming: List<SavedItem>): List<SavedItem> {
            if (category !in selected) return old
            if (policy == RestorePolicy.REPLACE) { added += incoming.size; removed += old.size; return incoming }
            val next = old.toMutableList()
            incoming.forEach { item ->
                val existing = next.firstOrNull { it.id == item.id }
                    // Another app's file carries a quicklink's alias apart from it.
                    ?: next.firstOrNull { it.title == item.title && it.body == item.body && (it.alias == item.alias || (category == BackupCategory.LINKS && document.source != null)) }
                if (existing != null) { skipped++; remap[item.id] = existing.id } else { next.add(item); added++ }
            }
            allow(category != BackupCategory.CLIPS || next.size <= 100) { KeptText(R.string.backup_merge_would_exceed_100_saved_clips_replace) }
            allow(next.size <= 2000) { KeptText(R.string.backup_too_many_items_after_merge) }
            return next
        }
        val notes = items(BackupCategory.NOTES, current.notes, document.data.notes)
        val links = items(BackupCategory.LINKS, current.links, document.data.links)
        val clips = items(BackupCategory.CLIPS, current.clips, document.data.clips)
        val snippets = items(BackupCategory.SNIPPETS, current.snippets, document.data.snippets)
        val custom = items(BackupCategory.CUSTOM, current.custom, document.data.custom)
        fun prompts(old: List<AiPrompt>, incoming: List<AiPrompt>): List<AiPrompt> = when {
            BackupCategory.AI !in selected -> old
            policy == RestorePolicy.REPLACE -> incoming
            else -> old + incoming.filter { item ->
                val existing = old.firstOrNull { it.id == item.id } ?: old.firstOrNull { it.portable().copy(id = item.id) == item }
                if (existing != null) remap[item.id] = existing.id
                existing == null
            }
        }.also { allow(it.size <= AiLibraryCodec.MAX_ITEMS || BackupCategory.AI !in selected) { KeptText(R.string.backup_too_many_ai_actions_or_presets_after_merge) } }
        val ai = AiContent(prompts(current.ai.actions, document.data.ai.actions), prompts(current.ai.presets, document.data.ai.presets), when {
            BackupCategory.AI !in selected -> current.ai.instructions
            policy == RestorePolicy.REPLACE -> document.data.ai.instructions
            else -> current.ai.instructions.ifEmpty { document.data.ai.instructions }
        })
        fun ref(id: String) = remap[id] ?: id
        val preferences = BackupCategory.PREFERENCES in selected
        val pins = if (!preferences) current.pins else document.data.pins.map(::ref).toSet().let { if (policy == RestorePolicy.MERGE) current.pins + it else it }
        val widgets = if (!preferences) current.widgets else if (policy == RestorePolicy.MERGE) current.widgets ?: document.data.widgets else document.data.widgets ?: current.widgets
        val importedAliases = mutableMapOf<String, String>()
        if (preferences) document.data.aliases.forEach { (id, alias) ->
            val target = ref(id)
            allow(target !in importedAliases || importedAliases[target] == alias) { KeptText(R.string.backup_duplicate_content_has_conflicting_alias) }
            importedAliases[target] = alias
        }
        val aliases = if (!preferences) current.aliases else if (policy == RestorePolicy.MERGE) importedAliases + current.aliases else importedAliases
        val importedUsage = mutableMapOf<String, Int>()
        document.data.usage.forEach { (id, count) -> importedUsage[ref(id)] = maxOf(importedUsage[ref(id)] ?: 0, count) }
        val usage = if (BackupCategory.LEARNING !in selected) current.usage else if (policy == RestorePolicy.MERGE) importedUsage + current.usage else importedUsage
        val effective = defaults + links.associate { it.id to it.alias } + aliases
        allow(effective.values.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().values.none { it > 1 }) { KeptText(R.string.backup_alias_conflict_exclude_pins_and_aliases_or) }
        val shortcuts = if (BackupCategory.SHORTCUTS !in selected) current.shortcuts else {
            val incoming = mutableMapOf<String, KeyChord>()
            document.data.shortcuts.bindings.forEach { (id, chord) ->
                val target = ref(id)
                allow(target !in incoming || incoming[target] == chord) { KeptText(R.string.backup_duplicate_content_has_conflicting_keyboard) }
                incoming[target] = chord
            }
            ShortcutConfiguration(if (policy == RestorePolicy.MERGE) incoming + current.shortcuts.bindings else incoming.toMap())
        }
        ShortcutRules.validate(ShortcutConfiguration(shortcuts.bindings + preservedShortcuts))
        val emoji = when {
            BackupCategory.EMOJI !in selected -> current.emoji
            policy == RestorePolicy.REPLACE -> document.data.emoji
            else -> PortableEmojiSettings((current.emoji.favorites + document.data.emoji.favorites).distinct(),
                current.emoji.gridColumns ?: document.data.emoji.gridColumns)
        }
        allow(emoji.favorites.size <= 5000 || BackupCategory.EMOJI !in selected) { KeptText(R.string.backup_too_many_emoji_favorites_after_merge) }
        val fileRules = if (BackupCategory.FILE_RULES !in selected) current.fileRules else FileSearchRules.restore(current.fileRules, document.data.fileRules, policy)
        val calculations = if (BackupCategory.CALCULATIONS !in selected) current.calculations
            else CalculationRules.restore(current.calculations, document.data.calculations, policy) { new, same, dropped -> added += new; skipped += same; removed += dropped }
        return RestorePlan(BackupData(notes, links, clips, pins, aliases, usage, shortcuts, emoji, snippets, custom, calculations, widgets, fileRules, ai), added, skipped, removed, selected.toSet())
    }
}
