package dev.tinycast.android

import androidx.annotation.StringRes
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream
import java.io.SequenceInputStream
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.security.MessageDigest
import java.text.Normalizer
import java.time.Instant
import java.time.OffsetDateTime
import java.util.PriorityQueue
import java.util.zip.ZipInputStream
import org.json.JSONObject

/** Things left out of an import for one [reason]. [names] holds at most the first 200. */
class ImportSkip internal constructor(@StringRes private val things: Int, private val why: KeptText, val count: Int, private val called: List<KeptText>) {
    val what get() = tr(things)
    val reason get() = why.text
    val names get() = called.map { it.text }
}

/** Reads Tinycast's `.tinycast`, Raycast 2's `.rayconfig` and files of quicklinks or snippets into the same document a Droidcast backup yields. */
internal class ForeignImport(
    /** Throws [IllegalArgumentException] with the reason when Droidcast's own backup rules refuse an item. */
    private val validate: (BackupCategory, SavedItem) -> Unit,
    /** What already uses an alias here, as id to title. */
    private val aliasOwner: (String) -> Pair<String, String>?,
    private val limits: Limits = Limits(),
    /** The icons a quicklink can show here, by Raycast's names. */
    private val icons: Set<String> = QuicklinkIcons.names.keys
) {
    class Limits(
        val archiveBytes: Long = 256L * 1024 * 1024, val exportBytes: Long = 32L * 1024 * 1024,
        val decodedBytes: Long = 512L * 1024 * 1024, val files: Int = 50_000, val itemBytes: Long = 32L * 1024 * 1024
    )

    /** Recognizes the file by its content. Only Markdown, which can hold any text, needs its [name]. */
    fun read(input: InputStream, password: String?, name: String = "", droidcast: (InputStream) -> BackupDocument): BackupDocument = reading {
        val head = start(input)
        val whole = SequenceInputStream(ByteArrayInputStream(head), input)
        when {
            AppleArchive.isArchive(head) -> tinycast(LimitedInput(whole, limits.archiveBytes, KeptText(R.string.backup_this_backup_is_larger_than_mib, limits.archiveBytes shr 20)))
            RaycastContainer.isExport(head) -> {
                // No name keeps the encrypted bytes in memory while the opened ones are read.
                raycast(BoundedJson(RaycastContainer.open(
                    LimitedInput(whole, limits.exportBytes, KeptText(R.string.backup_this_export_is_larger_than_mib_export_it, limits.exportBytes shr 20)).readBytes(),
                    password, limits.decodedBytes)))
            }
            isMarkdown(name) || !String(head, Charsets.ISO_8859_1).trimStart().let { it.isEmpty() || it[0] == '{' } -> ItemFiles().run { add(name, head, whole); document() }
            else -> {
                val text = ByteArray(BackupCodec.MAX_BYTES + 1).let { it.copyOf(fill(whole, it)) }
                // [whole] closes the file at its end, and nothing answers a read after that.
                val all = if (text.size <= BackupCodec.MAX_BYTES) ByteArrayInputStream(text) else SequenceInputStream(ByteArrayInputStream(text), input)
                if (holdsItems(text)) ItemFiles().run { add(name, head, all); document() } else droidcast(all)
            }
        }
    }

    private fun <T> reading(work: () -> T): T = try { work() } catch (error: IOException) {
        if (Thread.interrupted()) throw InterruptedException()
        throw ImportFailure(KeptText(R.string.backup_this_file_is_damaged_or_could_not_be_read_to))
    } catch (_: OutOfMemoryError) {
        throw ImportFailure(KeptText(R.string.backup_opening_this_file_needs_more_memory_than))
    }

    /** The first bytes, without the mark that some Windows editors put in front of a text. */
    private fun start(input: InputStream): ByteArray {
        val head = ByteArray(8).let { it.copyOf(fill(input, it)) }
        return if (head.size >= 3 && head[0] == 0xEF.toByte() && head[1] == 0xBB.toByte() && head[2] == 0xBF.toByte()) head.copyOfRange(3, head.size) else head
    }

    private fun fill(input: InputStream, buffer: ByteArray): Int {
        var filled = 0
        while (filled < buffer.size) { val count = input.read(buffer, filled, buffer.size - filled); if (count < 0) break; filled += count }
        return filled
    }

    // MARK: Files of quicklinks or snippets

    private fun isMarkdown(name: String) = name.endsWith(".md", ignoreCase = true)

    /** Whether a JSON object is Tinycast's quicklinks document and not a Droidcast backup. A cut-off file is recognized too. */
    private fun holdsItems(text: ByteArray): Boolean {
        var found = false
        try { BoundedJson(ByteArrayInputStream(text)).run { members { key -> if (key in LISTS && isArray) found = true; skip() } } }
        catch (_: IOException) { } catch (_: ImportFailure) { }
        return found
    }

    /** What Tinycast and Raycast write outside a backup: JSON lists and Markdown snippets. Several files make one import. */
    internal inner class ItemFiles {
        private val items = Collector()
        private val pins = ArrayList<String>()

        fun add(name: String, input: InputStream) = reading { start(input).let { add(name, it, SequenceInputStream(ByteArrayInputStream(it), input)) } }
        internal fun add(name: String, head: ByteArray, whole: InputStream) {
            val input = LimitedInput(whole, limits.itemBytes, KeptText(R.string.itemfiles_this_file_is_larger_than_mib, limits.itemBytes shr 20))
            when {
                head.size >= 4 && head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() -> zip(input)
                isMarkdown(name) -> markdown(name, input)
                String(head, Charsets.ISO_8859_1).trimStart().let { it.isNotEmpty() && it[0] in "[{" } -> json(BoundedJson(input))
                else -> throw ImportFailure(CHOOSE)
            }
        }
        /** It names no app: nothing in these files tells which one wrote them. */
        fun document() = items.document("", pins)

        private fun json(json: BoundedJson) {
            var found = json.isArray
            if (found) json.elements { entry(json.value()) }
            else json.members { key -> if (key in LISTS && json.isArray) { found = true; json.elements { entry(json.value()) } } else json.skip() }
            if (!json.isEnd) damaged()
            if (!found) throw ImportFailure(CHOOSE)
        }

        private fun entry(value: Any?) {
            val entry = value as? Map<*, *> ?: emptyMap<Any, Any>()
            val name = (entry["name"] ?: entry["title"]) as? String ?: ""
            val link = entry["link"] as? String
            val text = entry["text"] as? String
            when {
                link != null && entry["isEnabled"] == false -> items.skip(R.string.quicklinks, DISABLED, name)
                link != null -> {
                    val own = entry["droidcast"] as? Map<*, *>
                    // Droidcast's own form counts only while it says the same as the link that people see and edit.
                    val exact = (own?.get("link") as? String)?.takeIf { ItemExport.portable(it) == link }
                    val id = items.quicklink(entry, name, exact ?: nativeLink(link)) ?: return
                    if (entry["pinnedAt"] != null && pins.size < MAX_REFERENCES) pins += id
                    items.alias(id, own?.get("alias"), name)
                }
                text != null -> {
                    val id = items.add(BackupCategory.SNIPPETS, name, text, (entry["keyword"] as? String).orEmpty().trimmed()) ?: return
                    if (entry["pinned"] == true && pins.size < MAX_REFERENCES) pins += id
                }
                else -> items.skip(R.string.itemfiles_other_entries, KeptText(R.string.itemfiles_they_have_no_link_and_no_text), name)
            }
        }

        private fun markdown(name: String, input: InputStream) {
            val (snippet, id) = items.markdown(name, input) ?: return
            if (snippet.pinned && pins.size < MAX_REFERENCES) pins += id
        }

        private fun zip(input: InputStream) {
            val file = input.readBytes()
            val zip = ZipInputStream(ByteArrayInputStream(file))
            // Counts what is skipped too, because a small archive can unpack to almost anything.
            val content = LimitedInput(zip, limits.itemBytes, KeptText(R.string.backup_this_export_expands_to_more_data_than))
            val rest = ByteArray(16 * 1024)
            var files = 0
            while (true) {
                val entry = try { zip.nextEntry } catch (_: IllegalArgumentException) { damaged() } ?: break
                if (++files > limits.files) throw ImportFailure(KeptText(R.string.backup_this_backup_contains_too_many_files))
                val name = entry.name.substringAfterLast('/')
                // macOS adds a hidden companion to every file.
                if (!entry.isDirectory && !name.startsWith('.')) {
                    if (isMarkdown(name)) markdown(name, content) else items.skip(R.string.backup_unknown_files, KeptText(R.string.backup_this_version_of_droidcast_doesnt_recognize), name)
                }
                while (content.read(rest) >= 0) Unit
            }
            // The reader takes a cut-off file for a short one. Only the record at the end says how many entries there were.
            val end = (file.size - 22 downTo maxOf(0, file.size - 22 - 0xFFFF)).firstOrNull { file[it] == 'P'.code.toByte() && file[it + 1] == 'K'.code.toByte() && file[it + 2] == 5.toByte() && file[it + 3] == 6.toByte() } ?: damaged()
            if (files != (file[end + 10].toInt() and 0xFF) + (file[end + 11].toInt() and 0xFF shl 8)) damaged()
        }
    }

    // MARK: Tinycast

    private fun tinycast(input: InputStream): BackupDocument {
        val items = Collector()
        var counts: Map<*, *>? = null
        var createdAt = Instant.EPOCH
        var version: Double? = null
        var failure: IllegalArgumentException? = null
        val references = HashMap<String, String>()
        val pins = ArrayList<String>()
        val aliases = LinkedHashMap<String, Any?>()
        val ranking = LinkedHashMap<String, Instant>()
        var notes = 0; var snippets = 0; var clips = 0; var quicklinks = 0

        fun entry(path: String, content: InputStream) {
            val name = Normalizer.normalize(path.substringAfterLast('/'), Normalizer.Form.NFC)
            fun json() = BoundedJson(content)
            fun isDocumentIn(folder: String) = path.startsWith("$folder/") && path.endsWith(".md") && path.count { it == '/' } == 1
            when {
                path == "manifest.json" -> {
                    val manifest = json().value() as? Map<*, *> ?: damaged()
                    version = manifest["format"] as? Double ?: damaged()
                    counts = manifest["counts"] as? Map<*, *> ?: damaged()
                    createdAt = date(manifest["createdAt"]) ?: damaged()
                }
                path == "quicklinks.json" -> json().run {
                    members { key ->
                        if (key == "quicklinks" && isArray) elements { quicklinks++; quicklink(value(), items, references, pins) } else skip()
                    }
                }
                path == "settings.json" -> json().run {
                    members { key ->
                        when {
                            key == "launcherAliases" && isObject -> members { target -> if (aliases.size < MAX_REFERENCES) aliases[target.take(MAX_KEY)] = (value() as? String)?.trimmed()?.take(MAX_KEY) else skip() }
                            key == "favoriteApps" && isArray -> elements { (value() as? String)?.let { if (pins.size < MAX_REFERENCES) pins += it.take(MAX_KEY) } }
                            key == "hotkeys" && isObject -> members { group ->
                                // The launcher's own key sits beside the groups that hold every other one.
                                if (group != "togglePalette" && isObject) members { target -> skip(); items.skip(R.string.keyboard_shortcuts, SHORTCUTS, target) }
                                else { skip(); items.skip(R.string.keyboard_shortcuts, SHORTCUTS, group) }
                            }
                            else -> skip()
                        }
                    }
                    items.skip(R.string.backup_mac_settings, KeptText(R.string.backup_they_control_macos_features))
                }
                path == "clipboard/items.jsonl" -> json().run {
                    while (!isEnd) { clips++; tinycastClip(value(), items) }
                }
                path == "learning/ranking.json" -> json().run {
                    members { key -> if (ranking.size < MAX_REFERENCES) ranking[key.take(MAX_KEY)] = date((value() as? Map<*, *>)?.get("anchor")) ?: damaged() else skip() }
                }
                path.startsWith("clipboard/images/") -> Unit // counted from the clip that names it
                isDocumentIn("notes") -> {
                    notes++
                    items.text(R.string.notes, name, content)?.let { items.add(BackupCategory.NOTES, noteTitle(name.removeSuffix(".md"), it), it) }
                }
                isDocumentIn("snippets") -> {
                    snippets++
                    val (snippet, id) = items.markdown(name, content) ?: return
                    if (references.size < MAX_REFERENCES) references["snippet:$name"] = id
                    if (snippet.pinned && pins.size < MAX_REFERENCES) pins += "snippet:$name"
                }
                path == "custom-commands.json" -> items.skip(R.string.custom_commands, KeptText(R.string.backup_they_run_mac_scripts_droidcast_never_imports))
                path == "window-management.json" -> items.skip(R.string.backup_window_layouts, KeptText(R.string.backup_they_arrange_mac_windows))
                path.startsWith("learning/") -> items.skip(R.string.backup_emoji_and_calculator_history, KeptText(R.string.backup_droidcast_imports_only_launcher_ranking))
                else -> items.skip(R.string.backup_unknown_files, KeptText(R.string.backup_this_version_of_droidcast_doesnt_recognize), path)
            }
        }

        AppleArchive.read(input, limits.decodedBytes, limits.files) { path, content ->
            // The manifest can come last, and a file of another version should be reported as that.
            try { entry(path, content) } catch (error: IllegalArgumentException) { failure = failure ?: error }
        }
        val found = version ?: throw ImportFailure(KeptText(R.string.backup_this_archive_isnt_a_tinycast_backup))
        if (found != 2.0) throw ImportFailure(KeptText(R.string.backup_this_backup_uses_tinycast_format_droidcast, BoundedJson.plain(found)))
        failure?.let { throw it }
        // The container has no checksum. Its own totals reveal a file cut between two blocks.
        if (listOf("notes" to notes, "snippets" to snippets, "clipboard" to clips, "quicklinks" to quicklinks).any { (key, count) -> count < ((counts?.get(key) as? Double) ?: 0.0) }) damaged()

        fun resolve(key: String): String? = references[if (key.startsWith("snippet:")) "snippet:" + Normalizer.normalize(key.substringAfterLast('/').removePrefix("snippet:"), Normalizer.Form.NFC)
            else if (key.startsWith("quicklink:")) key.lowercase() else key]
            ?: TINYCAST_COMMANDS[key]
        val resolvedPins = pins.mapNotNull { key -> resolve(key).also { if (it == null) items.skip(R.string.favorites, NO_TARGET, key) } }
        aliases.forEach { (key, alias) -> items.alias(resolve(key), alias, key) }
        ranking.forEach { (key, anchor) ->
            val target = resolve(key)
            // Tinycast adds 100 per use and halves every ten days. The anchor is when that reaches 1.
            val uses = Math.round(Math.exp(minOf(20.0, Math.log(2.0) * (anchor.epochSecond - createdAt.epochSecond) / (10 * 86_400))) / 100)
            when {
                target == null -> items.skip(R.string.backup_ranking, NO_TARGET, key)
                anchor <= createdAt -> items.skip(R.string.backup_ranking, KeptText(R.string.backup_it_had_already_expired), key)
                else -> items.usage[target] = maxOf(items.usage[target] ?: 0, uses.toInt().coerceIn(1, 1000))
            }
        }
        return items.document("Tinycast", resolvedPins)
    }

    private fun quicklink(value: Any?, items: Collector, references: MutableMap<String, String>, pins: MutableList<String>) {
        val link = value as? Map<*, *> ?: damaged()
        val name = link["name"] as? String ?: damaged()
        if (link["isEnabled"] == false) { items.skip(R.string.quicklinks, DISABLED, name); return }
        val id = items.quicklink(link, name, nativeLink(link["link"] as? String ?: damaged())) ?: return
        // The file can repeat one link under any number of ids.
        if (references.size >= MAX_REFERENCES) return
        val key = "quicklink:" + (link["id"] as? String).orEmpty().take(MAX_KEY).lowercase()
        references[key] = id
        if (link["pinnedAt"] != null && pins.size < MAX_REFERENCES) pins += key
    }

    private fun tinycastClip(value: Any?, items: Collector) {
        val clip = value as? Map<*, *> ?: damaged()
        when (clip["kind"]) {
            "text" -> items.clip(clip["text"] as? String ?: damaged(), date(clip["createdAt"]), clip["pinnedAt"] != null)
            "image" -> items.skip(R.string.backup_clipboard_images, TEXT_ONLY)
            "file" -> items.skip(R.string.backup_clipboard_files, KeptText(R.string.backup_they_are_paths_on_your_mac), (clip["text"] as? String).orEmpty().substringAfterLast('/'))
            else -> damaged()
        }
    }

    private fun noteTitle(title: String, body: String): String {
        if (!Regex("Untitled( [0-9]+)?").matches(title)) return title
        return body.take(1024).lineSequence().map { it.trim().trimStart('#', '>', '-', '*', '+', ' ').trim() }.firstOrNull { it.isNotEmpty() }?.cut(120) ?: title
    }

    // MARK: Raycast

    private fun raycast(json: BoundedJson): BackupDocument {
        val items = Collector()
        val pins = ArrayList<String>()
        val aliases = ArrayList<Triple<String?, Any?, String>>()
        json.members { section ->
            when {
                section == "snippets" && json.isObject -> json.members { key ->
                    if (key == "snippets" && json.isArray) json.elements { raycastSnippet(json.value(), items) } else json.skip()
                }
                section == "quicklinks" && json.isObject -> json.members { key ->
                    if (key == "quicklinks" && json.isArray) json.elements { raycastQuicklink(json.value(), items) } else json.skip()
                }
                section == "quicklinks" && json.isArray -> json.elements { raycastQuicklink(json.value(), items) }
                section == "clipboardHistory" && json.isObject -> json.members { key ->
                    if (key == "clipboardEntries" && json.isArray) json.elements { raycastClip(json.value(), items) } else json.skip()
                }
                section == "settings" && json.isObject -> {
                    items.skip(R.string.backup_raycast_settings, KeptText(R.string.backup_they_control_macos_features))
                    json.members { key ->
                        if (key == "commands" && json.isArray) json.elements { raycastCommand(json.value(), items, pins, aliases) } else json.skip()
                    }
                }
                else -> {
                    val value = json.isObject || json.isArray
                    json.skip()
                    if (value) items.skip(R.string.backup_other_raycast_data, KeptText(R.string.backup_droidcast_never_imports_extensions_their), section)
                }
            }
        }
        if (!json.isEnd) damaged()
        aliases.forEach { (target, alias, key) -> items.alias(target, alias, key) }
        return items.document("Raycast", pins)
    }

    private fun raycastSnippet(value: Any?, items: Collector) {
        val snippet = value as? Map<*, *> ?: damaged()
        val name = (snippet["title"] as? String).orEmpty()
        val text = snippet["text"] as? String
        if (text == null) items.skip(R.string.snippets, KeptText(R.string.backup_they_have_no_text), name)
        else items.add(BackupCategory.SNIPPETS, name, text, (snippet["keyword"] as? String).orEmpty().trimmed())
    }

    private fun raycastQuicklink(value: Any?, items: Collector) {
        val link = value as? Map<*, *> ?: damaged()
        items.quicklink(link, (link["name"] as? String).orEmpty(), nativeLink((link["link"] as? String).orEmpty()))
    }

    private fun raycastClip(value: Any?, items: Collector) {
        val clip = value as? Map<*, *> ?: damaged()
        val forms = (clip["items"] as? List<*>).orEmpty().flatMap { ((it as? Map<*, *>)?.get("representations") as? List<*>).orEmpty() }.filterIsInstance<Map<*, *>>()
        val text = forms.firstOrNull { (it["mimeType"] as? String).orEmpty().startsWith("text/plain") }?.get("content") as? String
        if (text.isNullOrEmpty()) items.skip(R.string.backup_clipboard_images_and_files, TEXT_ONLY)
        else items.clip(text, date(clip["createdAt"]), clip["pinned"] == true)
    }

    private fun raycastCommand(value: Any?, items: Collector, pins: MutableList<String>, aliases: MutableList<Triple<String?, Any?, String>>) {
        val command = value as? Map<*, *> ?: damaged()
        val id = (command["id"] as? String).orEmpty()
        // The extension must agree with the command id, so a third-party command can't pose as a built-in one.
        val target = RAYCAST_COMMANDS[id].takeIf { command["extensionId"] == "e:r:" + id.removePrefix("c:r:").substringBefore("::") }
        val name = id.substringAfterLast("::").substringAfterLast('/')
        if (command["macosHotkey"] != null) items.skip(R.string.keyboard_shortcuts, SHORTCUTS, name)
        if (command["favoriteOrder"] != null) { if (target != null) { if (pins.size < MAX_REFERENCES) pins += target } else items.skip(R.string.favorites, NO_TARGET, name) }
        if (!(command["alias"] as? String).isNullOrBlank() && aliases.size < MAX_REFERENCES) aliases += Triple(target, (command["alias"] as String).trimmed().take(MAX_KEY), name.take(MAX_KEY))
    }

    private fun date(value: Any?): Instant? = (value as? String)?.let { runCatching { OffsetDateTime.parse(it).toInstant() }.getOrNull() }

    private class Clip(val text: String, val at: Instant, val pinned: Boolean)

    /** Applies Droidcast's limits while a file is read, and records everything that is left out. */
    private inner class Collector {
        private val kept = LinkedHashMap<String, Pair<BackupCategory, SavedItem>>()
        private val skipped = LinkedHashMap<Pair<Int, KeptText>, Pair<Int, List<KeptText>>>()
        private val clips = PriorityQueue(compareBy<Clip> { it.pinned }.thenBy { it.at })
        private val aliases = LinkedHashMap<String, String>()
        private val counts = HashMap<BackupCategory, Int>()
        private var bytes = 0
        val usage = LinkedHashMap<String, Int>()

        fun skip(@StringRes what: Int, reason: KeptText, name: String = "", called: KeptText? = null) {
            val (count, names) = skipped[what to reason] ?: (0 to emptyList())
            skipped[what to reason] = count + 1 to if (name.isBlank() || names.size >= MAX_NAMES) names else names + (called ?: KeptText.raw(name.replace(Regex("\\s+"), " ").cut(80)))
        }

        /** Returns the item's id here, also when the file repeats it, or null when it was skipped. */
        fun add(category: BackupCategory, title: String, body: String, keyword: String = "", icon: String = "", hidden: Boolean = false): String? {
            val name = title.trimmed()
            val digest = MessageDigest.getInstance("SHA-256").digest(listOf(name, body, keyword).joinToString("\u0000").toByteArray())
            // Derived from the content, so importing the same file again finds the items it added before.
            val id = category.name.lowercase() + ":import-" + digest.take(16).joinToString("") { "%02x".format(it) }
            fun refuse(reason: KeptText): String? { skip(category.title, reason, name.ifEmpty { body.trim() }); return null }
            if (id in kept) { refuse(KeptText(R.string.backup_the_file_lists_them_more_than_once)); return id }
            if (name.isEmpty()) return refuse(KeptText(R.string.backup_they_have_no_name))
            if (name.length > MAX_TITLE) return refuse(KeptText(R.string.backup_their_names_are_longer_than_characters, MAX_TITLE))
            if (body.length > BoundedJson.MAX_TEXT) return refuse(TOO_LONG)
            if ((counts[category] ?: 0) >= MAX_ITEMS) return refuse(KeptText(R.string.backup_droidcast_imports_up_to_of_each_kind, MAX_ITEMS))
            // A keyword Droidcast can't store shouldn't cost the snippet its text.
            val usable = keyword.length <= SnippetRules.MAX_KEYWORD && keyword.none(Char::isWhitespace)
            if (!usable) skip(R.string.backup_snippet_keywords, KeptText(R.string.backup_keywords_are_one_word_of_up_to_characters, SnippetRules.MAX_KEYWORD), name)
            val item = SavedItem(id, name, body, if (usable) keyword else "", icon, hidden)
            val size = ITEM_OVERHEAD + listOf(name, body, item.alias).sumOf { JSONObject.quote(it).toByteArray().size }
            if (bytes + size > MAX_TOTAL) return refuse(KeptText(R.string.backup_the_import_reached_its_mib_limit, MAX_TOTAL shr 20))
            try { validate(category, item) } catch (error: IllegalArgumentException) { return refuse(error.said() ?: KeptText.raw("")) }
            bytes += size
            counts[category] = (counts[category] ?: 0) + 1
            kept[id] = category to item
            return id
        }

        /** [entry] holds what Tinycast or Raycast wrote beside the name and the link. */
        fun quicklink(entry: Map<*, *>, name: String, body: String): String? {
            fun text(vararg keys: String) = keys.firstNotNullOfOrNull { (entry[it] as? String)?.takeIf(String::isNotBlank) }
            val raycast = text("iconName"); val tinycast = text("iconSymbol")
            val icon = raycast?.takeIf { it in icons || QuicklinkIcons.isNumber(it) } ?: tinycast?.let(QuicklinkIcons.symbols::get)
            val id = add(BackupCategory.LINKS, name, body, icon = icon.orEmpty(), hidden = entry["showsInRootSearch"] == false) ?: return null
            if (icon == null && (raycast ?: tinycast) != null) skip(R.string.itemfiles_quicklink_icons, KeptText(R.string.itemfiles_droidcast_doesnt_have_them), name)
            if (text("openWithBundleID", "openWith", "applicationId") != null) skip(R.string.backup_quicklink_apps, DEFAULT_APP, name)
            return id
        }

        /** One unusable document is listed instead of refusing the whole file. */
        fun text(@StringRes what: Int, name: String, content: InputStream): String? = try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(LimitedInput(content, MAX_DOCUMENT, TOO_LONG).readBytes())).toString()
        } catch (error: ImportFailure) { skip(what, error.said, name); null }
        catch (_: CharacterCodingException) { skip(what, KeptText(R.string.backup_they_arent_readable_text), name); null }

        fun markdown(name: String, content: InputStream): Pair<SnippetFile.Snippet, String>? {
            val text = text(R.string.snippets, name, content) ?: return null
            val snippet = try { SnippetFile.parse(name, text) } catch (error: ImportFailure) { skip(R.string.snippets, error.said, name); return null }
            if (!snippet.enabled) { skip(R.string.snippets, DISABLED, snippet.name); return null }
            val id = add(BackupCategory.SNIPPETS, snippet.name, snippet.text, snippet.keyword) ?: return null
            if (snippet.confirms) skip(R.string.backup_snippet_messages, KeptText(R.string.backup_tinycast_showed_one_after_inserting_them), snippet.name)
            return snippet to id
        }

        /** Keeps the pinned and most recent texts, because a history can be far longer than Droidcast's collection. */
        fun clip(text: String, at: Instant?, pinned: Boolean) {
            if (text.isBlank()) { skip(BackupCategory.CLIPS.title, KeptText(R.string.backup_they_are_empty)); return }
            if (text.length > BoundedJson.MAX_TEXT) { skip(BackupCategory.CLIPS.title, TOO_LONG, text.cut(60)); return }
            val clip = Clip(text, at ?: Instant.EPOCH, pinned)
            clips.firstOrNull { it.text == text }?.let { same ->
                skip(BackupCategory.CLIPS.title, KeptText(R.string.backup_the_file_lists_them_more_than_once))
                clips.remove(same)
                clips += Clip(text, maxOf(same.at, clip.at), same.pinned || pinned)
                return
            }
            clips += clip
            if (clips.size > MAX_CLIPS) { clips.poll(); skip(BackupCategory.CLIPS.title, KeptText(R.string.backup_droidcast_keeps_up_to_the_pinned_and_newest, MAX_CLIPS)) }
        }

        fun alias(target: String?, value: Any?, key: String) {
            val alias = (value as? String).orEmpty().trim().lowercase()
            if (alias.isEmpty()) return
            val label = "$alias → ${kept[target]?.second?.title ?: key}"
            val owner = aliasOwner(alias)
            when {
                target == null -> skip(R.string.backup_aliases, NO_TARGET, label)
                !ALIAS.matches(alias) -> skip(R.string.backup_aliases, KeptText(R.string.backup_droidcast_aliases_are_one_word_of_letters), label)
                owner != null && owner.first != target -> skip(R.string.backup_aliases, KeptText(R.string.backup_they_are_already_in_use_here), alias, KeptText(R.string.backup_used_by, alias, owner.second))
                alias in aliases.values || target in aliases -> skip(R.string.backup_aliases, KeptText(R.string.backup_another_imported_alias_took_the_same_place), label)
                else -> aliases[target] = alias
            }
        }

        fun document(source: String, pins: List<String>): BackupDocument {
            val pinned = LinkedHashSet(pins)
            clips.sortedWith(compareByDescending<Clip> { it.pinned }.thenByDescending { it.at }).forEach { clip ->
                val title = clip.text.lineSequence().first { it.isNotBlank() }.trim().cut(60)
                add(BackupCategory.CLIPS, title, clip.text)?.let { if (clip.pinned) pinned += it }
            }
            fun items(category: BackupCategory) = kept.values.filter { it.first == category }.map { it.second }
            val data = BackupData(notes = items(BackupCategory.NOTES), links = items(BackupCategory.LINKS), clips = items(BackupCategory.CLIPS),
                pins = pinned, aliases = aliases, usage = usage, snippets = items(BackupCategory.SNIPPETS), shortcuts = ShortcutConfiguration(emptyMap()))
            val categories = BackupCategory.entries.filter { data.count(it) > 0 }.toSet()
            return BackupDocument(data, categories, source, skipped.map { (key, value) -> ImportSkip(key.first, key.second, value.first, value.second) })
        }
    }

    companion object {
        const val MAX_CLIPS = 100
        private const val MAX_ITEMS = 2000
        private const val MAX_TITLE = 512
        private const val MAX_NAMES = 200
        private const val MAX_REFERENCES = 5000
        /** Longer than any key that names something here, so a cut key still names nothing. */
        private const val MAX_KEY = 1024
        private const val ITEM_OVERHEAD = 160
        private const val MAX_HOST_LINK = 2048
        /** Leaves room under the backup limit for pins, aliases and ranking, so an import can be exported again. */
        private const val MAX_TOTAL = BackupCodec.MAX_BYTES - 1024 * 1024
        /** The longest text in its widest encoding, plus a snippet's settings block. */
        private const val MAX_DOCUMENT = BoundedJson.MAX_TEXT * 3L + 8192

        private val TOO_LONG = KeptText(R.string.backup_they_are_longer_than_characters, BoundedJson.MAX_TEXT)
        private val DISABLED = KeptText(R.string.backup_they_were_turned_off_in_tinycast)
        private val NO_TARGET = KeptText(R.string.backup_they_belong_to_mac_apps_or_commands)
        private val SHORTCUTS = KeptText(R.string.backup_they_use_mac_keys_record_new_ones_in)
        private val TEXT_ONLY = KeptText(R.string.backup_only_text_clips_are_imported)
        private val DEFAULT_APP = KeptText(R.string.backup_the_mac_app_they_opened_in_isnt_available)
        private val ALIAS = Regex("[a-z][a-z0-9_-]{0,23}")
        /** Tinycast opens `example.com/path` as a website too. */
        private val BARE_HOST = Regex("[^\\s/:?#.]+(\\.[^\\s/:?#.]+)*\\.\\p{L}{2,}(:[0-9]+)?([/?#]\\S*)?")

        private val PLACEHOLDER = Regex("\\{[^{}]*\\}")
        private val UNNAMED = Regex("\\{\\s*(argument|query)\\s*\\}", RegexOption.IGNORE_CASE)
        private val LISTS = setOf("quicklinks", "snippets")
        private val CHOOSE = KeptText(R.string.backup_choose_a_droidcast_backup_a_tinycast_backup)

        /** A link from Tinycast or Raycast as Droidcast keeps it. */
        fun nativeLink(link: String): String {
            // Droidcast labels {query} "Search terms". Tinycast and Raycast write an unnamed argument.
            val filled = link.trimmed().replace(UNNAMED, "{query}")
            return if (filled.length <= MAX_HOST_LINK && BARE_HOST.matches(filled.replace(PLACEHOLDER, "_"))) "https://$filled" else filled
        }

        private val TINYCAST_COMMANDS = mapOf(
            "command:search-emoji" to "emoji", "command:search-files" to "search-files", "command:create-note" to "new-note",
            "command:create-quicklink" to "new-link", "command:search-snippets" to "search-snippets", "command:create-snippet" to "new-snippet",
            "command:export-settings" to "backup-export", "command:import-settings" to "backup-import",
            "command:check-for-updates" to "check-updates", "command:settings" to "app-settings")
        /** The built-in command ids Tinycast's own Raycast importer recognizes. */
        private val RAYCAST_COMMANDS = listOf("search", "emojiPicker", "searchEmoji", "searchEmojiAndSymbols").associate { "c:r:emoji-picker::-::$it" to "emoji" } +
            listOf("search", "searchFiles", "fileSearch").associate { "c:r:file-search::-::$it" to "search-files" } +
            mapOf("c:r:notes::-::createNote" to "new-note", "c:r:snippets::-::searchSnippets" to "search-snippets", "c:r:snippets::-::createSnippet" to "new-snippet")

        /** [BoundedJson] cuts a text just past the limit. Trimming that could make it look like a whole one. */
        private fun String.trimmed() = if (length > BoundedJson.MAX_TEXT) this else trim()
        /** Never ends in half of an emoji, which Android draws as a broken character. */
        private fun String.cut(length: Int) = take(length).trimEnd(Char::isHighSurrogate)

        fun validateForBackup(category: BackupCategory, item: SavedItem) {
            val items = listOf(item)
            BackupCodec.encode(when (category) {
                BackupCategory.NOTES -> BackupData(notes = items)
                BackupCategory.LINKS -> BackupData(links = items)
                BackupCategory.CLIPS -> BackupData(clips = items)
                else -> BackupData(snippets = items)
            }, setOf(category))
        }
    }
}

/**
 * For a merge, drops the clips that don't fit beside the saved ones. A clipboard history is longer than
 * Droidcast's collection, so refusing the whole merge would make nearly every import fail.
 */
internal fun BackupDocument.fitting(saved: List<SavedItem>, policy: RestorePolicy): BackupDocument {
    if (source == null || policy == RestorePolicy.REPLACE) return this
    var room = ForeignImport.MAX_CLIPS - saved.size
    val clips = data.clips.filter { clip -> saved.any { it.id == clip.id || (it.title == clip.title && it.body == clip.body && it.alias == clip.alias) } || room-- > 0 }
    val dropped = data.clips.map { it.id }.toSet() - clips.map { it.id }.toSet()
    return copy(data = data.copy(clips = clips, pins = data.pins - dropped))
}

/** Tinycast's Markdown snippet file. Ported from its SnippetMarkdownSerializer, whose strictness it keeps. */
internal object SnippetFile {
    class Snippet(val name: String, val text: String, val keyword: String, val enabled: Boolean, val pinned: Boolean, val confirms: Boolean)

    fun write(item: SavedItem, pinned: Boolean) = buildString {
        append("---\nname: ").append(quote(item.title)).append('\n')
        if (item.alias.isNotEmpty()) append("keyword: ").append(quote(item.alias)).append('\n')
        append("enabled: true\nshow_confirmation: false\n")
        if (pinned) append("pinned: true\n")
        append("---\n").append(item.body)
    }
    private fun quote(text: String) = "\"" + text.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r").replace("\t", "\\t") + "\""

    private val breaks = Regex("\r\n|\r|\n")

    fun parse(file: String, content: String): Snippet {
        val fallback = file.removeSuffix(".md").replace('-', ' ').split(' ').joinToString(" ") { word -> word.replaceFirstChar { it.uppercaseChar() } }
        val ends = breaks.findAll(content).iterator()
        var start = 0
        fun line(): String? {
            if (start > content.length) return null
            val end = if (ends.hasNext()) ends.next().range else content.length..content.length
            return content.substring(start, end.first).also { start = end.last + 1 }
        }
        if (line() != "---") return Snippet(fallback, content, "", enabled = true, pinned = false, confirms = false)
        val values = HashMap<String, String>()
        while (true) {
            val line = line() ?: unreadable()
            if (line == "---") break
            if (line.isBlank()) continue
            val key = line.substringBefore(':', "").trim().lowercase()
            if (key !in setOf("name", "keyword", "enabled", "show_confirmation", "pinned") || key in values) unreadable()
            values[key] = line.substringAfter(':').trim()
        }
        fun flag(key: String, default: Boolean) = when (values[key]) { null -> default; "true" -> true; "false" -> false; else -> unreadable() }
        return Snippet(values["name"]?.let(::quoted)?.takeIf(String::isNotBlank) ?: fallback, content.substring(minOf(start, content.length)),
            values["keyword"]?.let(::quoted).orEmpty(), flag("enabled", true), flag("pinned", false), flag("show_confirmation", false))
    }

    private fun quoted(value: String): String {
        if (value.length < 2 || value.first() != '"') unreadable()
        val text = StringBuilder()
        var at = 1
        while (at < value.length) {
            when (val char = value[at++]) {
                '"' -> if (at == value.length) return text.toString() else unreadable()
                '\t' -> unreadable()
                '\\' -> when (val escape = value.getOrNull(at++)) {
                    '\\', '"' -> text.append(escape)
                    'n' -> text.append('\n')
                    'r' -> text.append('\r')
                    't' -> text.append('\t')
                    else -> unreadable()
                }
                else -> text.append(char)
            }
        }
        unreadable()
    }

    private fun unreadable(): Nothing = throw ImportFailure(KeptText(R.string.backup_their_settings_block_cant_be_read))
}
