package dev.tinycast.android

import dev.tinycast.android.extensions.*
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtensionFormMemoryTest {
    private val saved = mutableMapOf<String, String>()
    private fun memory(resumed: Boolean = false) = ExtensionFormMemory("trip", resumed, saved::get) { key, value -> if (value == null) saved.remove(key) else saved[key] = value }
    private fun field(kind: String, id: String, value: Any?, extra: String = "{}") = JSONObject().put("type", "Form.$kind").put("id", "native-$id")
        .put("props", JSONObject(extra).put("id", id).put("value", value ?: JSONObject.NULL)).put("children", JSONArray())
    private fun form(id: String, vararg fields: JSONObject, drafts: Boolean = true) = JSONObject().put("type", "Form").put("id", id)
        .put("props", JSONObject().put("enableDrafts", drafts)).put("children", JSONArray(fields.toList()))
    private fun tree(vararg views: JSONObject) = JSONObject().put("children", JSONArray(views.mapIndexed { index, view ->
        JSONObject().put("type", "__screen").put("id", "s$index").put("props", JSONObject().put("active", index == views.lastIndex)).put("children", JSONArray().put(view)) }))
    private fun owner(kind: String, id: String, root: String = "f") = FormFieldOwner(root, "native-$id", id, "Form.$kind")
    private fun draft() = saved["form-draft-trip"]?.let(::JSONObject)
    private fun trip(place: Any? = "Bandung", drafts: Boolean = true) = tree(form("f", field("TextField", "place", place), field("PasswordField", "secret", ""),
        field("Checkbox", "flag", false), field("DatePicker", "day", JSONObject().put("\$date", "2027-01-09T00:00:00.001Z")), drafts = drafts))

    @Test fun anEditedFormIsKeptWithTypedValuesAndWithoutItsPassword() {
        val memory = memory(); memory.published(trip())
        memory.edited(owner("TextField", "place"), "Kyoto\n in winter"); memory.edited(owner("PasswordField", "secret"), "hunter2")
        assertTrue(memory.leave(last = true))
        val values = draft()!!.getJSONObject("values")
        assertEquals("Kyoto\n in winter", values.getString("place")); assertFalse(values.getBoolean("flag"))
        assertEquals("2027-01-09T00:00:00.001Z", values.getJSONObject("day").getString("\$date"))
        assertEquals("Kyoto in winter", draft()!!.getString("summary"))
        assertFalse(values.has("secret")); assertFalse(saved.toString().contains("hunter2"))
    }
    @Test fun lookingAtAFormTypingOnlyAPasswordOrTakingAnEditBackKeepsNothing() {
        memory().apply { published(trip()); leave(true) }; assertNull(draft())
        memory().apply { published(trip()); edited(owner("PasswordField", "secret"), "hunter2"); leave(true) }; assertNull(draft())
        saved["form-draft-trip"] = """{"values":{"place":"Older"},"summary":"Older"}"""
        memory().apply { published(trip()); edited(owner("TextField", "place"), "x"); leave(false); assertEquals("x", draft()!!.getString("summary"))
            edited(owner("TextField", "place"), "Bandung"); leave(true) }
        assertEquals("Older", draft()!!.getString("summary"))
    }
    @Test fun aFormThatDoesNotAskForDraftsAndANestedFormKeepNothing() {
        memory().apply { published(trip(drafts = false)); edited(owner("TextField", "place"), "x"); leave(true) }; assertNull(draft())
        memory().apply { published(tree(trip().children().single().children().single(), form("n", field("TextField", "nested", ""))))
            edited(owner("TextField", "nested", "n"), "x"); leave(true) }
        assertNull(draft())
        memory().apply { published(tree(JSONObject().put("type", "List").put("id", "l"), form("n", field("TextField", "nested", ""))))
            edited(owner("TextField", "nested", "n"), "x"); leave(true) }
        assertNull(draft())
    }
    @Test fun aDraftUnderANestedScreenIsStillKept() {
        val memory = memory(); val first = trip().children().single().children().single()
        memory.published(tree(first)); memory.edited(owner("TextField", "place"), "Kyoto")
        memory.published(tree(first, form("n", field("TextField", "nested", "")))); memory.leave(true)
        assertEquals("Kyoto", draft()!!.getString("summary"))
    }
    @Test fun submittingDropsTheDraftAndALaterEditStartsAnother() {
        val memory = memory(); memory.published(trip()); memory.edited(owner("TextField", "place"), "Kyoto"); memory.leave(false); assertNotNull(draft())
        assertNull(memory.submitted(trip("Kyoto"))); assertNull(draft()); memory.leave(false); assertNull(draft())
        memory.published(trip("Kyoto")); memory.edited(owner("TextField", "place"), "Nara"); memory.leave(true); assertEquals("Nara", draft()!!.getString("summary"))
    }
    @Test fun submittingANewFormLeavesAnOlderDraftAndSubmittingTheDraftUsesItUp() {
        val older = "{\"values\":{\"place\":\"Older\"},\"summary\":\"Older\"}"; saved["form-draft-trip"] = older
        memory().apply { published(trip()); submitted(trip()) }; assertEquals(older, saved["form-draft-trip"])
        // Hiding the app saved the new form over the older draft.
        memory().apply { published(trip()); edited(owner("TextField", "place"), "Kyoto"); leave(false); assertEquals("Kyoto", draft()!!.getString("summary"))
            submitted(trip("Kyoto")); leave(true) }
        assertEquals(older, saved["form-draft-trip"])
        memory(resumed = true).apply { published(trip("Older")); edited(owner("TextField", "place"), "Nara"); leave(false); submitted(trip("Nara")); leave(true) }
        assertNull(draft())
    }
    @Test fun aSavedFormThatCannotBeReadCountsAsNone() {
        assertNull(savedForm(null)); assertNull(savedForm("{\"values\":")); assertNull(savedForm("")); assertNotNull(savedForm("{}"))
        saved["form-values-trip"] = "{\"bike\":"
        assertEquals("{\"bike\":\"Tourer\"}", memory().submitted(tree(form("f", field("TextField", "bike", "Tourer", "{\"storeValue\":true}")))))
    }
    @Test fun nothingIsWrittenAfterTheLastSave() {
        val memory = memory(); memory.published(trip()); memory.edited(owner("TextField", "place"), "Kyoto"); memory.leave(true)
        saved.clear(); memory.leave(true); assertTrue("Uninstalling clears it for good", saved.isEmpty())
    }
    @Test fun anEmptiedDraftIsRemovedAndATooLongOneLeavesTheOlderOne() {
        saved["form-draft-trip"] = "{\"values\":{},\"summary\":\"Older\"}"
        memory().apply { published(tree(form("f", field("TextField", "place", "Kyoto")))); edited(owner("TextField", "place"), "x".repeat(FORM_MEMORY_LIMIT)); assertFalse(leave(true)) }
        assertEquals("Older", draft()!!.getString("summary"))
        memory().apply { published(tree(form("f", field("TextField", "place", "Kyoto")))); edited(owner("TextField", "place"), ""); assertTrue(leave(true)) }
        assertNull(draft())
    }
    @Test fun onlySubmittedFieldsThatAskAreRememberedAndNeverAPassword() {
        val keep = """{"storeValue":true}"""; val memory = memory()
        val stored = memory.submitted(tree(form("f", field("TextField", "bike", "Tourer", keep), field("TextField", "note", "private"), field("PasswordField", "pin", "4711", keep), field("DatePicker", "day", null, keep))))
        assertEquals(setOf("bike", "day"), JSONObject(stored!!).keys().asSequence().toSet()); assertEquals(stored, saved["form-values-trip"])
        memory.submitted(tree(form("g", field("Checkbox", "helmet", true, keep))))
        assertEquals("Another form adds to it", setOf("bike", "day", "helmet"), JSONObject(saved["form-values-trip"]!!).keys().asSequence().toSet())
        assertNull(memory.submitted(tree(form("f", field("TextField", "bike", "x".repeat(FORM_MEMORY_LIMIT), keep)))))
        assertEquals("Tourer", JSONObject(saved["form-values-trip"]!!).getString("bike"))
    }
    @Test fun pickedFilesThatAreGoneAreLeftOut() {
        val data = java.nio.file.Files.createTempDirectory("gaps").toFile()
        try {
            val here = File(data, "a.txt").apply { writeText("a") }.path
            val values = withoutLostFiles(JSONObject().put("files", JSONArray(listOf(here, "$data/gone.txt"))).put("tags", JSONArray(listOf("/work", "home"))).put("name", "$data/gone.txt"), data)
            assertEquals("[\"${here.replace("/", "\\/")}\"]".replace("\\/", "/"), values.getJSONArray("files").toString().replace("\\/", "/"))
            assertEquals(2, values.getJSONArray("tags").length()); assertEquals("$data/gone.txt", values.getString("name"))
        } finally { data.deleteRecursively() }
    }
}
