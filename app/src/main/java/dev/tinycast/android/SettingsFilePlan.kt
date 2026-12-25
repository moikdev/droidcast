package dev.tinycast.android

/** What Droidcast knows about its commands when a file is applied. */
internal data class CommandNames(val titles: Map<String, String> = emptyMap(), val aliases: Map<String, String> = emptyMap())

/**
 * One reconciliation of the app, the file and the values both last agreed on.
 * [conflicts] lists keys changed on both sides. Until a side is chosen, nothing here may be applied.
 * [held] is what the file holds before [text] is written, without the values that were refused.
 */
internal class SettingsFilePlan(val settings: AppSettings, val text: String?, val held: MirroredSettings, val conflicts: List<SettingChange>, val issues: List<FileIssue>) {
    companion object {
        /** [sent] is what an unconfirmed write was carrying. Those values in the file came from the app, not from someone else. */
        fun make(base: MirroredSettings, app: AppSettings, contents: SettingsFileSchema.Contents, names: CommandNames,
                 linkAliases: Map<String, String> = emptyMap(), prefer: SettingsSide? = null, sent: MirroredSettings? = null): SettingsFilePlan {
            val mine = app.mirrored(); val theirs = contents.values
            val conflicts = mutableListOf<SettingChange>()
            val merged = buildMap<SettingsPath, Json> {
                for (path in base.keys + mine.keys + theirs.keys) {
                    val unusable = path.indices.firstNotNullOfOrNull { contents.unusable[path.take(it + 1)] }
                    val agreed = if (sent != null && sent[path] == theirs[path]) theirs[path] else base[path]
                    val value = when {
                        mine[path] == theirs[path] || agreed == mine[path] -> theirs[path]
                        agreed == theirs[path] && unusable == null -> mine[path]
                        else -> {
                            conflicts += SettingChange(path.joinToString("."), SettingsFileSchema.show(mine[path]),
                                if (unusable == null) SettingsFileSchema.show(theirs[path]) else SettingsFileSchema.show(unusable) + " (can't be used)")
                            if (prefer == SettingsSide.FILE) theirs[path] else mine[path]
                        }
                    }
                    if (value != null) put(path, value)
                }
            }
            val (settings, taken) = settle(app, app.with(merged), names, linkAliases)
            // A value that lost to an existing alias or shortcut stays in the file, where its owner can fix it.
            val target = settings.mirrored().toMutableMap()
            val held = theirs.toMutableMap()
            taken.keys.forEach { path ->
                target[path]?.let { held[path] = it } ?: held.remove(path)
                theirs[path]?.let { target[path] = it } ?: target.remove(path)
            }
            val issues = contents.issues + taken.map { (path, message) -> FileIssue(line(contents.root, path), path.joinToString("."), message) }
            return SettingsFilePlan(settings, if (target == theirs) null else SettingsFileSchema.write(contents.root, theirs, target), held, conflicts, issues.sortedBy { it.line })
        }

        private fun line(root: Json.Object, path: SettingsPath): Int =
            path.fold(root as Json?) { node, name -> (node as? Json.Object)?.members?.get(name) }?.line ?: 0

        /** Refuses new aliases and shortcuts that something else already holds, and says who holds them. */
        fun settle(app: AppSettings, wanted: AppSettings, names: CommandNames, linkAliases: Map<String, String>): Pair<AppSettings, Map<SettingsPath, String>> {
            fun owner(id: String) = if (id == ShortcutRules.PALETTE) "the palette" else names.titles[id] ?: when (id.substringBefore(':')) {
                "links" -> "one of your quicklinks"; "notes" -> "one of your notes"; "snippets" -> "one of your snippets"
                "clips" -> "one of your clips"; "custom" -> "one of your custom commands"; "files" -> "one of your files"; "ext" -> "an extension command"; "app" -> "an app"; else -> id
            }
            val (shortcuts, busyShortcuts) = settle(app.shortcuts, wanted.shortcuts) { chord ->
                if (chord.trigger == ShortcutTrigger.DOUBLE_TAP && chord.side == ModifierSide.ANY)
                    setOf(chord.copy(side = ModifierSide.LEFT), chord.copy(side = ModifierSide.RIGHT)) else setOf(chord)
            }
            if (shortcuts.size > ShortcutRules.MAX_BINDINGS) throw SettingsFileError("There are more than ${ShortcutRules.MAX_BINDINGS} shortcuts.")
            val defaults = names.aliases + linkAliases
            val (_, busyAliases) = settle(defaults + app.aliases, defaults + wanted.aliases) { if (it.isEmpty()) emptySet() else setOf(it) }
            val aliases = wanted.aliases.toMutableMap()
            busyAliases.keys.forEach { id -> app.aliases[id]?.let { aliases[id] = it } ?: aliases.remove(id) }
            val taken = buildMap {
                busyShortcuts.forEach { (id, holder) ->
                    val path = if (id == ShortcutRules.PALETTE) SettingsFileSchema.LAUNCHER_SHORTCUT else SettingsFileSchema.recordPath(id)!! + "shortcut"
                    put(path, "“${ChordSpelling.write(wanted.shortcuts.getValue(id))}” is already used by ${owner(holder)}.")
                }
                busyAliases.forEach { (id, holder) ->
                    val alias = wanted.aliases[id] ?: defaults[id].orEmpty()
                    put(SettingsFileSchema.recordPath(id)!! + "alias", "“$alias” is already used by ${owner(holder)}.")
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
