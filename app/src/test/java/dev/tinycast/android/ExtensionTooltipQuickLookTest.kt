package dev.tinycast.android

import dev.tinycast.android.extensions.*
import java.io.File
import java.io.FileNotFoundException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtensionTooltipQuickLookTest {
    @Test fun aRowListsEveryTooltipOnceInReadingOrder() {
        val row = JSONObject("""{"props":{"icon":{"value":"train-16","tooltip":"By train"},"title":{"value":"Kyoto","tooltip":"Kyoto, Japan"},"subtitle":"4 nights",
            "accessories":[{"text":"48k","tooltip":"Budget"},{"text":"plain"},{"icon":"star-16","tooltip":"Budget"},{"text":"x","tooltip":null}]}}""")
        val accessories = rowAccessories(row)
        assertEquals("By train\nKyoto, Japan\nBudget", rowTooltips(row.props(), accessories))
        assertEquals(listOf("Budget", null, "Budget", null), accessories.map { it.tooltip })
        assertNull(rowTooltips(JSONObject("""{"title":"Kyoto","icon":{"source":"a.png"},"subtitle":{"value":"x","tooltip":" "}}"""), emptyList()))
    }
    @Test fun spokenTextAddsTheTooltipWithoutRepeatingIt() {
        assertEquals("Kyoto, In Japan", spokenWithTooltip("Kyoto", "In Japan")); assertEquals("Kyoto", spokenWithTooltip("Kyoto", "Kyoto"))
        assertEquals("Starred", spokenWithTooltip("", "Starred")); assertEquals("Kyoto", spokenWithTooltip("Kyoto", null))
    }
    private fun item(quickLook: String) = JSONObject().put("props", JSONObject("""{"quickLook":$quickLook}"""))
    @Test fun anItemNamesItsFileOrTheFileNamesItself() {
        assertEquals(ExtensionQuickLook("/a/b.pdf", "Plan"), extensionQuickLook(item("""{"path":"/a/b.pdf","name":"Plan"}""")))
        assertEquals("b.pdf", extensionQuickLook(item("""{"path":"/a/b.pdf"}"""))!!.name)
        for (none in listOf("null", "{}", """{"path":""}""", """{"path":7}""", "\"/a\"")) assertNull(none, extensionQuickLook(item(none)))
        assertNull(extensionQuickLook(null))
    }
    @Test fun onlyTheExtensionsOwnFilesCanBeShown() {
        val files = java.nio.file.Files.createTempDirectory("look").toFile().canonicalFile
        try {
            for (id in listOf("mine", "other")) { File(files, "extensions/$id/assets").mkdirs(); File(files, "extension-data/$id").mkdirs(); File(files, "extension-data/$id/a b.txt").writeText("a") }
            File(files, "extensions/mine/assets/p.png").writeText("p"); File(files, "secret.txt").writeText("s")
            fun document(path: String) = quickLookDocument(files, "mine", path)
            assertEquals("data/mine/a b.txt", document("$files/extension-data/mine/a b.txt")); assertEquals("data/mine/a b.txt", document("~/a b.txt"))
            assertEquals("data/mine/a b.txt", document(File(files, "extension-data/mine/a b.txt").toURI().toString()))
            assertEquals("A file address with a plain space", "data/mine/a b.txt", document("file://$files/extension-data/mine/a b.txt"))
            assertEquals("package/mine/assets/p.png", document("$files/extensions/mine/assets/p.png"))
            assertThrows(FileNotFoundException::class.java) { document("~/gone.txt") }
            for (path in listOf("$files/secret.txt", "~/../other/a b.txt", "$files/extension-data/other/a b.txt", "/etc/hosts", "~/../../secret.txt"))
                assertThrows(path, IllegalArgumentException::class.java) { document(path) }
            java.nio.file.Files.createSymbolicLink(File(files, "extension-data/mine/link").toPath(), File(files, "secret.txt").toPath())
            assertThrows(IllegalArgumentException::class.java) { document("~/link") }
        } finally { files.deleteRecursively() }
    }
    @Test fun theActionScopeCarriesOnlyTheSelectedItemsFile() {
        val action = """{"id":9,"type":"Action","props":{"title":"Quick Look","__androidQuickLook":true},"children":[]}"""
        val root = JSONObject("""{"id":"r","type":"List","props":{"actions":{"id":1,"type":"ActionPanel","props":{},"children":[$action]}},"children":[]}""")
        val scope = extensionActionScope(root, item("""{"path":"~/a.txt"}""").put("id", "i"), 1, "")
        assertTrue(isQuickLook(scope.primary)); assertEquals("a.txt", scope.quickLook?.name)
        assertNull(extensionActionScope(root, null, 0, "").quickLook)
    }
}
