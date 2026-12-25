package dev.tinycast.android.extensions

import java.io.File
import java.net.URI
import java.net.URLDecoder
import java.util.Base64

internal data class DetailImageRequest(val source: String, val width: Int?, val height: Int?, val tint: String?)

/** Rendering hints are removed without rewriting an HTTPS service's other query bytes. */
internal fun detailImageRequest(source: String): DetailImageRequest {
    require(source.isNotBlank() && source.length <= 3 * 1024 * 1024 && source.none { it.code < 32 && it !in "\t\n\r" || it.code == 127 })
    val data = source.startsWith("data:", true)
    require(data || source.none { it in "\t\n\r" }) // Only an SVG or wrapped base64 written inline has lines.
    val queryStart = source.indexOf('?').takeIf { !data || source.substring(it + 1).startsWith("raycast-") }
    val uri = if (data) null else URI(source.replace(" ", "%20"))
    val query = if (data) queryStart?.let { source.substring(it + 1) } else uri?.rawQuery
    val remaining = mutableListOf<String>(); val hints = mutableMapOf<String, String>()
    query?.split('&')?.forEach { component ->
        val key = URLDecoder.decode(component.substringBefore('='), "UTF-8")
        val name = when (key) {
            "raycast-width" -> "width"; "raycast-height" -> "height"
            "raycast-tint-color", "raycast-tintColor" -> "tint"
            else -> null
        }
        if (name == null) remaining += component else {
            require(name !in hints) { "Ambiguous image rendering hint" }
            hints[name] = URLDecoder.decode(component.substringAfter('=', ""), "UTF-8")
        }
    }
    fun dimension(name: String): Int? = hints[name]?.let {
        if (it == "auto") null else {
            require(it.matches(Regex("[0-9]{1,4}")))
            it.toInt().also { value -> require(value in 1..2048) }
        }
    }
    val clean = if (data) {
        require(remaining.isEmpty()); queryStart?.let { source.substring(0, it) } ?: source
    } else {
        requireNotNull(uri); require(source.length <= 8192)
        val scheme = uri.scheme?.lowercase()
        require(scheme == null || scheme in listOf("file", "https")) { "Unsupported image source" }
        if (scheme == "https") require(!uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.port in listOf(-1, 443))
        else require(uri.rawAuthority.isNullOrBlank() && remaining.isEmpty())
        buildString {
            if (scheme != null) append(scheme).append(':')
            if (uri.rawAuthority != null) append("//").append(uri.rawAuthority)
            append(uri.rawPath.orEmpty())
            if (remaining.isNotEmpty()) append('?').append(remaining.joinToString("&"))
        }
    }
    val tint = hints["tint"]?.also { require(it.length in 1..128 && it.none(Char::isISOControl)) }
    return DetailImageRequest(clean, dimension("width"), dimension("height"), tint)
}

/** The file inside a `data:` source. Extensions often write an SVG as it is, with `;utf8` and stray percent signs, as browsers allow. */
internal fun detailImageData(source: String, limit: Int): ByteArray {
    val comma = source.indexOf(','); require(comma in 1..128)
    val header = source.substring(0, comma).lowercase().split(';').map(String::trim)
    val base64 = header.size > 1 && header.last() == "base64"
    require(header[0] in setOf("data:image/png", "data:image/jpeg", "data:image/jpg", "data:image/gif", "data:image/webp", "data:image/svg+xml"))
    require(base64 || header[0] == "data:image/svg+xml")
    require(header.drop(1).dropLast(if (base64) 1 else 0).all { it in setOf("utf8", "utf-8", "charset=utf8", "charset=utf-8", "charset=us-ascii") })
    val payload = source.substring(comma + 1)
    val bytes = if (base64) {
        val text = payload.filterNot { it in " \t\n\r" }; require(text.length <= (limit + 2) / 3 * 4)
        Base64.getDecoder().decode(text)
    } else URLDecoder.decode(payload.replace("+", "%2B").replace(Regex("%(?![0-9a-fA-F]{2})"), "%25"), "UTF-8").toByteArray(Charsets.UTF_8)
    require(bytes.size in 1..limit)
    return bytes
}

/** URI decoding precedes canonical containment, including siblings and symbolic links. [data] holds pictures the extension made itself. */
internal fun detailImageAsset(directory: File, source: String, data: File? = null): File {
    val uri = URI(source.replace(" ", "%20"))
    require((uri.scheme == null || uri.scheme == "file") && uri.rawAuthority.isNullOrBlank() && uri.query == null && uri.fragment == null)
    val path = requireNotNull(uri.path); require(path.isNotBlank() && '\u0000' !in path)
    val root = directory.canonicalFile
    val file = (if (File(path).isAbsolute) File(path) else File(File(root, "assets"), path)).canonicalFile
    require(listOfNotNull(root, data?.canonicalFile).any { file != it && file.toPath().startsWith(it.toPath()) }) { "Image is outside its extension's folders" }
    return file
}

/** Raycast swaps `icon.png` for `icon@dark.png` in dark mode when the package ships one. */
internal fun darkVariant(directory: File, file: File, dark: Boolean): File {
    if (!dark || file.nameWithoutExtension.endsWith("@dark")) return file
    val variant = File(file.parentFile, "${file.nameWithoutExtension}@dark.${file.extension}").canonicalFile
    return if (variant.isFile && variant.toPath().startsWith(directory.canonicalFile.toPath())) variant else file
}
