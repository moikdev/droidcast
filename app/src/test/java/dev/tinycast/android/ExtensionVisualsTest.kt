package dev.tinycast.android

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import dev.tinycast.android.extensions.*
import java.io.File
import java.nio.file.Files
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ExtensionVisualsTest {
    private fun project(path: String) = generateSequence(File("").absoluteFile) { it.parentFile }.map { File(it, path) }.first(File::exists)

    @Test fun everyBuiltInIconNameHasLicensedArtworkOrIsANumber() {
        val block = Regex("export const Icon = Object\\.freeze\\(\\{(.*?)\\}\\)", RegexOption.DOT_MATCHES_ALL)
            .find(project("third_party/tinycast-runtime/src/api/enums.generated.js").readText())!!.groupValues[1]
        val names = Regex("\"([a-z0-9-]+-16)\"").findAll(block).map { it.groupValues[1] }.toSet()
        val table = ExtensionIcons.parse(project("app/src/main/assets/extension-icons.tsv").readText())
        assertTrue(names.size > 400)
        assertEquals(emptyList<String>(), names.filter { it !in table && !Regex("number-\\d\\d-16").matches(it) })
        assertTrue(table.values.all { Regex("[Mm][-0-9.a-zA-Z ,]+").matches(it) })
        names.forEach { assertEquals(GridVisual.Icon(it), gridVisual(it)) }
    }
    @Test fun imageLikeValuesResolveToTheDarkSourceMaskFallbackAndReason() {
        assertEquals(GridVisual.Image("d.png", "circle", GridVisual.Icon("person-16")),
            gridVisual(JSONObject("""{"value":{"source":{"light":"l.png","dark":"d.png"},"mask":"circle","fallback":"person-16"},"tooltip":"x"}""")))
        assertEquals(GridVisual.Icon("star-16"), gridVisual(JSONObject("""{"source":"star-16","tintColor":"raycast-red"}""")))
        assertEquals(GridVisual.Symbol("🌱"), gridVisual("🌱"))
        assertEquals(GridVisual.Swatch("#123456"), gridVisual(JSONObject("""{"color":{"light":"#fff","dark":"#123456"}}""")))
        assertEquals(GridVisual.Unsupported(R.string.extensions_file_icons_are_unavailable_on_android), gridVisual(JSONObject("""{"fileIcon":"/Applications/Safari.app"}""")))
        assertEquals(GridVisual.Image("f.png"), gridVisual(JSONObject("""{"source":{"light":""},"fallback":"f.png"}""")))
        val data = "data:image/svg+xml," + "a".repeat(20_000)
        assertEquals(GridVisual.Image(data), gridVisual(data))
        assertTrue(gridVisual("https://example.com/" + "a".repeat(9000)) is GridVisual.Unsupported)
        var nested = JSONObject().put("value", "star-16"); repeat(6) { nested = JSONObject().put("value", nested) }
        assertTrue(gridVisual(nested) is GridVisual.Unsupported)
    }
    @Test fun rawColorsFollowCssNotation() {
        assertEquals(0xff112233.toInt(), cssColor("#123")); assertEquals(0x80112233.toInt(), cssColor("#11223380"))
        assertEquals(0xffff8000.toInt(), cssColor("rgb(255, 128, 0)")); assertEquals(0x80ff0000.toInt(), cssColor("rgba(100% 0% 0% / 50%)"))
        assertEquals(0xff00ff00.toInt(), cssColor("hsl(120, 100%, 50%)")); assertEquals(0xff0000ff.toInt(), cssColor("hsl(-120deg 100% 50%)"))
        for (bad in listOf("", "#12", "#gggggg", "rgb(1,2)", "rgb(a,b,c)", "hsl(1,2,3", "url(#x)", "#١٢٣")) assertNull(bad, cssColor(bad))
    }
    @Test fun colorsTooDarkForThePaletteBecomeReadableUnlessTheExtensionOptsOut() {
        for (dark in listOf("#000", "#111122", "#0000ff")) assertTrue(dark, metadataTint(dark).luminance() >= .35f)
        assertEquals(Color(0xffff0000), metadataTint("#f00")); assertEquals(Color(0xff228833), metadataTint("#228833"))
        assertEquals(Color.Black, metadataTint(JSONObject("""{"dark":"#000","adjustContrast":false}""")))
    }
    @Test fun darkAssetVariantIsUsedOnlyInsideThePackage() {
        val parent = Files.createTempDirectory("owned-dark-variant").toFile()
        try {
            val root = File(parent, "package"); val assets = File(root, "assets").apply { mkdirs() }
            val icon = File(assets, "icon.png").apply { writeText("light") }.canonicalFile
            assertEquals(icon, darkVariant(root, icon, true))
            val dark = File(assets, "icon@dark.png").apply { writeText("dark") }.canonicalFile
            assertEquals("Light mode keeps the plain file", icon, darkVariant(root, icon, false)); assertEquals(dark, darkVariant(root, icon, true)); assertEquals(dark, darkVariant(root, dark, true))
            dark.delete(); Files.createSymbolicLink(dark.toPath(), File(parent, "outside.png").apply { writeText("outside") }.toPath())
            assertEquals(icon, darkVariant(root, icon, true))
        } finally { parent.deleteRecursively() }
    }
}
