package dev.tinycast.android

import androidx.annotation.StringRes
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

/** The kinds are exclusive: a saved URL is a link, not a narrower kind of text. */
internal enum class ClipType(@StringRes private val many: Int, @StringRes private val one: Int, @StringRes private val none: Int) {
    ALL(R.string.launcher_all_types, R.string.saved_clip, R.string.launcher_no_saved_clips_yet),
    TEXT(R.string.text, R.string.launcher_saved_text, R.string.launcher_no_saved_text_yet),
    LINK(R.string.links, R.string.launcher_saved_link, R.string.launcher_no_saved_links_yet),
    IMAGE(R.string.images, R.string.launcher_saved_image, R.string.launcher_no_saved_images_yet),
    COLOR(R.string.colors, R.string.launcher_saved_color, R.string.launcher_no_saved_colors_yet);

    val label get() = tr(many)
    val rowLabel get() = tr(one)
    val emptyLabel get() = tr(none)

    fun accepts(command: Command) = this == ALL || of(command) == this

    companion object {
        /** Only images carry a MIME type; what text holds is derived here and never stored. */
        fun of(command: Command) = if (command.mimeType != null) IMAGE else ClipText.type(command.payload)
    }
}

/** Ported from Tinycast's ClipboardFilter.swift and ColorValue.swift (AGPL-3.0-or-later). */
internal object ClipText {
    const val MAX_COUNT = 100
    private const val MAX_BODY = 131_072
    private const val MAX_LINK = 2048
    private const val MAX_COLOR = 64
    private val whitespace = Regex("\\s")
    private val scheme = Regex("^([A-Za-z+.-]+)://.+")
    private val hostLabel = Regex("[A-Za-z0-9-]+")
    private val number = Regex("-?(?:\\d+\\.?\\d*|\\.\\d+)")
    private val hex = Regex("#?(?:[0-9A-Fa-f]{3,4}|[0-9A-Fa-f]{6}|[0-9A-Fa-f]{8})")

    /** A link without a scheme needs an ending people really copy, or every `report.pdf` becomes one. */
    private val endings = setOf("com", "org", "net", "edu", "gov", "io", "co", "ai", "app", "dev", "me", "info", "biz",
        "xyz", "tv", "ly", "gg", "to", "uk", "us", "eu", "de", "fr", "es", "it", "nl", "se", "no", "fi", "dk", "ch", "at",
        "be", "ie", "cz", "ru", "ua", "tr", "cn", "jp", "kr", "hk", "sg", "au", "nz", "ca", "mx", "br", "ar", "za")

    /** The backup reader's limits, so a saved clip can always be exported. */
    fun validate(item: SavedItem) {
        require(item.title.length <= 512) { tr(R.string.launcher_use_a_name_of_up_to_512_characters) }
        require(item.body.isNotBlank()) { tr(R.string.launcher_add_the_text_you_want_to_keep) }
        require(item.body.length <= MAX_BODY) { tr(R.string.launcher_this_clip_is_too_long_use_up_to_characters, MAX_BODY) }
    }

    fun type(text: String): ClipType = when {
        text.length > MAX_LINK -> ClipType.TEXT
        color(text) != null -> ClipType.COLOR
        isLink(text.trim()) -> ClipType.LINK
        else -> ClipType.TEXT
    }

    /** The address a browser can open, or null when the text is not a web link. */
    fun webLink(text: String): String? {
        val token = text.trim()
        if (type(text) != ClipType.LINK) return null
        val name = scheme.find(token)?.groupValues?.get(1)?.lowercase(Locale.ROOT) ?: return "https://$token"
        // Android matches the scheme by exact case, so `HTTPS:` would find no browser.
        return if (name == "https" || name == "http") name + token.drop(name.length) else null
    }

    private fun isLink(token: String): Boolean {
        if (token.isEmpty() || whitespace.containsMatchIn(token) || token.startsWith("mailto:", true)) return false
        if (scheme.matches(token)) return true
        val host = token.takeWhile { it !in "/?#:" }
        val labels = host.split('.')
        if (labels.size < 2 || !labels.all(hostLabel::matches)) return false
        // Hosts are written in lower case, which keeps `Safari.app` out of the links.
        return host.startsWith("www.", true) || (host.none(Char::isUpperCase) && labels.last() in endings)
    }

    /** An ARGB color, or null. Malformed values are refused, because a wrong swatch is worse than none. */
    fun color(text: String): Int? {
        if (text.length > MAX_LINK) return null
        val token = text.trim()
        if (token.length !in 3..MAX_COLOR) return null
        if (hex.matches(token)) {
            // Six bare digits are more often a code than a color, so those need a letter or a `#`.
            if (!token.startsWith('#') && (token.length != 6 || token.none(Char::isLetter))) return null
            return hexColor(token.removePrefix("#"))
        }
        if (!token.endsWith(')') || '(' !in token) return null
        val parts = arguments(token.substringAfter('(').dropLast(1)) ?: return null
        val alpha = if (parts.size == 4) channel(parts[3], 1.0) ?: return null else 1.0
        return when (token.substringBefore('(').lowercase(Locale.ROOT)) {
            "rgb", "rgba" -> {
                val (red, green, blue) = parts.take(3).map { channel(it, 255.0) ?: return null }
                argb(alpha, red, green, blue)
            }
            "hsl", "hsla" -> {
                val hue = parts[0].lowercase(Locale.ROOT).removeSuffix("deg").takeIf(number::matches)?.toDouble() ?: return null
                // CSS writes both as percentages. A bare 100 would otherwise read as white.
                if (!parts[1].endsWith('%') || !parts[2].endsWith('%')) return null
                val saturation = (channel(parts[1], 1.0) ?: return null).coerceIn(0.0, 1.0)
                val lightness = (channel(parts[2], 1.0) ?: return null).coerceIn(0.0, 1.0)
                hsl(alpha, hue.mod(360.0), saturation, lightness)
            }
            else -> null
        }
    }

    private fun hexColor(digits: String): Int {
        // Shorthand doubles each digit: #0f0 is #00ff00.
        val full = if (digits.length <= 4) digits.map { "$it$it" }.joinToString("") else digits
        val value = full.toLong(16)
        return if (full.length == 6) (0xFF000000L or value).toInt()
        else ((value and 0xFF shl 24) or (value ushr 8)).toInt()
    }

    /** `a, b, c, d` or `a b c / d`, never a mix of the two. */
    private fun arguments(body: String): List<String>? {
        val parts = if (',' in body) {
            if ('/' in body) return null
            body.split(',').map(String::trim)
        } else {
            val sides = body.split('/').map { side -> side.trim().split(Regex("\\s+")).filter(String::isNotEmpty) }
            if (sides[0].size != 3 || sides.size > 2 || (sides.size == 2 && sides[1].size != 1)) return null
            sides.flatten()
        }
        return parts.takeIf { it.size in 3..4 && it.none(String::isEmpty) }
    }

    /** A plain value as a fraction of [scale]; a percentage is always a fraction of the whole. */
    private fun channel(text: String, scale: Double): Double? {
        val value = text.removeSuffix("%").takeIf(number::matches)?.toDouble() ?: return null
        return value / if (text.endsWith('%')) 100.0 else scale
    }

    private fun hsl(alpha: Double, hue: Double, saturation: Double, lightness: Double): Int {
        val chroma = (1 - abs(2 * lightness - 1)) * saturation
        val second = chroma * (1 - abs((hue / 60).mod(2.0) - 1))
        val base = lightness - chroma / 2
        val (red, green, blue) = when ((hue / 60).toInt()) {
            0 -> Triple(chroma, second, 0.0)
            1 -> Triple(second, chroma, 0.0)
            2 -> Triple(0.0, chroma, second)
            3 -> Triple(0.0, second, chroma)
            4 -> Triple(second, 0.0, chroma)
            else -> Triple(chroma, 0.0, second)
        }
        return argb(alpha, red + base, green + base, blue + base)
    }

    private fun argb(vararg channels: Double): Int =
        channels.fold(0) { value, channel -> (value shl 8) or (channel.coerceIn(0.0, 1.0) * 255).roundToInt() }
}
