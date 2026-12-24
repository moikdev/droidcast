package dev.tinycast.android

import androidx.annotation.StringRes
import java.util.Locale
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

/** Ported from Tinycast's ClipboardFilter.swift (AGPL-3.0-or-later). */
internal object ClipText {
    const val MAX_COUNT = 100
    private const val MAX_BODY = 131_072
    private const val MAX_LINK = 2048
    private val whitespace = Regex("\\s")
    private val scheme = Regex("^([A-Za-z+.-]+)://.+")
    private val hostLabel = Regex("[A-Za-z0-9-]+")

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

    /** An ARGB color, or null. The same notations as in search. Malformed values are refused, because a wrong swatch is worse than none. */
    fun color(text: String): Int? = ColorValue.parse(text)?.run {
        listOf(alpha, red, green, blue).fold(0) { value, channel -> (value shl 8) or (channel * 255).roundToInt() }
    }
}
