package dev.tinycast.android

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

/**
 * What a quicklink opens. [parse] checks a link twice: as typed, when it is saved or imported, and
 * filled in, when it opens. The scheme must be written out, so a pasted value can never choose it.
 */
internal class LinkTarget private constructor(val scheme: String, val uri: String, val app: String? = null) {
    private val web get() = scheme == "https" || scheme == "http"

    fun intent(): Intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).setPackage(app).apply {
        // Like a browser, reach only the screens an app offers to links.
        if (!web || app != null) addCategory(Intent.CATEGORY_BROWSABLE)
    }

    fun inDefaultApp() = LinkTarget(scheme, uri)

    val unavailable get() = if (app != null) tr(R.string.custom_is_not_installed_or_does_not_accept_this, app)
        else tr(R.string.custom_no_app_on_this_device_accepts_links, scheme)

    companion object {
        /** An intent is copied to the other app through a buffer of about 1 MB. */
        const val MAX_LENGTH = 100_000
        val TOO_LONG get() = tr(R.string.custom_this_link_is_too_long_to_open_use_less_text)
        // These reach files, app data or code instead of a screen that expects links.
        private val blocked = setOf("android-app", "android.resource", "blob", "content", "data", "file", "filesystem", "jar", "javascript", "vbscript", "view-source")
        private val schemePattern = Regex("[A-Za-z][A-Za-z0-9+.-]+")
        /**
         * Longer than any package Android installs, so a hostile link cannot exhaust the pattern's stack.
         * Apps often use their package as a scheme, so this limits the scheme too: messages show it.
         */
        private const val MAX_PACKAGE = 255
        private val packagePattern = Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z][A-Za-z0-9_]*)+")
        private val hostAndPort = Regex("\\d{1,5}([/?#].*)?", RegexOption.DOT_MATCHES_ALL)

        fun isPackage(value: String) = value.length <= MAX_PACKAGE && packagePattern.matches(value)

        fun parse(link: String): LinkTarget {
            val written = link.substringBefore(':', "")
            val rest = link.substringAfter(':', "")
            val scheme = written.lowercase(Locale.ROOT)
            // `localhost:8080` and `example.com:8080` have the shape of a scheme.
            val address = (scheme == "localhost" || '.' in scheme) && hostAndPort.matches(rest)
            require(written.length <= MAX_PACKAGE && schemePattern.matches(written) && rest.isNotBlank() && !address) {
                tr(R.string.custom_start_the_link_with_https_or_with_an_app)
            }
            require(scheme !in blocked) { tr(R.string.custom_droidcast_does_not_open_links, scheme) }
            if (scheme == "intent") return intentLink(rest)
            if (scheme == "https" || scheme == "http") require(hasHost(rest)) { tr(R.string.custom_enter_a_complete_https_or_http_url) }
            return LinkTarget(scheme, "$scheme:$rest")
        }

        private fun hasHost(rest: String): Boolean = rest.startsWith("//") &&
            rest.drop(2).takeWhile { it !in "/\\?#" }.substringAfterLast('@').replace(Regex(":\\d*$"), "").isNotBlank()

        /**
         * `intent://path#Intent;scheme=x;package=y;end`. Read here rather than with Intent.parseUri,
         * so a component, selector, extra, flag or anything else unknown is refused, not filtered.
         */
        private fun intentLink(rest: String): LinkTarget {
            val start = rest.lastIndexOf("#Intent;")
            require(start >= 0 && rest.endsWith(";end")) { tr(R.string.custom_an_intent_link_ends_with_intent_scheme) }
            var scheme: String? = null
            var app: String? = null
            for (field in rest.substring(start + 8).removeSuffix("end").split(';').filter(String::isNotEmpty)) {
                val value = field.substringAfter('=', "")
                when {
                    // Written once and as a bare name, a filled-in value can neither replace it nor add a host or another link.
                    field.startsWith("scheme=") && scheme == null && ':' !in value -> scheme = value
                    field.startsWith("package=") && app == null && isPackage(value) -> app = value
                    field == "action=${Intent.ACTION_VIEW}" || field == "category=${Intent.CATEGORY_BROWSABLE}" -> Unit
                    else -> throw IllegalArgumentException(tr(R.string.custom_an_intent_link_can_only_set_a_scheme_a))
                }
            }
            require(!"intent".equals(scheme, ignoreCase = true)) { tr(R.string.custom_an_intent_link_cannot_contain_another_one) }
            return parse("${scheme.orEmpty()}:${rest.substring(0, start)}").let { LinkTarget(it.scheme, it.uri, app) }
        }
    }
}

@Composable
internal fun LinkField(state: SnippetText, change: (String) -> Unit) {
    OutlinedTextField(state.value, { val edited = it.text != state.value.text; state.value = it; if (edited) change(it.text) },
        label = { Text(tr(R.string.link), fontSize = 12.sp) }, placeholder = { Text("https://example.com/search?q={query}", fontSize = 13.sp) },
        singleLine = true, shape = RoundedCornerShape(10.dp), textStyle = TextStyle(fontSize = 14.sp),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Uri),
        modifier = Modifier.paletteFocusBookmark().fillMaxWidth().testTag("editor-body"))
}
