package dev.tinycast.android

import androidx.annotation.StringRes

/** What Android reports about one on-screen element. This seam lets the rules below run in unit tests. */
internal interface ScreenElement {
    /** A password or text field. Nothing in it is read. */
    val isPrivate: Boolean
    val isVisible: Boolean
    val isEnabled: Boolean
    val isClickable: Boolean
    val isLongClickable: Boolean
    /** Null when the element is not a switch or checkbox. */
    val checked: Boolean?
    val type: String
    val label: CharSequence?
    val customActions: List<Pair<Int, CharSequence?>>
    val childCount: Int
    fun child(index: Int): ScreenElement?
    /** Reads the element again from the app. False when it no longer exists. */
    fun refresh(): Boolean
}

internal enum class MenuActionKind(@StringRes private val title: Int) {
    TAP(R.string.mcp_tap), HOLD(R.string.mcp_touch_and_hold), CUSTOM(R.string.mcp_run_app_action);
    val verb get() = tr(title)
}

/** One thing the app in front lets you do. Two readings describe the same control only if every field is equal. */
internal data class MenuAction(
    val title: String, val detail: String, val kind: MenuActionKind, val customId: Int, val checked: Boolean?,
    val path: List<Int>, val type: String,
    /** The text after this control, so a reused "Delete" button in a changed list is not taken for the old one. */
    val next: String? = null
) {
    // Screen text must not reach a log or crash report through string formatting.
    override fun toString() = "MenuAction"
}

internal class ScreenReading(val found: List<Pair<MenuAction, ScreenElement>>, val truncated: Boolean)

/**
 * Lists the labelled actions of a window without touching it. Like Tinycast's cold menu walk, it is
 * bounded by depth, count and time, and returns less rather than waiting.
 */
internal class MenuReader(private val now: () -> Long) {
    private class Node(val element: ScreenElement, val path: List<Int>, val text: String?, val children: List<Node>) {
        private val offered = if (element.isVisible) element.customActions else emptyList()
        val cut = offered.size > MAX_CUSTOM
        val custom = offered.take(MAX_CUSTOM).mapNotNull { (id, label) -> clean(label)?.let { id to it } }
        val acts = element.isVisible && (element.isClickable || element.isLongClickable || custom.isNotEmpty())
        /** A row's switch often sits inside the row that is tapped. */
        val checked: Boolean? = element.checked ?: children.firstNotNullOfOrNull { child -> child.checked.takeIf { !child.acts } }
        /** Its own text, or what is written inside it apart from controls of their own. */
        fun texts(): List<String> = text?.let(::listOf) ?: children.filter { !it.acts }.flatMap { it.texts() }
    }

    /** Text read since the last control, which is usually what the next control belongs to. */
    private class Heading(private val parent: Heading?) {
        val texts = ArrayList<String>()
        var closed = false
        fun add(text: String) { if (closed) { texts.clear(); closed = false }; texts += text }
        fun text(): String = if (texts.isEmpty()) parent?.text().orEmpty() else join(texts.takeLast(2))
    }

    private var count = 0
    private var deadline = 0L
    private var truncated = false
    private val spoken = ArrayList<String>()
    private val found = ArrayList<Triple<MenuAction, ScreenElement, Int>>()

    fun read(root: ScreenElement): ScreenReading {
        deadline = now() + MAX_MILLIS
        walk(root, emptyList())?.let { list(it, Heading(null)) }
        return ScreenReading(found.map { (action, element, end) -> action.copy(next = spoken.getOrNull(end)) to element }, truncated)
    }

    private fun walk(element: ScreenElement, path: List<Int>): Node? {
        count++
        // Checked before anything else is asked of the element, and its children are skipped with it.
        if (element.isPrivate) return null
        val children = ArrayList<Node>()
        val childCount = element.childCount
        if (path.size >= MAX_DEPTH) {
            if (childCount > 0) truncated = true
        } else {
            for (index in 0 until childCount) {
                if (count >= MAX_ELEMENTS || now() >= deadline) { truncated = true; break }
                element.child(index)?.let { walk(it, path + index) }?.let(children::add)
            }
        }
        return Node(element, path, if (element.isVisible) clean(element.label) else null, children).also { if (it.cut) truncated = true }
    }

    /** Returns whether anything inside can be activated. */
    private fun list(node: Node, heading: Heading): Boolean {
        val inner = Heading(heading)
        if (!node.acts) {
            node.text?.let { inner.add(it); spoken += it }
            var acts = false
            node.children.forEach { if (list(it, inner)) acts = true }
            if (acts) heading.closed = true else inner.texts.forEach(heading::add)
            return acts
        }
        val texts = node.texts()
        val title = texts.firstOrNull()
        val from = found.size
        if (node.element.isEnabled) {
            fun add(title: String, detail: String, kind: MenuActionKind, id: Int = 0) {
                // The list is searched on every key press, so an app cannot make it longer than a screen could need.
                if (found.size >= MAX_ELEMENTS) { truncated = true; return }
                found += Triple(MenuAction(title, detail, kind, id, node.checked, node.path, node.element.type), node.element, 0)
            }
            if (title != null) {
                val detail = join(texts.drop(1)).ifEmpty { heading.text() }
                if (node.element.isClickable) add(title, detail, MenuActionKind.TAP)
                if (node.element.isLongClickable) add(title, detail, MenuActionKind.HOLD)
            }
            node.custom.forEach { (id, label) -> add(label, join(texts).ifEmpty { heading.text() }, MenuActionKind.CUSTOM, id) }
        }
        val own = found.size
        node.text?.let { spoken += it }
        // Give each child the row's title without letting sibling subtitle text leak across to nested controls.
        node.children.forEach { list(it, Heading(heading).apply { title?.let(::add) }) }
        for (index in from until own) found[index] = found[index].copy(third = spoken.size)
        heading.closed = true
        return true
    }

    companion object {
        const val MAX_ELEMENTS = 2000
        const val MAX_DEPTH = 50
        const val MAX_MILLIS = 1000L
        const val MAX_CUSTOM = 20
        const val MAX_LABEL = 160
        // Direction overrides could make a label read as something else.
        private val noise = Regex("[\\s\\p{Cntrl}\\u202A-\\u202E\\u2066-\\u2069]+")
        private fun clean(text: CharSequence?): String? = text?.take(1000)?.replace(noise, " ")?.trim()?.take(MAX_LABEL)?.ifEmpty { null }
        private fun join(texts: List<String>) = texts.joinToString(", ").take(MAX_LABEL)

        /** Asks the app for this one element again, right before it is activated. */
        fun stillOffers(element: ScreenElement, action: MenuAction): Boolean {
            // Until refresh, the element still has the text it had when it was found.
            val text = clean(element.label)
            return element.refresh() && !element.isPrivate &&
                element.isVisible && element.isEnabled && (element.checked == null || element.checked == action.checked) && element.type == action.type &&
                // The app may have put something else in this element since, such as another message with the same "Archive" action.
                clean(element.label) == text && when (action.kind) {
                    MenuActionKind.TAP -> element.isClickable
                    MenuActionKind.HOLD -> element.isLongClickable
                    MenuActionKind.CUSTOM -> element.customActions.any { it.first == action.customId && clean(it.second) == action.title }
                }
        }

        fun search(actions: List<MenuAction>, query: String): List<MenuAction> = if (query.isBlank()) actions else actions.mapNotNull { action ->
            val detail = CommandSearch.score(query, action.detail).let { if (it < 0) -1 else it / 2 }
            maxOf(CommandSearch.score(query, action.title), detail).takeIf { it >= 0 }?.let { action to it }
        }.sortedByDescending { it.second }.map { it.first }
    }
}
