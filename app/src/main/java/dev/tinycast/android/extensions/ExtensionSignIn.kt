package dev.tinycast.android.extensions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import androidx.annotation.StringRes
import dev.tinycast.android.AiEndpoint
import dev.tinycast.android.KeptText
import dev.tinycast.android.MainActivity
import dev.tinycast.android.McpOAuth
import dev.tinycast.android.R
import dev.tinycast.android.Said
import dev.tinycast.android.tr
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicReference

/** A checked authorization page. The runtime creates the PKCE verifier, challenge and state. */
internal class ExtensionSignInRequest private constructor(val url: String, val host: String, val scheme: String, private val state: String) {
    /** True only for this request's own redirect: its scheme, its path and exactly one matching state. */
    fun accepts(redirect: String?): Boolean {
        if (redirect == null || redirect.length > MAX_URL) return false
        val address = redirect.substringBefore('#').substringBefore('?').removeSuffix("/")
        if (address != REDIRECTS.getValue(scheme)) return false
        val returned = query(redirect)["state"]?.singleOrNull() ?: return false
        return MessageDigest.isEqual(returned.toByteArray(), state.toByteArray())
    }

    companion object {
        private const val MAX_URL = 8192
        // The redirect addresses the unchanged runtime registers with providers.
        private val REDIRECTS = mapOf("raycast" to "raycast://oauth", "com.raycast" to "com.raycast:/oauth", McpOAuth.SCHEME to McpOAuth.REDIRECT)

        /** [local] also accepts a page on this device without HTTPS. */
        fun parse(url: String, scheme: String, local: Boolean = false): ExtensionSignInRequest {
            require(scheme in REDIRECTS) { "OAuth sign-in needs a redirect that Droidcast supports" }
            require(url.length <= MAX_URL) { "This sign-in address is too long" }
            val address = runCatching { URI(url.substringBefore('?').substringBefore('#')) }.getOrNull()
            require((address?.scheme.equals("https", true) || local && AiEndpoint.isLocalHttp(address.toString())) && !address?.host.isNullOrBlank() && address?.userInfo == null) {
                "OAuth sign-in needs an https address"
            }
            val query = query(url)
            // Another app could also claim the redirect scheme. PKCE makes a stolen
            // code useless, and the state ties the answer to this request.
            require(query["code_challenge_method"] == listOf("S256") && !query["code_challenge"]?.singleOrNull().isNullOrBlank()) {
                "OAuth sign-in needs PKCE with S256 on Android"
            }
            val state = query["state"]?.singleOrNull()
            require(!state.isNullOrBlank()) { "OAuth sign-in needs a state value on Android" }
            return ExtensionSignInRequest(url, address!!.host, scheme, state)
        }

        private fun query(url: String): Map<String, List<String>> = url.substringBefore('#').substringAfter('?', "").split('&')
            .filter { it.isNotEmpty() }.groupBy({ decode(it.substringBefore('=')) }, { decode(it.substringAfter('=', "")) })
        private fun decode(value: String) = try { URLDecoder.decode(value, "UTF-8") } catch (_: IllegalArgumentException) { value }
    }
}

/** Why a sign-in ended without an answer. Its message is for an extension's code, so it stays English. */
internal class SignInFailure(val reason: Reason) : IllegalStateException(), Said {
    enum class Reason(@StringRes private val id: Int) {
        CANCELLED(R.string.extensions_sign_in_was_cancelled), TIMED_OUT(R.string.extensions_sign_in_timed_out_try_again), ALREADY_OPEN(R.string.extensions_another_sign_in_is_already_open), NO_BROWSER(R.string.extensions_install_a_web_browser_to_sign_in);
        val said get() = KeptText(id)
    }
    override val said get() = reason.said
    override val message get() = said.english
}

/** Holds the one sign-in this process is waiting for. A redirect is used once, then forgotten. */
internal object ExtensionSignIn {
    const val RETURN = "dev.droidcast.SIGN_IN_RETURN"
    private const val TIMEOUT_MILLIS = 10 * 60_000L
    private class Pending(val request: ExtensionSignInRequest) { val redirect = CompletableDeferred<String>() }
    private val pending = AtomicReference<Pending?>()
    val waiting get() = pending.get() != null
    /** The window that shows again after the browser. */
    @Volatile var returnTo: Class<out Activity> = MainActivity::class.java; private set

    fun deliver(redirect: String?): Boolean {
        val current = pending.get() ?: return false
        return current.request.accepts(redirect) && pending.compareAndSet(current, null) && current.redirect.complete(redirect!!)
    }

    /** Returns the redirect address. Nothing opens until the person agrees, and closing the command cancels it. */
    suspend fun authorize(prompts: ExtensionPrompts, extension: String, request: ExtensionSignInRequest,
                          timeoutMillis: Long = TIMEOUT_MILLIS, returnTo: Class<out Activity> = MainActivity::class.java,
                          message: KeptText = KeptText(R.string.extensions_opens_this_site_in_your_browser_after_you, shownName(extension)),
                          open: (String) -> Unit): String {
        val current = Pending(request)
        if (!pending.compareAndSet(null, current)) throw SignInFailure(SignInFailure.Reason.ALREADY_OPEN)
        this.returnTo = returnTo
        try {
            if (!prompts.ask(ExtensionPrompt(KeptText(R.string.extensions_sign_in_to, request.host), message, KeptText(R.string.extensions_open_browser), KeptText(R.string.cancel)))) throw SignInFailure(SignInFailure.Reason.CANCELLED)
            open(request.url)
            return withTimeoutOrNull(timeoutMillis) {
                coroutineScope {
                    val prompt = launch {
                        while (prompts.ask(ExtensionPrompt(KeptText(R.string.extensions_waiting_for, request.host),
                                KeptText(R.string.extensions_finish_signing_in_there_and_you_come_back),
                                KeptText(R.string.extensions_open_browser_again), KeptText(R.string.extensions_cancel_sign_in)))) {
                            try { open(request.url) } catch (failure: IllegalStateException) { current.redirect.completeExceptionally(failure) }
                        }
                        current.redirect.completeExceptionally(SignInFailure(SignInFailure.Reason.CANCELLED))
                    }
                    try { current.redirect.await() } finally { prompt.cancel() }
                }
            } ?: throw SignInFailure(SignInFailure.Reason.TIMED_OUT)
        } finally { pending.compareAndSet(current, null) }
    }

    /** A Custom Tab where the browser supports one, in its own task so other apps stay reachable. */
    fun openBrowser(context: Context, url: String) {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtras(Bundle().apply { putBinder("android.support.customtabs.extra.SESSION", null) })
        try { context.startActivity(intent) } catch (_: ActivityNotFoundException) { throw SignInFailure(SignInFailure.Reason.NO_BROWSER) }
    }
}

/** Receives the browser's redirect. Links that answer no open request are dropped without opening Droidcast. */
class ExtensionSignInActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val accepted = intent.action == Intent.ACTION_VIEW && ExtensionSignIn.deliver(intent.dataString)
        setIntent(Intent())
        if (accepted) startActivity(Intent(this, ExtensionSignIn.returnTo).setAction(ExtensionSignIn.RETURN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        else Toast.makeText(this, tr(R.string.extensions_droidcast_isnt_waiting_for_this_sign_in), Toast.LENGTH_LONG).show()
        finish()
    }
}
