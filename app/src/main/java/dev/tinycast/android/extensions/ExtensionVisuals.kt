package dev.tinycast.android.extensions

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.Appearance
import dev.tinycast.android.BoxWithConstraints
import dev.tinycast.android.R
import dev.tinycast.android.themedVariant
import dev.tinycast.android.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/** What an `Image.ImageLike` value asks for, in the variant that fits the appearance. */
internal sealed interface GridVisual {
    data class Image(val source: String, val mask: String = "", val fallback: GridVisual? = null) : GridVisual
    /** A built-in Raycast icon name, drawn with Material Symbols. */
    data class Icon(val name: String) : GridVisual
    data class Symbol(val value: String) : GridVisual
    data class Swatch(val value: String) : GridVisual
    data class Unsupported(@StringRes val reason: Int = R.string.extensions_no_preview) : GridVisual
}
private val builtInName = Regex("[a-z0-9]+(?:-[a-z0-9]+)*-16")

internal fun gridVisual(value: Any?, depth: Int = 0): GridVisual {
    if (depth > 4) return GridVisual.Unsupported()
    if (value is JSONObject) {
        fun adaptive(name: String): Any? = value.opt(name).let { if (it is JSONObject) themedVariant(it) else it }
        if (value.has("value")) return gridVisual(value.opt("value"), depth + 1)
        if (value.has("fileIcon")) return GridVisual.Unsupported(R.string.extensions_file_icons_are_unavailable_on_android)
        if (value.has("color")) return GridVisual.Swatch(metadataColorName(value.opt("color")))
        val fallback = adaptive("fallback")?.let { gridVisual(it, depth + 1) }?.takeUnless { it is GridVisual.Unsupported }
        return when (val visual = gridVisual(adaptive("source"), depth + 1)) {
            is GridVisual.Image -> visual.copy(mask = value.optString("mask"), fallback = fallback)
            is GridVisual.Unsupported -> fallback ?: visual
            else -> visual
        }
    }
    if (value !is String || value.isBlank()) return GridVisual.Unsupported()
    if (value.startsWith("data:", true)) return GridVisual.Image(value)
    if (value.length > 8192) return GridVisual.Unsupported()
    if (builtInName.matches(value)) return GridVisual.Icon(value)
    if (value.codePoints().anyMatch { it > 127 } && value.none { it in "/:." }) return GridVisual.Symbol(value)
    return GridVisual.Image(value)
}

internal fun metadataColorName(value: Any?): String = when (value) {
    is JSONObject -> (themedVariant(value) as? String).orEmpty()
    is String -> value
    else -> ""
}
private fun tintValue(value: Any?): Any? {
    val image = if (value is JSONObject && value.has("value")) value.opt("value") else value
    return (image as? JSONObject)?.opt("tintColor")?.takeIf { it != JSONObject.NULL }
}
internal fun visualTint(value: Any?): Color? = tintValue(value)?.let(::metadataTint)

/** Immutable values matching the currently rendered metadata visual. */
internal data class MetadataIconSignature(val visual: GridVisual, val tint: String)
internal fun metadataIconSignature(value: Any?) = MetadataIconSignature(gridVisual(value), metadataColorName(tintValue(value)))

/** The CSS notations Raycast's raw colors use, as ARGB. Named colors are left to Android. */
internal fun cssColor(value: String): Int? {
    val text = value.trim().lowercase()
    if (text.startsWith("#")) {
        val digits = text.drop(1)
        if (digits.any { it !in '0'..'9' && it !in 'a'..'f' }) return null
        val hex = when (digits.length) { 3, 4 -> digits.map { "$it$it" }.joinToString(""); 6, 8 -> digits; else -> return null }
        // CSS puts alpha last; Android's own parser reads it first.
        return ((if (hex.length == 8) hex.drop(6).toInt(16) else 255) shl 24) or hex.take(6).toInt(16)
    }
    val call = Regex("(rgb|hsl)a?\\(([^()]{1,64})\\)").matchEntire(text) ?: return null
    val parts = call.groupValues[2].split(Regex("[\\s,/]+")).filter(String::isNotEmpty)
    if (parts.size !in 3..4) return null
    fun part(index: Int, whole: Float): Float? = parts[index].let { part ->
        (if (part.endsWith("%")) part.dropLast(1).toFloatOrNull()?.div(100) else part.removeSuffix("deg").toFloatOrNull()?.div(whole))?.takeIf(Float::isFinite)
    }
    val alpha = (if (parts.size == 4) part(3, 1f) ?: return null else 1f).coerceIn(0f, 1f)
    val channels = if (call.groupValues[1] == "rgb") List(3) { part(it, 255f) ?: return null } else {
        val hue = ((part(0, 360f) ?: return null) % 1f + 1f) % 1f * 12
        val saturation = (part(1, 100f) ?: return null).coerceIn(0f, 1f); val light = (part(2, 100f) ?: return null).coerceIn(0f, 1f)
        listOf(0f, 8f, 4f).map { offset ->
            val k = (offset + hue) % 12
            light - saturation * min(light, 1 - light) * max(-1f, min(min(k - 3, 9 - k), 1f))
        }
    }
    return (listOf(alpha) + channels).fold(0) { argb, channel -> (argb shl 8) or (channel.coerceIn(0f, 1f) * 255).roundToInt() }
}
internal fun extensionColor(name: String): Color? = when (name) {
    "raycast-blue" -> PaletteTheme.tint(0xff3b82f6, 0xff1d4ed8); "raycast-green" -> PaletteTheme.tint(0xff22c55e, 0xff166534)
    "raycast-red" -> PaletteTheme.tint(0xffef4444, 0xffb91c1c); "raycast-yellow" -> PaletteTheme.tint(0xffeab308, 0xff854d0e)
    "raycast-orange" -> PaletteTheme.tint(0xfff97316, 0xff9a3412); "raycast-purple" -> PaletteTheme.tint(0xffa855f7, 0xff7e22ce)
    "raycast-magenta" -> PaletteTheme.tint(0xffd946ef, 0xff86198f); "raycast-primary-text" -> PaletteTheme.ink; "raycast-secondary-text" -> PaletteTheme.secondary
    else -> cssColor(name)?.let(::Color)
        ?: if (name.startsWith("#")) null else runCatching { Color(android.graphics.Color.parseColor(name)) }.getOrNull()
}
/** Text and icon colors, shifted until they can be read on the palette unless the extension opts out. */
internal fun metadataTint(value: Any?, fallback: Color = PaletteTheme.ink): Color {
    var color = extensionColor(metadataColorName(value)) ?: return fallback
    if ((value as? JSONObject)?.opt("adjustContrast") == false) return color
    if (!Appearance.dark) { while (color.luminance() > .18f) color = lerp(color, Color.Black, .2f).copy(alpha = color.alpha) }
    else if (color.luminance() < .12f) while (color.luminance() < .35f) color = lerp(color, Color.White, .2f).copy(alpha = color.alpha)
    return color
}

/** Bundled Material Symbols path data, read once and parsed per icon away from the main thread. */
internal object ExtensionIcons {
    @Volatile private var table: Map<String, String>? = null
    private val paths = ConcurrentHashMap<String, Path>()
    fun parse(text: String): Map<String, String> = text.lineSequence().filter { '\t' in it }
        .associate { it.substringBefore('\t') to it.substringAfter('\t') }
    /** Once the table is in memory an icon is ready at once, so it is there in the first frame. */
    fun cached(name: String): Path? = paths[name] ?: table?.let { path(it, name) }
    private fun path(rows: Map<String, String>, name: String): Path? =
        rows[name]?.let { data -> PathParser().parsePathString(data).toPath().also { paths[name] = it } }
    suspend fun load(context: Context, name: String): Path? = paths[name] ?: withContext(Dispatchers.IO) { path(rows(context), name) }
    /** Reads the table from the app's package, so not on the main thread. */
    fun names(context: Context): Set<String> = rows(context).keys
    private fun rows(context: Context) = table ?: parse(context.assets.open("extension-icons.tsv").bufferedReader().use { it.readText() }).also { table = it }
}

/**
 * Runs [load] and comes back on Main, where its result becomes state. Compose can lose a state change that reaches it
 * from another thread while it hands out earlier ones. The app never does that, but the effects of a Compose UI test
 * resume wherever the work ended, and a loaded picture could then stay on "loading".
 */
internal suspend fun <T> loadForMain(load: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { load() }

@Composable
internal fun BuiltInIcon(name: String, tint: Color, modifier: Modifier = Modifier) {
    val number = if (name.startsWith("number-")) name.removePrefix("number-").removeSuffix("-16") else null
    if (number != null) {
        BoxWithConstraints(modifier.padding(1.dp).border(1.5.dp, tint, RoundedCornerShape(25)).testTag("icon-$name"), contentAlignment = Alignment.Center) {
            val font = with(LocalDensity.current) { (minOf(maxWidth, maxHeight) * .5f).toSp() }
            Text(number, color = tint, fontSize = font, lineHeight = font, maxLines = 1, softWrap = false)
        }
        return
    }
    val context = LocalContext.current
    val loaded by key(name) { produceState(ExtensionIcons.cached(name)?.let { Result.success(it) }, name) {
        if (value == null) value = loadForMain { ExtensionIcons.load(context, name) }?.let { Result.success(it) } ?: Result.failure(NoSuchElementException())
    } }
    val path = loaded?.getOrNull()
    if (path != null) Canvas(modifier.testTag("icon-$name")) {
        val scale = size.minDimension / 960
        withTransform({ translate((size.width - size.minDimension) / 2, (size.height - size.minDimension) / 2); scale(scale, scale, Offset.Zero); translate(0f, 960f) }) {
            drawPath(path, tint)
        }
    } else Box(modifier, contentAlignment = Alignment.Center) { if (loaded != null) UnavailableIcon() }
}

@Composable
private fun UnavailableIcon() = Canvas(Modifier.size(18.dp).semantics { contentDescription = tr(R.string.extensions_icon_unavailable) }) {
    // An empty frame with a line through it, so it cannot be taken for one of the extension's own icons.
    val line = 1.5.dp.toPx(); val edge = line / 2
    drawRoundRect(PaletteTheme.secondary, Offset(edge, edge), Size(size.width - line, size.height - line), CornerRadius(3.dp.toPx()), Stroke(line))
    drawLine(PaletteTheme.secondary, Offset(size.width * .25f, size.height * .75f), Offset(size.width * .75f, size.height * .25f), line, StrokeCap.Round)
}

/** Any extension image position: built-in icon, emoji, color, package file, data or HTTPS image, with its fallback. */
@Composable
internal fun NativeDetailIcon(value: Any?, images: ExtensionDetailImages, modifier: Modifier = Modifier, size: Dp = 24.dp,
                              description: String = tr(R.string.extensions_metadata_icon)) {
    VisualIcon(gridVisual(value), visualTint(value), images, modifier.size(size), size, description)
}

@Composable
internal fun VisualIcon(visual: GridVisual, tint: Color?, images: ExtensionDetailImages, modifier: Modifier, size: Dp, description: String) {
    when (visual) {
        is GridVisual.Icon -> BuiltInIcon(visual.name, tint ?: PaletteTheme.ink, modifier.semantics { contentDescription = description })
        is GridVisual.Image -> NativeDetailImage(visual.source, description, images, modifier.clip(maskShape(visual.mask)), inline = true, tint = tint,
            edge = if (size > 48.dp) 256 else 128, crop = visual.mask == "circle", unavailable = {
                val fallback = visual.fallback
                if (fallback == null) UnavailableIcon() else VisualIcon(fallback, tint, images, Modifier.fillMaxSize(), size, description)
            })
        is GridVisual.Symbol -> Box(modifier.semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
            // Fits the icon box, not the reader's text size.
            val font = with(LocalDensity.current) { (size * .72f).toSp() }
            Text(visual.value, fontSize = font, lineHeight = font, maxLines = 1, softWrap = false, color = tint ?: PaletteTheme.ink)
        }
        is GridVisual.Swatch -> Canvas(modifier.semantics { contentDescription = tr(R.string.extensions_color_icon) }) {
            drawCircle(extensionColor(visual.value) ?: PaletteTheme.control, this.size.minDimension * .4f)
        }
        is GridVisual.Unsupported -> Box(modifier, contentAlignment = Alignment.Center) { UnavailableIcon() }
    }
}

internal fun maskShape(mask: String): Shape = when (mask) {
    "circle" -> CircleShape
    "roundedRectangle" -> RoundedCornerShape(20)
    else -> RectangleShape
}
