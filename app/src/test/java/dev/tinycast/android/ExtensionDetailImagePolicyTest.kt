package dev.tinycast.android.extensions

import org.junit.Assert.*
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.CancellationException

class ExtensionDetailImagePolicyTest {
    @Test fun rasterSamplingFitsRoundedDimensionsAtDetailAndGridBoundaries() {
        for (edge in listOf(128, 256, 1024)) {
            assertEquals(1, rasterSampleSize(edge, edge))
            assertEquals(2, rasterSampleSize(2 * edge - 1, edge))
            assertEquals(2, rasterSampleSize(2 * edge, edge))
            assertEquals(4, rasterSampleSize(2 * edge + 1, edge))
            assertEquals(32768 / edge, rasterSampleSize(32768, edge))
        }
    }

    private fun rejected(action: () -> Unit) {
        try { action(); fail("Unsupported input was accepted") } catch (_: IllegalArgumentException) { }
        catch (_: org.xml.sax.SAXException) { }
    }
    @Test fun renderHintsPreserveUnrelatedServiceQueryBytes() {
        val request = detailImageRequest("https://example.com/a%20b.png?v=a%2Bb&raycast-width=250&token=a+b&raycast-height=auto&raycast-tintColor=%23ff0000")
        assertEquals("https://example.com/a%20b.png?v=a%2Bb&token=a+b", request.source)
        assertEquals(250, request.width); assertNull(request.height); assertEquals("#ff0000", request.tint)
    }
    @Test fun bothDocumentedTintSpellingsAndDataSourcesWork() {
        assertEquals("blue", detailImageRequest("image.png?raycast-tint-color=blue").tint)
        val source = "data:image/svg+xml,%3Csvg%20fill%3D%22%23fff%22%2F%3E"
        val request = detailImageRequest("$source?raycast-height=90&raycast-width=120")
        assertEquals(source, request.source); assertEquals(90, request.height); assertEquals(120, request.width)
    }
    @Test fun inlineImagesAreReadTheWayExtensionsWriteThem() {
        val svg = "<svg width='50%'>\n\t<path fill='#fff' d='M0+1'/></svg>"
        for (header in listOf("", ";utf8", ";charset=utf-8", "; charset=UTF-8")) {
            val source = detailImageRequest("data:image/svg+xml$header,$svg").source
            assertEquals(header, svg, detailImageData(source, 1000).toString(Charsets.UTF_8))
        }
        assertEquals("<svg/>", detailImageData("data:image/svg+xml,%3Csvg/%3E", 6).toString(Charsets.UTF_8))
        for (header in listOf("svg+xml;base64", "svg+xml;charset=utf-8;base64", "png;base64")) assertEquals("<svg/>", detailImageData("data:image/$header,PHN2\r\nZy8+", 6).toString(Charsets.UTF_8))
        for (bad in listOf("data:text/html,<p>", "data:image/png,raw", "data:image/svg+xml;charset=utf-16,<svg/>", "data:image/svg+xml;base64;x,PHN2Zy8+",
            "data:image/svg+xml,", "data:image/svg+xml,<svg />", "data:image/svg+xml")) rejected { detailImageData(bad, 6) }
        rejected { detailImageRequest("image\n.png") }; rejected { detailImageRequest("https://example.com/a\t.png") }; rejected { detailImageRequest("data:image/svg+xml,\u0000") }
    }
    @Test fun invalidOrAmbiguousHintsAreRejected() {
        for (query in listOf("raycast-width=0", "raycast-height=2049", "raycast-width=NaN", "raycast-width=-1",
            "raycast-width=12.5", "raycast-width=2&raycast-width=3", "raycast-tintColor=blue&raycast-tint-color=red")) {
            rejected { detailImageRequest("image.png?$query") }
        }
    }
    @Test fun untrustedSchemesAuthoritiesCredentialsAndPortsAreRejected() {
        for (source in listOf("http://example.com/a.png", "javascript:alert(1)", "content://a/image", "//example.com/image.png",
            "https://user:password@example.com/image.png", "https://example.com:8443/a.png", "file://remote/path", "image.png?service=value")) {
            rejected { detailImageRequest(source) }
        }
    }
    @Test fun packagePathsDecodeBeforeCanonicalContainment() {
        val parent = Files.createTempDirectory("owned-detail-image").toFile()
        try {
            val root = java.io.File(parent, "package").apply { mkdir() }; val assets = java.io.File(root, "assets").apply { mkdir() }
            val image = java.io.File(assets, "日本 image.png").apply { writeText("owned") }
            val request = detailImageRequest("%E6%97%A5%E6%9C%AC%20image.png?raycast-width=100")
            assertEquals(image.canonicalFile, detailImageAsset(root, request.source))
            assertEquals(image.canonicalFile, detailImageAsset(root, image.toURI().toASCIIString()))
            rejected { detailImageAsset(root, "../../outside.png") }
            rejected { detailImageAsset(root, "..%2f..%2foutside.png") }
            rejected { detailImageAsset(root, root.path + "-sibling/image.png") }
            rejected { detailImageAsset(root, "bad%00.png") }
        } finally { parent.deleteRecursively() }
    }
    @Test fun picturesInTheOwnDataFolderAreAllowedAndSiblingsAreNot() {
        val parent = Files.createTempDirectory("owned-drawn-image").toFile()
        try {
            val root = java.io.File(parent, "package").apply { mkdir() }; val data = java.io.File(parent, "data").apply { mkdir() }
            val image = java.io.File(data, "drawn.svg").apply { writeText("owned") }
            assertEquals(image.canonicalFile, detailImageAsset(root, image.path, data))
            rejected { detailImageAsset(root, image.path) }
            rejected { detailImageAsset(root, data.path, data) }
            rejected { detailImageAsset(root, data.path + "/../data-other/drawn.svg", data) }
            rejected { detailImageAsset(root, "../../data/../outside.svg", data) }
            val outside = java.io.File(parent, "outside.svg").apply { writeText("outside") }
            Files.createSymbolicLink(java.io.File(data, "link.svg").toPath(), outside.toPath())
            rejected { detailImageAsset(root, data.path + "/link.svg", data) }
        } finally { parent.deleteRecursively() }
    }
    @Test fun packageSymlinksCannotReadOutsideTheirOwner() {
        val parent = Files.createTempDirectory("owned-detail-symlink").toFile()
        try {
            val root = java.io.File(parent, "package").apply { mkdir() }; val assets = java.io.File(root, "assets").apply { mkdir() }
            val outside = java.io.File(parent, "outside.png").apply { writeText("outside") }
            Files.createSymbolicLink(java.io.File(assets, "link.png").toPath(), outside.toPath())
            rejected { detailImageAsset(root, "link.png") }
        } finally { parent.deleteRecursively() }
    }
    @Test fun boundedStaticSvgSupportsPathsAndLocalGradients() {
        ExtensionSvgPolicy.inspect("""<?xml version="1.0"?><svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 100 100">
            <title>Owned 日本</title><defs><linearGradient id="paint"><stop offset="0%" stop-color="#fff"/><stop offset="100%" stop-color="#00f"/></linearGradient></defs>
            <rect x="0" y="0" width="100" height="100" style="fill:url(#paint);stroke:#000;stroke-width:2"/>
            <path d="M1 1 L10 10 Z" fill="#f00"/></svg>""")
    }
    @Test fun svgRejectsDeclarationsActiveContentAndExternalResources() {
        for (source in listOf("<!DOCTYPE svg [<!ENTITY x SYSTEM 'file:///etc/passwd'>]><svg>&x;</svg>",
            "<svg><script>alert(1)</script></svg>", "<svg><image href='data:image/png;base64,AA=='/></svg>",
            "<svg><use href='#cycle'/></svg>", "<svg><foreignObject/></svg>", "<svg><style>@import 'https://example.com';</style></svg>",
            "<svg><rect onclick='action()'/></svg>", "<svg><rect fill='url(https://example.com/paint)'/></svg>",
            "<svg><?external test?></svg>", "<svg xmlns='https://example.com/other'/>", "<svg><g xmlns:x='urn:x' x:href='file:///outside'/></svg>")) {
            rejected { ExtensionSvgPolicy.inspect(source) }
        }
    }
    @Test fun svgRejectsDanglingNonGradientDuplicateAndInheritedReferences() {
        for (source in listOf("<svg><rect fill='url(#missing)'/></svg>", "<svg><g id='notPaint'/><rect fill='url(#notPaint)'/></svg>",
            "<svg><g id='same'/><g id='same'/></svg>", "<svg><defs><linearGradient id='x' href='#x'/></defs></svg>")) {
            rejected { ExtensionSvgPolicy.inspect(source) }
        }
    }
    @Test fun svgBoundsStructuralAndNumericWork() {
        rejected { ExtensionSvgPolicy.inspect("<svg>" + "<g>".repeat(33) + "</g>".repeat(33) + "</svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg>" + "<rect/>".repeat(1025) + "</svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg><path d='" + "M1 2 ".repeat(7000) + "'/></svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg><rect width='1e99'/></svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg><rect width='NaN'/></svg>") }
    }
    @Test fun svgAcceptsWhatDrawingToolsExport() {
        val source = """<?xml version="1.0" encoding="utf-8"?><!DOCTYPE svg PUBLIC "-//W3C//DTD SVG 1.1//EN" "http://www.w3.org/Graphics/SVG/1.1/DTD/svg11.dtd">
            <svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" xmlns:tool="urn:tool" viewBox="0 0 24 24" class="icon" aria-hidden="true" data-name="Layer 1" tool:zoom="2">
            <style type="text/css">.a{fill:url(#a);stroke-width:2}</style><tool:view><tool:grid/></tool:view><metadata><tool:note>Made here</tool:note></metadata>
            <defs><clipPath id="c"><rect width="24" height="24"/></clipPath><mask id="m" style="mask-type:luminance;flex:none"><circle r="9" fill="#fff"/></mask><symbol id="s"><path d="M1 1h2"/></symbol>
            <linearGradient id="a"><stop offset="0"/></linearGradient><linearGradient id="b" xlink:href="#a"/></defs>
            <g clip-path="url(#c)" mask="url(#m)"><use xlink:href="#s"/><path class="a" d="M0 0h9" fill="url(#b)"/></g><text x="1" y="2" font-size="8">Badge</text></svg>"""
        val safe = ExtensionSvgPolicy.inspect("\uFEFF" + source)
        assertFalse(safe.contains("DOCTYPE")); assertTrue(safe.startsWith("<?xml"))
    }
    @Test fun svgReferencesCannotLoopOrMultiplyWithoutLimit() {
        rejected { ExtensionSvgPolicy.inspect("<svg><g id='a'><use href='#a'/></g></svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg><g id='a'><use href='#b'/></g><g id='b'><use href='#a'/></g></svg>") }
        val doubling = (1..20).joinToString("") { "<g id='n$it'><use href='#n${it - 1}'/><use href='#n${it - 1}'/></g>" }
        rejected { ExtensionSvgPolicy.inspect("<svg><path id='n0' d='M0 0h1'/>$doubling</svg>") }
        val chain = (1..200).joinToString("") { "<g id='n$it'><use href='#n${it - 1}'/></g>" }
        rejected { ExtensionSvgPolicy.inspect("<svg><path id='n0' d='M0 0h1'/>$chain</svg>") }
        rejected { ExtensionSvgPolicy.inspect("<svg><mask id='m'/>" + "<g mask='url(#m)'/>".repeat(40) + "</svg>") }
    }
    @Test fun svgCountsRepeatedTextAndTransparentLayersAsWork() {
        fun repeated(body: String) = "<svg><g id='a'>$body</g><g id='b'>${"<use href='#a'/>".repeat(30)}</g>${"<use href='#b'/>".repeat(30)}</svg>"
        rejected { ExtensionSvgPolicy.inspect(repeated("<text>${"words ".repeat(2000)}</text>")) }
        rejected { ExtensionSvgPolicy.inspect(repeated("<rect opacity='.5'/>")) }
        rejected { ExtensionSvgPolicy.inspect(repeated("<rect style='opacity:.5'/>")) }
        rejected { ExtensionSvgPolicy.inspect("<svg><style>.a{fill:red;opacity:.5}</style></svg>".replace("</svg>", "${"<rect class='a'/>".repeat(400)}</svg>")) }
        ExtensionSvgPolicy.inspect(repeated("<rect opacity='1' fill-opacity='.5'/>"))
        ExtensionSvgPolicy.inspect("<svg><style>.a{opacity:.5}.b{fill-opacity:.5}</style><text>Badge</text>${"<rect class='a' opacity='.2'/>".repeat(60)}</svg>")
        // Gradients are not drawn themselves, so a petal logo with a gradient for each petal stays cheap.
        ExtensionSvgPolicy.inspect("<svg><style>.a{opacity:.65}</style><linearGradient id='g'>${"<stop/>".repeat(3)}</linearGradient>" +
            (1..24).joinToString("") { "<linearGradient id='g$it' href='#g'/><path class='a' opacity='.65' fill='url(#g$it)' d='${"M0 0h1".repeat(40)}'/>" } + "</svg>")
    }
    @Test fun svgHidesNothingBehindOtherVocabulariesOrStylesheets() {
        for (source in listOf("<svg xmlns:x='urn:x'><x:a><image href='file:///outside'/></x:a></svg>", "<svg><metadata><image href='a.png'/></metadata></svg>",
            "<svg><style>.a{fill:url(https://example.com/a)}</style></svg>", "<svg><style>.a{mask:url(#m)}</style><mask id='m'/></svg>", "<svg><style>.a{fill:url(#missing)}</style></svg>", "<svg><mask id='m' style='mask-type:alpha'/></svg>", "<svg><style>@im\\port 'x';</style></svg>",
            "<svg><use href='other.svg#a'/></svg>", "<svg><rect filter='url(#f)'/></svg>", "<svg><animate/></svg>", "<svg><rect clip-path='url(#r)'/><rect id='r'/></svg>",
            "<svg><style>" + ".a{}".repeat(129) + "</style></svg>", "<!DOCTYPE svg [<!ENTITY a 'b'>]><svg/>", "<svg xmlns:x='urn:x'><rect x:width='1e99'/></svg>")) {
            rejected { ExtensionSvgPolicy.inspect(source) }
        }
    }
    /** The picture Unicode Symbols Search builds for each character. */
    @Test fun svgTextMayNameItsBaseline() {
        for (name in listOf("alignment-baseline", "dominant-baseline"))
            ExtensionSvgPolicy.inspect("<svg height='200' width='200' xmlns='http://www.w3.org/2000/svg'><text x='100' y='153' $name='central' line-height='0'>☃</text></svg>")
        rejected { ExtensionSvgPolicy.inspect("<svg><text alignment-something='central'>x</text></svg>") }
    }
    /** Drawn by its baseline, this text would sit above the picture and leave it empty. */
    @Test fun svgTextThatHangsFromItsPositionIsRefused() {
        for (name in listOf("alignment-baseline", "dominant-baseline")) for (value in listOf("hanging", "Text-Before-Edge", "text-top")) {
            rejected { ExtensionSvgPolicy.inspect("<svg viewBox='0 0 40 20'><text y='0' $name='$value'>x</text></svg>") }
            rejected { ExtensionSvgPolicy.inspect("<svg viewBox='0 0 40 20'><text y='0' style='$name: $value'>x</text></svg>") }
        }
        ExtensionSvgPolicy.inspect("<svg><text style='dominant-baseline:middle'>x</text></svg>")
    }
    @Test fun svgInspectionHonorsCancellation() {
        var calls = 0
        try {
            ExtensionSvgPolicy.inspect("<svg><g/><rect/></svg>") { if (++calls == 3) throw CancellationException("owned cancellation") }
            fail("Cancellation was ignored")
        } catch (_: CancellationException) { assertEquals(3, calls) }
    }
}
