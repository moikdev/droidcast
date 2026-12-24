package dev.tinycast.android.extensions

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import dev.tinycast.android.AiEndpoint
import dev.tinycast.android.MainActivity
import dev.tinycast.android.McpOAuth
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
internal class SignInFailure(val reason: Reason) : IllegalStateException(reason.message) {
    enum class Reason(val message: String) {
        CANCELLED("Sign-in was cancelled"), TIMED_OUT("Sign-in timed out. Try again."), ALREADY_OPEN("Another sign-in is already open"), NO_BROWSER("Install a web browser to sign in")
    }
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
                          message: String = "${shownName(extension)} opens this site in your browser. After you sign in, it can use the access you approve there. Droidcast keeps the sign-in encrypted on this device.",
                          open: (String) -> Unit): String {
        val current = Pending(request)
        if (!pending.compareAndSet(null, current)) throw SignInFailure(SignInFailure.Reason.ALREADY_OPEN)
        this.returnTo = returnTo
        try {
            if (!prompts.ask(ExtensionPrompt("Sign in to ${request.host}?", message, "Open browser", "Cancel"))) throw SignInFailure(SignInFailure.Reason.CANCELLED)
            open(request.url)
            return withTimeoutOrNull(timeoutMillis) {
                coroutineScope {
                    val prompt = launch {
                        while (prompts.ask(ExtensionPrompt("Waiting for ${request.host}",
                                "Finish signing in there and you come back here. Keep Droidcast open until then.",
                                "Open browser again", "Cancel sign-in"))) {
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
        else Toast.makeText(this, "Droidcast isn’t waiting for this sign-in. Start it again.", Toast.LENGTH_LONG).show()
        finish()
    }
}
