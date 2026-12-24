package dev.tinycast.android.extensions

import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler
import java.io.StringReader
import javax.xml.parsers.SAXParserFactory

/** A bounded static illustration subset, before AndroidSVG sees any untrusted XML. */
internal object ExtensionSvgPolicy {
    private const val SVG = "http://www.w3.org/2000/svg"
    private const val XLINK = "http://www.w3.org/1999/xlink"
    private const val MAX_COST = 16 * 1024
    private val gradients = setOf("linearGradient", "radialGradient")
    private val textElements = setOf("text", "tspan", "title", "desc")
    private val elements = setOf("svg", "g", "defs", "symbol", "use", "clipPath", "mask", "rect", "circle", "ellipse", "path", "line",
        "polyline", "polygon", "stop", "style", "metadata") + gradients + textElements
    private val styles = setOf("fill", "fill-opacity", "fill-rule", "stroke", "stroke-width", "stroke-opacity", "stroke-linecap",
        "stroke-linejoin", "stroke-miterlimit", "stroke-dasharray", "stroke-dashoffset", "opacity", "color", "stop-color", "stop-opacity",
        "clip-path", "clip-rule", "mask", "display", "visibility", "overflow", "vector-effect", "font", "font-family", "font-size",
        "font-weight", "font-style", "text-anchor", "text-decoration")
    private val attributes = styles + setOf("id", "version", "width", "height", "viewBox", "preserveAspectRatio", "x", "y", "x1", "y1", "x2", "y2",
        "cx", "cy", "r", "rx", "ry", "fx", "fy", "d", "points", "transform", "offset", "gradientUnits", "gradientTransform", "spreadMethod",
        "clipPathUnits", "maskUnits", "maskContentUnits", "dx", "dy", "style", "href")
    // Accepted and unused: none of these changes what a still picture shows.
    private val inert = setOf("class", "role", "type", "focusable", "tabindex", "lang", "space", "baseProfile", "enable-background",
        "pointer-events", "cursor", "shape-rendering", "text-rendering", "image-rendering", "color-rendering", "color-interpolation",
        "color-interpolation-filters", "line-height", "white-space")
    // The renderer always places text by its baseline. That is close enough for most values, but text that
    // should hang below its position would be drawn a whole line too high, often outside the picture.
    private val baselines = setOf("alignment-baseline", "dominant-baseline")
    private val hanging = setOf("hanging", "text-before-edge", "before-edge", "text-top", "top")
    private val inertPrefixes = listOf("data-", "aria-", "-inkscape-", "font-variant", "font-feature", "font-stretch")
    // Drawing tools spell out properties at their default, which asks for nothing.
    private val defaults = setOf("none", "normal", "auto", "0", "0px", "baseline", "start", "ltr", "tb", "lr-tb", "lr", "luminance")
    private val numeric = setOf("width", "height", "viewBox", "x", "y", "x1", "y1", "x2", "y2", "cx", "cy", "r", "rx", "ry", "fx", "fy", "dx", "dy",
        "d", "points", "transform", "gradientTransform", "stroke-width", "stroke-dasharray", "stroke-dashoffset", "stroke-miterlimit", "offset")
    private val number = Regex("[-+]?(?:[0-9]+\\.?[0-9]*|\\.[0-9]+)(?:[eE][-+]?[0-9]+)?")
    private val identifier = Regex("[^\\s'\"()<>#;]{1,128}")
    private val localUrl = Regex("(?i)url\\(\\s*(['\"]?)#([^\\s'\"()<>#;]{1,128})\\1\\s*\\)")
    private val cssPaint = Regex("(?i)\\b(?:fill|stroke)\\s*:\\s*${localUrl.pattern.removePrefix("(?i)")}")
    private val transparency = Regex("(?i)(?<![-\\w])opacity\\s*:")
    private const val LAYER = 64
    private val anyUrl = Regex("(?i)url\\s*\\(")
    // Older drawing tools write this line. It names a DTD that nothing here reads.
    private val plainDoctype = Regex("(?i)<!DOCTYPE\\s+svg[^<>\\[]{0,512}>")

    private fun ignorable(name: String, value: String) = name in inert || value.lowercase() in defaults ||
        name in baselines && value.trim().removeSuffix("!important").trim().lowercase() !in hanging || inertPrefixes.any(name::startsWith)

    private class Element(val kind: String) {
        val children = mutableListOf<Element>()
        val references = mutableListOf<Pair<String, Set<String>>>()
        var units = 1
        /** Work and nesting after references are followed; -1 while being measured, which exposes a cycle. */
        var cost = 0
        var nesting = 0
    }

    /** Returns the exact text that is safe to hand to the renderer. */
    fun inspect(source: String, cancellationCheck: () -> Unit = {}): String {
        require(source.length in 1..256 * 1024)
        val text = source.removePrefix("\uFEFF").replaceFirst(plainDoctype, "")
        require(!text.contains("<!DOCTYPE", true) && !text.contains("<!ENTITY", true)) { "SVG declarations are unsupported" }
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        val reader = factory.newSAXParser().xmlReader
        // Some Android SAX implementations omit these switches. The declaration
        // rejection and refusing resolver remain mandatory independent barriers.
        for (feature in listOf("http://xml.org/sax/features/external-general-entities", "http://xml.org/sax/features/external-parameter-entities")) {
            try { reader.setFeature(feature, false) } catch (_: org.xml.sax.SAXNotRecognizedException) { }
            catch (_: org.xml.sax.SAXNotSupportedException) { }
        }
        val ids = mutableMapOf<String, Element>()
        var root: Element? = null
        var nodes = 0; var attributeUnits = 0; var paths = 0; var characters = 0
        val css = StringBuilder()
        val open = ArrayDeque<Element>()
        val handler = object : DefaultHandler() {
            override fun resolveEntity(publicId: String?, systemId: String?): InputSource = throw SAXException("External SVG resources are unsupported")
            override fun processingInstruction(target: String?, data: String?) { throw IllegalArgumentException("SVG processing instructions are unsupported") }
            override fun error(e: org.xml.sax.SAXParseException) { throw e }
            override fun fatalError(e: org.xml.sax.SAXParseException) { throw e }
            override fun startElement(uri: String, localName: String, qName: String, attrs: Attributes) {
                cancellationCheck()
                require(++nodes <= 1024 && open.size < 32 && attrs.length <= 64)
                val drawn = uri.isEmpty() || uri == SVG
                val described = open.any { it.kind == "metadata" }
                require(if (nodes == 1) drawn && localName == "svg" else if (drawn) !described && localName in elements else true) { "Unsupported SVG element" }
                val element = Element(if (drawn) localName else "")
                open.lastOrNull()?.children?.add(element); open.addLast(element)
                if (root == null) root = element
                if (!drawn) return // The renderer skips other vocabularies, but still visits SVG elements inside them.
                if (localName == "path") require(++paths <= 512)
                if (localName == "mask") element.units += 512 // Each use allocates two full layers.
                for (index in 0 until attrs.length) {
                    val name = attrs.getLocalName(index); val value = attrs.getValue(index); val space = attrs.getURI(index).orEmpty()
                    attributeUnits += value.length; require(attributeUnits <= 256 * 1024 && value.length <= if (name == "d") 32768 else 8192)
                    element.units += value.length / 32
                    if (name !in attributes) {
                        // The renderer reads attributes by local name, so a foreign prefix hides nothing below.
                        require(space.isNotEmpty() || ignorable(name, value)) { "Unsupported SVG attribute" }
                        continue
                    }
                    if (name == "id") {
                        require(value.matches(identifier) && value !in ids)
                        ids[value] = element
                    }
                    fun checkValue(key: String, value: String) {
                        if (key == "opacity" && (value.trim().toFloatOrNull() ?: 0f) < 1f) element.units += LAYER // Drawn through a full layer.
                        val urls = localUrl.findAll(value).map { it.groupValues[2] }.toList()
                        require(!anyUrl.containsMatchIn(localUrl.replace(value, "")) && !value.contains('@'))
                        if (urls.isNotEmpty()) element.references += urls.map { it to when (key) {
                            "fill", "stroke" -> gradients
                            "clip-path" -> setOf("clipPath")
                            "mask" -> setOf("mask")
                            else -> throw IllegalArgumentException("Unsupported SVG reference")
                        } }
                        if (key in numeric) {
                            require(!value.contains("NaN", true) && !value.contains("Infinity", true))
                            val values = number.findAll(value).toList(); require(values.size <= 8192)
                            values.forEach { require(it.value.toDouble().let { v -> v.isFinite() && kotlin.math.abs(v) <= 1_000_000 }) }
                        }
                    }
                    when (name) {
                        "href" -> {
                            require((space.isEmpty() || space == XLINK) && value.startsWith("#")) { "External SVG resources are unsupported" }
                            element.references += value.drop(1) to when (localName) {
                                "use" -> elements - gradients - setOf("svg", "clipPath", "mask", "defs", "stop", "style", "metadata", "title", "desc")
                                in gradients -> gradients
                                else -> throw IllegalArgumentException("Unsupported SVG reference")
                            }
                        }
                        "style" -> value.split(';').filter(String::isNotBlank).forEach { declaration ->
                            val key = declaration.substringBefore(':').trim()
                            val setting = declaration.substringAfter(':', "").trim()
                            require(key in styles || ignorable(key, setting)) { "Unsupported SVG style" }
                            checkValue(key, setting)
                        }
                        else -> checkValue(name, value)
                    }
                }
            }
            override fun endElement(uri: String?, localName: String?, qName: String?) { open.removeLast() }
            override fun characters(ch: CharArray, start: Int, length: Int) {
                val kind = open.lastOrNull()?.kind
                if (kind == "style") css.append(ch, start, length)
                else if (kind in textElements || kind == "") { characters += length; require(characters <= 16 * 1024); open.last().units += (length + 31) / 32 }
                else require((start until start + length).all { ch[it].isWhitespace() })
            }
        }
        reader.contentHandler = handler; reader.entityResolver = handler; reader.errorHandler = handler
        reader.parse(InputSource(StringReader(text)))
        // No imports, escapes or references beyond a local gradient, so a stylesheet can only set plain values.
        val paints = cssPaint.findAll(css).map { it.groupValues[2] }.toList()
        require(css.length <= 16 * 1024 && css.count { it == '{' } <= 128 && css.none { it == '@' || it == '\\' } &&
            !anyUrl.containsMatchIn(cssPaint.replace(css, ""))) { "Unsupported SVG stylesheet" }
        root?.references?.addAll(paints.map { it to gradients })
        val perElement = if (transparency.containsMatchIn(css)) LAYER else 0 // A rule can reach everything that is drawn.
        fun measure(element: Element) {
            if (element.cost > 0) return
            require(element.cost == 0) { "SVG reference cycle" }
            element.cost = -1
            val inside = element.children + element.references.map { (id, kinds) ->
                requireNotNull(ids[id]?.takeIf { it.kind in kinds }) { "Unsupported SVG reference" }
            }
            var total = element.units.toLong() + if (element.kind == "stop" || element.kind in gradients) 0 else perElement
            for (child in inside) { measure(child); total += child.cost; element.nesting = maxOf(element.nesting, child.nesting + 1) }
            require(total <= MAX_COST && element.nesting <= 48) { "SVG expands beyond its limit" }
            element.cost = total.toInt()
        }
        measure(requireNotNull(root))
        cancellationCheck()
        return text
    }
}
