package dev.tinycast.android.extensions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import dev.tinycast.android.KeptText
import dev.tinycast.android.R

/** The runtime opener and native document links share one explicit scheme policy. */
internal fun extensionLinkUri(value: String): Uri {
    requireSaid(value.length in 1..8192 && value.none { it.code < 32 || it.code == 127 }) { KeptText(R.string.extensions_this_link_is_unavailable_on_android) }
    val uri = Uri.parse(value).normalizeScheme()
    requireSaid(uri.scheme in listOf("https", "http", "mailto", "geo")) { KeptText(R.string.extensions_this_link_is_unavailable_on_android) }
    if (uri.scheme in listOf("http", "https")) {
        val host = uri.host
        requireSaid(!uri.isOpaque && !host.isNullOrBlank() && host.none { it.isWhitespace() || it.code < 32 || it.code == 127 }) {
            KeptText(R.string.extensions_this_link_is_unavailable_on_android)
        }
    } else requireSaid(!uri.schemeSpecificPart.isNullOrBlank()) { KeptText(R.string.extensions_this_link_is_unavailable_on_android) }
    return uri
}

internal fun openExtensionLink(context: Context, target: String) {
    val uri = extensionLinkUri(target)
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: ActivityNotFoundException) {
        throw HostFailure(KeptText(R.string.extensions_no_app_can_open_this_link))
    } catch (_: SecurityException) {
        throw HostFailure(KeptText(R.string.extensions_android_could_not_open_this_link))
    }
}
