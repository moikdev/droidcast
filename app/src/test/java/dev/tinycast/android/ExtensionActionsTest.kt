package dev.tinycast.android

import android.view.KeyEvent
import dev.tinycast.android.extensions.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtensionActionsTest {
    private fun action(id: Int, extra: String = "") = """{"id":$id,"type":"Action","props":{"title":"A$id","onAction":{"${'$'}fn":"$id:onAction"}$extra},"children":[]}"""
    private fun panel(vararg children: String) = JSONObject("""{"id":1,"type":"ActionPanel","props":{},"children":[${children.joinToString(",")}]}""")
    private fun section(vararg children: String) = """{"id":90,"type":"ActionPanel.Section","props":{},"children":[${children.joinToString(",")}]}"""
    private fun submenu(id: Int, vararg children: String) = """{"id":$id,"type":"ActionPanel.Submenu","props":{"title":"More"},"children":[${children.joinToString(",")}]}"""
    private fun key(mods: String, key: String) = JSONObject("""{"modifiers":[$mods],"key":"$key"}""")

    @Test fun submenusStayTogetherAndSectionsKeepTheirDividers() {
        val entries = extensionActionEntries(panel(section(action(2), action(3)), submenu(4, action(5), submenu(6, action(7))), section(action(8))))
        assertEquals(listOf("2", "3", "4", "8"), entries.map { it.node.optString("id") })
        assertEquals(listOf(false, false, true, true), entries.map { it.startsSection })
        assertEquals(listOf("5", "6"), extensionActionEntries(entries[2].node).map { it.node.optString("id") })
        assertEquals(emptyList<ExtensionActionEntry>(), extensionActionEntries(null))
    }
    @Test fun aLeadingSubmenuIsThePrimaryEntryAndResolvesByIdentity() {
        val root = JSONObject().put("id", 9).put("type", "Detail").put("props", JSONObject().put("actions", panel(submenu(4, action(5)), action(2)))).put("children", org.json.JSONArray())
        val scope = extensionActionScope(root, null, 0, "")
        assertTrue(isSubmenu(scope.primary)); assertSame(scope.primary, scope.resolve(scope.primary))
        assertEquals(listOf("5", "2"), scope.nodes.map { it.optString("id") })
        assertNull(scope.resolve(JSONObject(action(5).replace("5:onAction", "6:onAction"))))
    }
    @Test fun shortcutsMapToAndroidKeysWithoutTakingTypingOrEditing() {
        assertEquals(KeyChord(KeyEvent.KEYCODE_C, ShortcutRules.CTRL or ShortcutRules.SHIFT), extensionShortcut(key("\"cmd\",\"shift\"", "c")))
        assertEquals(KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.ALT), extensionShortcut(key("\"opt\"", "return")))
        assertEquals(KeyChord(KeyEvent.KEYCODE_7, ShortcutRules.CTRL), extensionShortcut(JSONObject("""{"macOS":{"modifiers":["cmd"],"key":"a"},"Windows":{"modifiers":["ctrl"],"key":"7"}}""")))
        for (rejected in listOf(key("\"cmd\"", "c"), key("\"cmd\"", "k"), key("\"shift\"", "a"), key("", "a"), key("\"cmd\",\"ctrl\"", "e"),
            key("\"hyper\"", "e"), key("\"cmd\"", "é"), key("\"cmd\"", ""), JSONObject("""{"key":"a"}"""), "cmd+a", null)) assertNull("$rejected", extensionShortcut(rejected))
    }
    @Test fun oneChordRunsOneActionAndCtrlEnterFillsTheGap() {
        val shortcut = ""","shortcut":{"modifiers":["cmd"],"key":"e"}"""
        val entries = extensionActionEntries(panel(action(2, shortcut), action(3, shortcut), action(4)))
        val enter = KeyChord(KeyEvent.KEYCODE_ENTER, ShortcutRules.CTRL)
        val list = extensionActionChords(entries, form = false)
        assertSame(entries[0].node, list[KeyChord(KeyEvent.KEYCODE_E, ShortcutRules.CTRL)]); assertSame(entries[1].node, list[enter]); assertEquals(2, list.size)
        assertNull(extensionActionChords(extensionActionEntries(panel(action(2))), form = false)[enter])
        assertNull(extensionActionChords(entries, form = false, submenu = true)[enter])
        assertEquals("4", extensionActionChords(extensionActionEntries(panel(action(4), action(5))), form = true)[enter]?.optString("id"))
    }
}
