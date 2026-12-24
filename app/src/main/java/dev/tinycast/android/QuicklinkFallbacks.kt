package dev.tinycast.android

/**
 * Quicklinks that can take whatever was typed, offered under every result. Follows Tinycast's launcher
 * fallbacks (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar).
 */
internal object QuicklinkFallbacks {
    private const val PREFIX = "fallback-"
    private const val TITLE_LIMIT = 72

    /** A quicklink can be a result and a fallback at once, so its second row needs its own id. */
    fun isRow(id: String) = id.startsWith(PREFIX)
    fun linkId(id: String) = id.removePrefix(PREFIX)

    fun accepting(links: List<SavedItem>): List<SavedItem> = links.filter { item ->
        '{' in item.body && QuicklinkTemplate.of(item.body).let { it.readsSelection || it.arguments.any { field -> field.options.isEmpty() } }
    }

    fun rows(links: List<SavedItem>, query: String, pins: Set<String>): List<Command> =
        links.sortedWith(compareBy({ it.id !in pins }, { it.title.lowercase() })).map {
            quicklinkCommand(it).copy(id = PREFIX + it.id, alias = "", argument = query.trim())
        }

    fun title(query: String): String {
        val text = query.trim()
        val shown = if (text.length <= TITLE_LIMIT) text else "${text.take(TITLE_LIMIT / 2)}…${text.takeLast(TITLE_LIMIT / 2 - 1)}"
        return tr(R.string.launcher_use_with, shown)
    }
}

/** What a link asks for, read from its text alone: the clipboard is not touched. */
internal class QuicklinkTemplate private constructor(val arguments: List<TemplateEngine.Argument>, val readsSelection: Boolean) {
    companion object {
        private val moment = java.time.Instant.EPOCH.atZone(java.time.ZoneOffset.UTC)

        fun of(body: String): QuicklinkTemplate = try {
            TemplateEngine.expand(body, TemplateEngine.Context({ "" }, "", moment, java.util.Locale.ROOT, { "" }), encode = true)
                .let { QuicklinkTemplate(it.arguments, it.readsSelection) }
        } catch (_: TemplateEngine.TooLarge) { QuicklinkTemplate(emptyList(), false) }
    }
}
