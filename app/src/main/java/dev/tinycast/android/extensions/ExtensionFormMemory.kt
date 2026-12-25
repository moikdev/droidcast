package dev.tinycast.android.extensions

import dev.tinycast.android.Command
import dev.tinycast.android.Kind
import dev.tinycast.android.R
import dev.tinycast.android.tr
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File

/** Longer drafts and longer remembered values are not kept. Cutting them would lose text without saying so. */
internal const val FORM_MEMORY_LIMIT = 256 * 1024
internal const val DRAFT_KEY = "form-draft-"
internal const val STORED_KEY = "form-values-"

/**
 * What one running command keeps of its forms: a draft of its first form, and the values its fields ask to remember.
 * Raycast supports drafts only for a command's first form, never for one it pushes later. Passwords are never read.
 * [resumed] says that this run was opened from the draft, so submitting uses it up. Another run leaves it alone.
 */
internal class ExtensionFormMemory(command: String, private val resumed: Boolean, private val read: (String) -> String?, private val write: (String, String?) -> Unit) {
    private val draftKey = DRAFT_KEY + command
    private val storedKey = STORED_KEY + command
    private val typed = FormEditorValues()
    private var form: JSONObject? = null
    private var ended = false
    /** The values and the saved draft from before the first edit. Typing something and taking it back leaves no trace. */
    private var before: Pair<String, String?>? = null

    fun published(tree: JSONObject) {
        form = rootForm(tree)?.takeIf { it.props().optBoolean("enableDrafts") }
        form?.let { root -> formFields(root).forEach { (owner, field) -> typed.observe(owner, root, formFieldValue(field), formEditsAnswered(field)) } }
    }
    /** An edit the person made. The extension's own changes do not start a draft. */
    fun edited(owner: FormFieldOwner, value: Any) {
        val root = form ?: return
        if (owner.rootId != root.optString("id")) return
        if (before == null && owner.type != "Form.PasswordField") before = draftValues(root).toString() to read(draftKey)
        typed.edit(owner, value)
    }
    /** Keeps the draft of an unsent form. False when it is too long to keep. [last] ends this command's right to save. */
    fun leave(last: Boolean): Boolean {
        val root = form; val start = before
        if (ended || root == null || start == null) { ended = ended || last; return true }
        ended = last
        val values = draftValues(root)
        val draft = when {
            values.toString() == start.first -> start.second
            values.keys().asSequence().all { blank(values.get(it)) } -> null
            else -> JSONObject().put("values", values).put("summary", summary(root)).toString()
        }
        if (draft != null && draft.length > FORM_MEMORY_LIMIT) return false
        if (draft != read(draftKey)) write(draftKey, draft)
        return true
    }
    /** The extension is about to receive the form on screen. Returns what its fields remember from now on, if that changed. */
    fun submitted(tree: JSONObject?): String? {
        val sent = activeRoot(tree)?.takeIf { it.optString("type") == "Form" } ?: return null
        if (sent.optString("id") == rootForm(tree)?.optString("id")) {
            val kept = if (resumed) null else before?.second ?: read(draftKey).takeIf { before == null }
            before = null
            if (kept != read(draftKey)) write(draftKey, kept)
        }
        val asked = formFields(sent).filter { (owner, field) -> owner.type != "Form.PasswordField" && field.props().opt("storeValue") == true }
        if (asked.isEmpty()) return null
        val stored = savedForm(read(storedKey)) ?: JSONObject()
        asked.forEach { (owner, field) -> stored.put(owner.logicalId, formFieldValue(field)) }
        return stored.toString().takeIf { it.length <= FORM_MEMORY_LIMIT }?.also { write(storedKey, it) }
    }

    private fun draftValues(root: JSONObject) = JSONObject().apply {
        formFields(root).forEach { (owner, field) -> if (owner.type != "Form.PasswordField") put(owner.logicalId, typed.value(owner) ?: formFieldValue(field)) }
    }
    private fun summary(root: JSONObject) = formFields(root).filter { (owner) -> owner.type in setOf("Form.TextField", "Form.TextArea") }
        .mapNotNull { (owner) -> (typed.value(owner) as? String)?.trim()?.replace(Regex("\\s+"), " ")?.takeIf(String::isNotEmpty)?.take(200) }.joinToString(" • ").take(200)
    private fun blank(value: Any) = value == JSONObject.NULL || value == false || value == "" || (value is JSONArray && value.length() == 0)
}

/** What was saved, or null when there is nothing or it can no longer be read. */
internal fun savedForm(text: String?): JSONObject? = text?.let { try { JSONObject(it) } catch (_: JSONException) { null } }
/** The form of the command's first screen, whether or not another screen covers it. */
internal fun rootForm(tree: JSONObject?): JSONObject? {
    fun view(node: JSONObject): JSONObject? = if (node.optString("type") in setOf("List", "Grid", "Detail", "Form")) node else node.children().firstNotNullOfOrNull(::view)
    return tree?.let { (it.children().firstOrNull { child -> child.optString("type") == "__screen" } ?: it).let(::view) }?.takeIf { it.optString("type") == "Form" }
}
internal fun formFields(root: JSONObject): List<Pair<FormFieldOwner, JSONObject>> {
    fun visit(node: JSONObject): List<JSONObject> = listOf(node) + node.children().flatMap(::visit)
    return visit(root).mapNotNull { field -> formFieldOwner(root, field)?.let { it to field } }
}
/** Copies of picked files live in the extension's data folder, and the extension may have removed them since. */
internal fun withoutLostFiles(values: JSONObject, data: File): JSONObject = values.apply {
    keys().asSequence().toList().forEach { id ->
        val list = opt(id) as? JSONArray ?: return@forEach
        put(id, JSONArray((0 until list.length()).map(list::get).filter { it !is String || !it.startsWith(data.path + "/") || File(it).exists() }))
    }
}

/** Drafts get a launcher row of their own, as in Raycast. The command's own row always starts an empty form. */
internal object ExtensionDrafts {
    const val PREFIX = "ext-draft:"
    fun isRow(id: String) = id.startsWith(PREFIX)
    fun rows(catalog: ExtensionCatalog): List<Command> = catalog.installed.flatMap { extension ->
        val drafts = catalog.access[extension.listing.id].drafts
        extension.commands.filter { it.name in drafts }.map { command ->
            val path = "${extension.listing.id}/${command.name}"
            Command(PREFIX + path, command.title, listOf(tr(R.string.extensions_draft), drafts.getValue(command.name)).filter(String::isNotBlank).joinToString(" · "),
                Kind.EXTENSION, "extension", "draft ${extension.listing.title}", path)
        }
    }
    fun delete(catalog: ExtensionCatalog, row: Command) = catalog.access.setDraft(row.payload.substringBefore('/'), row.payload.substringAfter('/'), null)
}
