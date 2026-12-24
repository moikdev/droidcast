package dev.tinycast.android

/** What Droidcast knows about its commands when a file is applied. */
internal data class CommandNames(val titles: Map<String, String> = emptyMap(), val aliases: Map<String, String> = emptyMap())

/**
 * One reconciliation of the app, the file and the values both last agreed on.
 * [conflicts] lists keys changed on both sides. Until a side is chosen, nothing here may be applied.
 */
internal class SettingsFilePlan(val settings: AppSettings, val text: String?, val conflicts: List<SettingChange>, val issues: List<FileIssue>) {
    companion object {
        fun make(base: MirroredSettings, app: AppSettings, contents: SettingsFileSchema.Contents, names: CommandNames,
                 linkAliases: Map<String, String> = emptyMap(), prefer: SettingsSide? = null): SettingsFilePlan {
            val mine = app.mirrored(); val theirs = contents.values
            val conflicts = mutableListOf<SettingChange>()
            val merged = buildMap<SettingsPath, Json> {
                for (path in base.keys + mine.keys + theirs.keys) {
                    val unusable = path.indices.firstNotNullOfOrNull { contents.unusable[path.take(it + 1)] }
                    val value = when {
                        mine[path] == theirs[path] || base[path] == mine[path] -> theirs[path]
                        base[path] == theirs[path] && unusable == null -> mine[path]
                        else -> {
                            conflicts += SettingChange(path.joinToString("."), mine[path], unusable ?: theirs[path], unusable != null)
                            if (prefer == SettingsSide.FILE) theirs[path] else mine[path]
                        }
                    }
                    if (value != null) put(path, value)
                }
            }
            val (settings, taken) = settle(app, app.with(merged), names, linkAliases)
            // A value that lost to an existing alias or shortcut stays in the file, where its owner can fix it.
            val target = settings.mirrored().toMutableMap()
            taken.keys.forEach { path -> theirs[path]?.let { target[path] = it } ?: target.remove(path) }
            val issues = contents.issues + taken.map { (path, message) -> FileIssue(line(contents.root, path), path.joinToString("."), message) }
            return SettingsFilePlan(settings, if (target == theirs) null else SettingsFileSchema.write(contents.root, theirs, target), conflicts, issues.sortedBy { it.line })
        }

        private fun line(root: Json.Object, path: SettingsPath): Int =
            path.fold(root as Json?) { node, name -> (node as? Json.Object)?.members?.get(name) }?.line ?: 0

        /** Refuses new aliases and shortcuts that something else already holds, and says who holds them. */
        fun settle(app: AppSettings, wanted: AppSettings, names: CommandNames, linkAliases: Map<String, String>): Pair<AppSettings, Map<SettingsPath, KeptText>> {
            fun taken(value: String, holder: String): KeptText = if (holder == ShortcutRules.PALETTE) KeptText(R.string.backup_is_already_used_by_the_palette, value)
            else names.titles[holder]?.let { KeptText(R.string.backup_is_already_used_by, value, it) } ?: when (holder.substringBefore(':')) {
                "links" -> KeptText(R.string.backup_is_already_used_by_one_of_your_quicklinks, value)
                "notes" -> KeptText(R.string.backup_is_already_used_by_one_of_your_notes, value)
                "snippets" -> KeptText(R.string.backup_is_already_used_by_one_of_your_snippets, value)
                "clips" -> KeptText(R.string.backup_is_already_used_by_one_of_your_clips, value)
                "files" -> KeptText(R.string.backup_is_already_used_by_one_of_your_files, value)
                "ext" -> KeptText(R.string.backup_is_already_used_by_an_extension_command, value)
                "app" -> KeptText(R.string.backup_is_already_used_by_an_app, value)
                else -> KeptText(R.string.backup_is_already_used_by, value, holder)
            }
            val (shortcuts, busyShortcuts) = settle(app.shortcuts, wanted.shortcuts) { chord ->
                if (chord.trigger == ShortcutTrigger.DOUBLE_TAP && chord.side == ModifierSide.ANY)
                    setOf(chord.copy(side = ModifierSide.LEFT), chord.copy(side = ModifierSide.RIGHT)) else setOf(chord)
            }
            if (shortcuts.size > ShortcutRules.MAX_BINDINGS) throw SettingsFileError(KeptText(R.string.backup_there_are_more_than_shortcuts, ShortcutRules.MAX_BINDINGS))
            val defaults = names.aliases + linkAliases
            val (_, busyAliases) = settle(defaults + app.aliases, defaults + wanted.aliases) { if (it.isEmpty()) emptySet() else setOf(it) }
            val aliases = wanted.aliases.toMutableMap()
            busyAliases.keys.forEach { id -> app.aliases[id]?.let { aliases[id] = it } ?: aliases.remove(id) }
            val taken = buildMap {
                busyShortcuts.forEach { (id, holder) ->
                    val path = if (id == ShortcutRules.PALETTE) SettingsFileSchema.LAUNCHER_SHORTCUT else SettingsFileSchema.recordPath(id)!! + "shortcut"
                    put(path, taken(ChordSpelling.write(wanted.shortcuts.getValue(id)), holder))
                }
                busyAliases.forEach { (id, holder) ->
                    put(SettingsFileSchema.recordPath(id)!! + "alias", taken(wanted.aliases[id] ?: defaults[id].orEmpty(), holder))
                }
            }
            return wanted.copy(shortcuts = shortcuts, aliases = aliases) to taken
        }

        /** Values that did not change keep their claim. A changed value whose claim is held goes back, which can free or take others. */
        private fun <V> settle(app: Map<String, V>, wanted: Map<String, V>, claims: (V) -> Set<Any>): Pair<Map<String, V>, Map<String, String>> {
            val result = wanted.toMutableMap()
            val owners = HashMap<Any, String>()
            val refused = linkedMapOf<String, String>()
            val (changed, same) = wanted.keys.partition { app[it] != wanted[it] }
            same.forEach { id -> claims(wanted.getValue(id)).forEach { owners.putIfAbsent(it, id) } }
            fun refuse(id: String, holder: String) {
                claims(result.getValue(id)).forEach { if (owners[it] == id) owners.remove(it) }
                refused[id] = holder
                app[id]?.let { result[id] = it } ?: result.remove(id)
            }
            val pending = ArrayDeque(changed); val movable = changed.toSet()
            while (pending.isNotEmpty()) {
                val id = pending.removeFirst()
                val wants = result[id]?.let(claims) ?: continue
                val holder = wants.firstNotNullOfOrNull { claim -> owners[claim]?.takeIf { it != id } }
                when {
                    holder == null -> wants.forEach { owners[it] = id }
                    id !in refused -> { refuse(id, holder); pending.addFirst(id) }
                    holder in movable && holder !in refused -> { refuse(holder, id); pending.addFirst(holder); pending.addFirst(id) }
                }
            }
            return result to refused
        }
    }
}
