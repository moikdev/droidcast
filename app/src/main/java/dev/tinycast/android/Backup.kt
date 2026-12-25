package dev.tinycast.android

import org.json.JSONArray
import org.json.JSONObject
import java.io.InputStream

enum class BackupCategory(val label: String) {
    NOTES("Notes"), LINKS("Quicklinks"), CLIPS("Saved clips"), SNIPPETS("Snippets"), PREFERENCES("Pins and aliases"), LEARNING("Usage ranking"), SHORTCUTS("Keyboard shortcuts"), EMOJI("Emoji favorites and grid"), CUSTOM("Custom commands"),
    CALCULATIONS("Calculator history"), FILE_RULES("File search rules"), AI("AI actions, presets and instructions")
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

    private fun count(n: Int, singular: String, plural: String) = "$n ${if (n == 1) singular else plural}"

    fun reviewSummary(): String {
        val settings = buildList {
            if (BackupCategory.PREFERENCES in categories) {
                add(count(data.pins.size, "pin", "pins"))
                add(count(data.aliases.size, "alias override", "alias overrides"))
                data.widgets?.let { add(count(it.slots.size, "widget", "widgets")) }
            }
            if (BackupCategory.EMOJI in categories) {
                add(count(data.emoji.favorites.size, "emoji favorite", "emoji favorites"))
                add(data.emoji.gridColumns?.let { "$it grid columns" } ?: "automatic grid size")
            }
            if (BackupCategory.FILE_RULES in categories) add(count(data.fileRules.patterns.size, "file search rule", "file search rules"))
            if (BackupCategory.AI in categories) {
                add(count(data.ai.actions.size, "AI action", "AI actions"))
                add(count(data.ai.presets.size, "chat preset", "chat presets"))
                add(if (data.ai.instructions.isEmpty()) "no custom instructions" else "custom instructions")
            }
            if (BackupCategory.LEARNING in categories) add(count(data.usage.size, "usage ranking entry", "usage ranking entries"))
            if (BackupCategory.SHORTCUTS in categories) add(count(data.shortcuts.bindings.size, "keyboard shortcut", "keyboard shortcuts"))
        }
        return buildList {
            if (categories.any { it in collectionCategories }) {
                add("Collection items · $added to apply · ${count(skipped, "duplicate", "duplicates")} kept · $removed to replace")
            }
            if (settings.isNotEmpty()) add("Portable settings after restore · " + settings.joinToString(", "))
        }.joinToString("\n")
    }

    fun completionMessage(): String {
        if (categories.all { it in collectionCategories }) {
            return "Backup restored · ${count(added, "item", "items")} applied, ${count(skipped, "duplicate", "duplicates")} kept"
        }
        val selection = categories.singleOrNull()?.label ?: "${categories.size} categories"
        return "Backup restored · $selection"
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
        require(value.keys().asSequence().toSet() == allowed) { "Unexpected or missing backup fields" }
    }
    private fun string(value: JSONObject, key: String, max: Int): String {
        val text = value.get(key)
        require(text is String && text.length <= max) { "Invalid $key" }
        return text
    }
    private fun parse(reader: android.util.JsonReader, depth: Int = 0): Any {
        require(depth <= 8) { "Backup is nested too deeply" }
        return when (reader.peek()) {
            android.util.JsonToken.BEGIN_OBJECT -> JSONObject().also { result ->
                reader.beginObject()
                while (reader.hasNext()) {
                    require(result.length() < 5000) { "Too many backup fields" }
                    val name = reader.nextName()
                    require(name.length <= 1024 && !result.has(name)) { "Invalid or duplicate backup field" }
                    result.put(name, parse(reader, depth + 1))
                }
                reader.endObject()
            }
            android.util.JsonToken.BEGIN_ARRAY -> JSONArray().also { result ->
                reader.beginArray()
                while (reader.hasNext()) {
                    require(result.length() < 5000) { "Too many backup entries" }
                    result.put(parse(reader, depth + 1))
                }
                reader.endArray()
            }
            android.util.JsonToken.STRING -> reader.nextString().also { require(it.length <= 131072) { "Backup text is too long" } }
            android.util.JsonToken.NUMBER -> reader.nextString().let { number ->
                require(Regex("0|[1-9][0-9]*").matches(number)) { "Backup numbers must be nonnegative integers" }
                number.toIntOrNull() ?: throw IllegalArgumentException("Backup number is too large")
            }
            else -> throw IllegalArgumentException("Invalid backup value")
        }
    }
    fun read(input: InputStream): BackupDocument {
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (output.size() <= MAX_BYTES) {
            val count = input.read(buffer, 0, minOf(buffer.size, MAX_BYTES + 1 - output.size()))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
        val bytes = output.toByteArray()
        require(bytes.size <= MAX_BYTES) { "Backup exceeds the 5 MiB limit" }
        val decoder = Charsets.UTF_8.newDecoder().onMalformedInput(java.nio.charset.CodingErrorAction.REPORT)
        return decode(decoder.decode(java.nio.ByteBuffer.wrap(bytes)).toString())
    }
    fun decode(text: String): BackupDocument {
        require(text.toByteArray(Charsets.UTF_8).size <= MAX_BYTES) { "Backup exceeds the 5 MiB limit" }
        try {
            val root = android.util.JsonReader(java.io.StringReader(text)).use { reader ->
                reader.isLenient = false
                val value = parse(reader) as? JSONObject ?: throw IllegalArgumentException("Choose a Droidcast JSON backup")
                require(reader.peek() == android.util.JsonToken.END_DOCUMENT) { "Unexpected data after backup" }
                value
            }
            keys(root, setOf("format", "version", "categories"))
            require(root.get("format") == "dev.droidcast.backup") { "Choose a Droidcast JSON backup" }
            val version = root.get("version")
            require(version is Int && version in 1..7) { "Unsupported backup version" }
            val sections = root.getJSONObject("categories")
            val names = sections.keys().asSequence().toSet()
            require(names.isNotEmpty() && names.all { name -> BackupCategory.entries.any { it.name == name } }) { "Unknown or empty backup categories" }
            val categories = names.map { BackupCategory.valueOf(it) }.toSet()
            require((version as Int) >= 2 || BackupCategory.EMOJI !in categories) { "Emoji settings require backup version 2" }
            require(version >= 3 || BackupCategory.SNIPPETS !in categories) { "Snippets require backup version 3" }
            require(version >= 4 || BackupCategory.CUSTOM !in categories) { "Custom commands require backup version 4" }
            require(version >= 5 || BackupCategory.CALCULATIONS !in categories) { "Calculator history requires backup version 5" }
            require(version >= 6 || BackupCategory.AI !in categories) { "AI actions require backup version 6" }
            require(version >= 7 || BackupCategory.FILE_RULES !in categories) { "File search rules require backup version 7" }
            fun items(category: BackupCategory, prefix: String): List<SavedItem> {
                if (category !in categories) return emptyList()
                val array = sections.getJSONArray(category.name)
                require(array.length() <= if (category == BackupCategory.CLIPS) 100 else 2000) { "Too many ${category.label}" }
                return (0 until array.length()).map { index ->
                    val item = array.getJSONObject(index)
                    keys(item, setOf("id", "title", "body", "alias"))
                    SavedItem(string(item, "id", 100), string(item, "title", 512), string(item, "body", 131072), string(item, "alias", if (category == BackupCategory.SNIPPETS) SnippetRules.MAX_KEYWORD else 24)).also {
                        require(Regex("$prefix:[A-Za-z0-9_-]{1,80}").matches(it.id) && it.title.isNotBlank()) { "Invalid ${category.label} item" }
                        if (category == BackupCategory.SNIPPETS) SnippetRules.validate(it)
                        else require(it.alias.isEmpty() || (category == BackupCategory.LINKS && aliasPattern.matches(it.alias))) { "Invalid item alias" }
                        if (category == BackupCategory.LINKS) LinkTarget.parse(it.body)
                    }
                }.also { require(it.map(SavedItem::id).toSet().size == it.size) { "Duplicate item identities" } }
            }
            var widgets: WidgetLayout? = null
            var pins = emptySet<String>(); var aliases = emptyMap<String, String>()
            if (BackupCategory.PREFERENCES in categories) {
                val preferences = sections.getJSONObject("PREFERENCES")
                // Additive within every version, as SHORTCUTS was. Older readers reject a backup that has it.
                if (preferences.has("widgets")) widgets = WidgetLayout.decode(preferences.getJSONObject("widgets"))
                keys(preferences, setOf("pins", "aliases") + listOf("widgets").filter(preferences::has))
                val array = preferences.getJSONArray("pins")
                require(array.length() <= 5000) { "Too many pins" }
                pins = (0 until array.length()).map { require(array.get(it) is String); array.getString(it).also { id -> require(reference(id)) { "Invalid pin reference" } } }.toSet()
                val map = preferences.getJSONObject("aliases")
                require(map.length() <= 5000) { "Too many aliases" }
                aliases = map.keys().asSequence().associateWith { id ->
                    require(reference(id)) { "Invalid alias reference" }
                    string(map, id, 24).also { require(it.isEmpty() || aliasPattern.matches(it)) { "Invalid alias" } }
                }
            }
            var usage = emptyMap<String, Int>()
            if (BackupCategory.LEARNING in categories) {
                val map = sections.getJSONObject("LEARNING")
                require(map.length() <= 5000) { "Too many ranking entries" }
                usage = map.keys().asSequence().associateWith { id ->
                    require(reference(id) && map.get(id) is Int && map.getInt(id) >= 0) { "Invalid ranking entry" }
                    map.getInt(id)
                }
            }
            val shortcuts = if (BackupCategory.SHORTCUTS in categories) ShortcutCodec.decode(sections.getJSONObject("SHORTCUTS")) else ShortcutConfiguration()
            require(shortcuts.bindings.keys.none { it.startsWith("files:") }) { "Document shortcuts cannot be imported" }
            val emoji = if (BackupCategory.EMOJI in categories) {
                val settings = sections.getJSONObject("EMOJI")
                keys(settings, setOf("favorites", "gridColumns"))
                val columns = settings.get("gridColumns")
                require(columns is Int && columns in 0..10) { "Invalid emoji grid size" }
                val array = settings.getJSONArray("favorites")
                val ids = (0 until array.length()).map { index ->
                    val id = array.get(index)
                    require(id is String && emojiId.matches(id)) { "Invalid emoji favorite" }
                    id
                }
                require(ids.distinct().size == ids.size) { "Duplicate emoji favorite" }
                PortableEmojiSettings(ids, columns.takeIf { it > 0 })
            } else PortableEmojiSettings()
            val fileRules = if (BackupCategory.FILE_RULES in categories) FileSearchRules.decode(sections.getJSONObject("FILE_RULES")) else FileSearchRules()
            val calculations = if (BackupCategory.CALCULATIONS in categories) CalculationRules.decodeBackup(sections.getJSONArray("CALCULATIONS")) else emptyList()
            return BackupDocument(BackupData(items(BackupCategory.NOTES, "notes"), items(BackupCategory.LINKS, "links"), items(BackupCategory.CLIPS, "clips"), pins, aliases, usage, shortcuts, emoji, items(BackupCategory.SNIPPETS, "snippets"),
                if (BackupCategory.CUSTOM in categories) CustomCommands.decodeBackup(sections.getJSONArray("CUSTOM")) else emptyList(), calculations, widgets, fileRules,
                if (BackupCategory.AI in categories) AiLibraryCodec.decode(sections.getJSONObject("AI")) else AiContent()), categories)
        } catch (e: IllegalArgumentException) { throw e }
        catch (_: Exception) { throw IllegalArgumentException("Invalid Droidcast backup") }
    }
    fun encode(data: BackupData, categories: Set<BackupCategory>): String {
        require(categories.isNotEmpty()) { "Select at least one category" }
        val sections = JSONObject()
        categories.forEach { category ->
            when (category) {
                BackupCategory.NOTES, BackupCategory.LINKS, BackupCategory.CLIPS, BackupCategory.SNIPPETS -> {
                    val items = when (category) { BackupCategory.NOTES -> data.notes; BackupCategory.LINKS -> data.links; BackupCategory.SNIPPETS -> data.snippets; else -> data.clips }
                    val array = JSONArray()
                    items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("alias", it.alias)) }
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
        require(selected.isNotEmpty() && document.categories.containsAll(selected)) { "Select available categories" }
        var added = 0; var skipped = 0; var removed = 0
        val remap = mutableMapOf<String, String>()
        fun items(category: BackupCategory, old: List<SavedItem>, incoming: List<SavedItem>): List<SavedItem> {
            if (category !in selected) return old
            if (policy == RestorePolicy.REPLACE) { added += incoming.size; removed += old.size; return incoming }
            val next = old.toMutableList()
            incoming.forEach { item ->
                val existing = next.firstOrNull { it.id == item.id }
                    ?: next.firstOrNull { it.title == item.title && it.body == item.body && it.alias == item.alias }
                if (existing != null) { skipped++; remap[item.id] = existing.id } else { next.add(item); added++ }
            }
            require(category != BackupCategory.CLIPS || next.size <= 100) { "Merge would exceed 100 saved clips; replace this category or remove clips first" }
            require(next.size <= 2000) { "Too many items after merge" }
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
        }.also { require(it.size <= AiLibraryCodec.MAX_ITEMS || BackupCategory.AI !in selected) { "Too many AI actions or presets after merge" } }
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
            require(target !in importedAliases || importedAliases[target] == alias) { "Duplicate content has conflicting alias overrides; exclude pins and aliases to merge it" }
            importedAliases[target] = alias
        }
        val aliases = if (!preferences) current.aliases else if (policy == RestorePolicy.MERGE) importedAliases + current.aliases else importedAliases
        val importedUsage = mutableMapOf<String, Int>()
        document.data.usage.forEach { (id, count) -> importedUsage[ref(id)] = maxOf(importedUsage[ref(id)] ?: 0, count) }
        val usage = if (BackupCategory.LEARNING !in selected) current.usage else if (policy == RestorePolicy.MERGE) importedUsage + current.usage else importedUsage
        val effective = defaults + links.associate { it.id to it.alias } + aliases
        require(effective.values.filter { it.isNotEmpty() }.groupingBy { it }.eachCount().values.none { it > 1 }) { "Alias conflict: exclude pins and aliases or quicklinks, or change the conflicting alias first" }
        val shortcuts = if (BackupCategory.SHORTCUTS !in selected) current.shortcuts else {
            val incoming = mutableMapOf<String, KeyChord>()
            document.data.shortcuts.bindings.forEach { (id, chord) ->
                val target = ref(id)
                require(target !in incoming || incoming[target] == chord) { "Duplicate content has conflicting keyboard shortcuts" }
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
        require(emoji.favorites.size <= 5000 || BackupCategory.EMOJI !in selected) { "Too many emoji favorites after merge" }
        val fileRules = if (BackupCategory.FILE_RULES !in selected) current.fileRules else FileSearchRules.restore(current.fileRules, document.data.fileRules, policy)
        val calculations = if (BackupCategory.CALCULATIONS !in selected) current.calculations
            else CalculationRules.restore(current.calculations, document.data.calculations, policy) { new, same, dropped -> added += new; skipped += same; removed += dropped }
        return RestorePlan(BackupData(notes, links, clips, pins, aliases, usage, shortcuts, emoji, snippets, custom, calculations, widgets, fileRules, ai), added, skipped, removed, selected.toSet())
    }
}
