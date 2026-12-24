package dev.tinycast.android.extensions

import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import dev.tinycast.android.R
import dev.tinycast.android.tr
import org.json.JSONObject

internal data class FormFieldOwner(val rootId: String, val nativeId: String, val logicalId: String, val type: String)
internal data class FormChoice(val nativeId: String, val value: String, val title: String)

internal fun sameFormField(owner: FormFieldOwner, rootId: String, nativeId: String, logicalId: Any?, type: String): Boolean =
    owner.rootId == rootId && owner.nativeId == nativeId && owner.logicalId == logicalId && owner.type == type

internal fun currentFormChoice(expected: FormChoice, choices: List<FormChoice>): FormChoice? = choices.firstOrNull { it == expected }

private val inputTypes = setOf("Form.TextField", "Form.PasswordField", "Form.TextArea", "Form.Checkbox", "Form.Dropdown",
    "Form.DatePicker", "Form.TagPicker", "Form.FilePicker")
private fun formProps(node: JSONObject) = node.optJSONObject("props") ?: JSONObject()
private fun formChildren(node: JSONObject): List<JSONObject> {
    val children = node.optJSONArray("children") ?: return emptyList()
    return (0 until children.length()).mapNotNull { children.optJSONObject(it) }
}
private fun descendants(node: JSONObject): Sequence<JSONObject> = sequence {
    yield(node)
    formChildren(node).forEach { yieldAll(descendants(it)) }
}

internal fun formFieldOwner(root: JSONObject, field: JSONObject): FormFieldOwner? {
    val type = field.optString("type")
    val rootId = root.optString("id")
    val nativeId = field.optString("id")
    val logicalId = formProps(field).opt("id") as? String
    if (root.optString("type") != "Form" || type !in inputTypes || rootId.isBlank() || nativeId.isBlank() || logicalId.isNullOrBlank()) return null
    return FormFieldOwner(rootId, nativeId, logicalId, type)
}

/** Resolve continuous field events against the latest props for the same field.
 * Callback handles can change on an ordinary React render; field/root/session
 * identity, rather than an old callback closure, determines its authority.
 */
internal fun liveFormField(owner: FormFieldOwner, root: JSONObject?): JSONObject? {
    if (root == null || root.optString("type") != "Form" || root.optString("id") != owner.rootId) return null
    return descendants(root).firstOrNull {
        sameFormField(owner, root.optString("id"), it.optString("id"), formProps(it).opt("id"), it.optString("type"))
    }
}

internal fun formHasErrors(root: JSONObject?): Boolean = root?.optString("type") == "Form" && descendants(root).any {
    it.optString("type") in inputTypes && (formProps(it).opt("error") as? String)?.isNotBlank() == true
}

/** Keep typed field values intact for event-time focus/blur delivery. */
internal fun formFieldValue(field: JSONObject): Any {
    val props = formProps(field)
    return when (field.optString("type")) {
        "Form.Checkbox" -> props.optBoolean("value")
        "Form.DatePicker" -> props.opt("value") ?: JSONObject.NULL
        "Form.TagPicker", "Form.FilePicker" -> props.opt("value") ?: org.json.JSONArray()
        else -> (props.opt("value") as? String).orEmpty()
    }
}

private fun formItemChoices(field: JSONObject, itemType: String): List<FormChoice> = descendants(field).filter { it.optString("type") == itemType }.mapNotNull {
    val p = formProps(it)
    val value = p.opt("value") as? String ?: return@mapNotNull null
    val id = it.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
    FormChoice(id, value, (p.opt("title") as? String).orEmpty().ifBlank { tr(R.string.extensions_untitled_option) })
}.toList()

internal fun formChoices(field: JSONObject): List<FormChoice> = formItemChoices(field, "Form.Dropdown.Item")
internal fun formTagChoices(field: JSONObject): List<FormChoice> = formItemChoices(field, "Form.TagPicker.Item")

internal fun formChoiceTitle(value: String, choices: List<FormChoice>, placeholder: String = tr(R.string.extensions_choose)): String =
    choices.firstOrNull { it.value == value }?.title ?: if (value.isBlank()) placeholder else tr(R.string.extensions_selection_unavailable)

internal fun liveFormChoice(owner: FormFieldOwner, expected: FormChoice, root: JSONObject?): Pair<JSONObject, FormChoice>? {
    val field = liveFormField(owner, root) ?: return null
    val choices = when (owner.type) {
        "Form.Dropdown" -> formChoices(field)
        "Form.TagPicker" -> formTagChoices(field)
        else -> return null
    }
    val choice = currentFormChoice(expected, choices) ?: return null
    return field to choice
}

/** How many of this field's edits the extension had handled when it published the field. */
internal fun formEditsAnswered(field: JSONObject): Int? = (formProps(field).opt("__androidEdits") as? Number)?.toInt()

/** Native edits precede asynchronous React publication. Preserve their event
 * value through recomposition of the same tree and through answers to earlier
 * edits. The answer to the newest edit is authoritative again, whether it
 * accepts, transforms or rejects the text. */
internal class FormEditorValues(private val edited: (FormFieldOwner, Any) -> Unit = { _, _ -> }) {
    private class Entry(var render: Any, var value: Any, var edits: Int)
    private val entries = mutableMapOf<FormFieldOwner, Entry>()
    fun observe(owner: FormFieldOwner, render: Any, value: Any, answered: Int? = null) {
        val entry = entries.getOrPut(owner) { Entry(render, value, answered ?: 0) }
        if (entry.render === render) return
        entry.render = render
        if (answered == null || answered >= entry.edits) { entry.value = value; entry.edits = answered ?: 0 }
    }
    fun edit(owner: FormFieldOwner, value: Any) { entries[owner]?.let { it.value = value; it.edits++; edited(owner, value) } }
    fun value(owner: FormFieldOwner): Any? = entries[owner]?.value
    fun remove(owner: FormFieldOwner) { entries.remove(owner) }
    fun clear() { entries.clear() }
}

/** Shows the extension's own text and keeps the caret as far from the end as it was. */
internal fun adoptFieldText(shown: TextFieldValue, text: String): TextFieldValue {
    var caret = (text.length - (shown.text.length - shown.selection.end)).coerceIn(0, text.length)
    if (caret in 1 until text.length && text[caret].isLowSurrogate() && text[caret - 1].isHighSurrogate()) caret++
    return TextFieldValue(text, TextRange(caret))
}

/** One logical field focus across native text input and pointer-only controls. */
internal class FormFocusDelivery(private val current: (FormFieldOwner) -> Boolean,
                                 private val deliver: (FormFieldOwner, Boolean) -> Unit) {
    private var active: FormFieldOwner? = null
    private var generation = 0L
    fun focus(owner: FormFieldOwner) {
        if (!current(owner) || active == owner) return
        val turn = ++generation
        val previous = active
        active = null
        if (previous != null && current(previous)) deliver(previous, false)
        // Validation/imperative focus from blur can replace the next field or
        // start a newer transition; neither may inherit this outgoing request.
        if (generation != turn || !current(owner)) return
        active = owner
        deliver(owner, true)
    }
    fun blur(owner: FormFieldOwner) {
        if (active != owner) return
        generation++
        active = null
        if (current(owner)) deliver(owner, false)
    }
    fun blurCurrent() { active?.let(::blur) }
    fun clear() { generation++; active = null }
}
