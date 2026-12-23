package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.net.Uri
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import java.io.Closeable
import java.net.InetAddress
import java.net.URLDecoder
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import javax.net.ssl.*
import kotlin.concurrent.thread

/**
 * A PKCE provider that lives inside this test: it captures the browser page instead of opening it, answers
 * token requests over real TLS on localhost, and trusts only its own throwaway certificate while open.
 */
internal class OAuthFixtureProvider : Closeable {
    val opened = CopyOnWriteArrayList<Uri>()
    val grants = CopyOnWriteArrayList<String>()
    private val issued = mutableMapOf<String, String>() // One-time code to its S256 challenge.
    private var refresh: String? = null
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val browser = object : Instrumentation.ActivityMonitor() {
        override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
            if (intent.action != Intent.ACTION_VIEW || intent.data?.host != "auth.fixture.invalid") return null
            opened += intent.data!!
            return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
        }
    }
    private val factory = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
    private val server: SSLServerSocket

    init {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_SIGN).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build())
        }.generateKeyPair()
        val certificate = store.getCertificate(ALIAS)
        val own = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(type: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = ALIAS
            override fun chooseEngineServerAlias(type: String?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?) = ALIAS
            override fun getServerAliases(type: String?, issuers: Array<out java.security.Principal>?) = arrayOf(ALIAS)
            override fun getCertificateChain(alias: String?) = arrayOf(certificate as java.security.cert.X509Certificate)
            override fun getPrivateKey(alias: String?) = store.getKey(ALIAS, null) as java.security.PrivateKey
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = null
            override fun getClientAliases(type: String?, issuers: Array<out java.security.Principal>?) = null
        }
        server = SSLContext.getInstance("TLS").apply { init(arrayOf(own), null, null) }.serverSocketFactory
            .createServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("fixture", certificate) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { host, _ -> host == "localhost" }
        instrumentation.addMonitor(browser)
        thread(name = "oauth-fixture", isDaemon = true) { while (!server.isClosed) runCatching { server.accept().use(::answer) } }
    }
    val authorizeUrl = "https://auth.fixture.invalid/authorize"
    val tokenUrl = "https://localhost:${server.localPort}/token"

    /** What the provider's page does after the person approves: it issues a code bound to the challenge. */
    fun approve(page: Uri): String {
        check(page.getQueryParameter("response_type") == "code" && page.getQueryParameter("code_challenge_method") == "S256")
        val code = UUID.randomUUID().toString()
        synchronized(this) { issued[code] = page.getQueryParameter("code_challenge")!! }
        return "raycast://oauth?code=$code&state=${Uri.encode(page.getQueryParameter("state"))}"
    }
    /** Follows a redirect from outside the app, as a browser does. */
    fun follow(redirect: String) {
        instrumentation.uiAutomation.executeShellCommand("am start -W -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d $redirect")
            .let { android.os.ParcelFileDescriptor.AutoCloseInputStream(it).use { stream -> stream.readBytes() } }
    }

    private fun answer(socket: java.net.Socket) {
        socket.soTimeout = 5000
        val input = socket.getInputStream().bufferedReader()
        var length = 0
        while (true) { val line = input.readLine() ?: return; if (line.isEmpty()) break; if (line.startsWith("content-length:", true)) length = line.substringAfter(':').trim().toInt() }
        val body = CharArray(length).also { var read = 0; while (read < length) read += input.read(it, read, length - read).also { n -> check(n > 0) } }.concatToString()
        val form = body.split('&').associate { URLDecoder.decode(it.substringBefore('='), "UTF-8") to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
        val reply = token(form)
        val bytes = (reply ?: JSONObject().put("error", "invalid_grant")).toString().toByteArray()
        socket.getOutputStream().apply { write("HTTP/1.1 ${if (reply == null) "400 Bad Request" else "200 OK"}\r\nContent-Type: application/json\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray()); write(bytes); flush() }
    }
    private fun token(form: Map<String, String>): JSONObject? = synchronized(this) {
        grants += form["grant_type"].orEmpty()
        val valid = when (form["grant_type"]) {
            "authorization_code" -> issued.remove(form["code"]).let { challenge -> challenge != null && challenge == Base64.encodeToString(
                MessageDigest.getInstance("SHA-256").digest(form["code_verifier"].orEmpty().toByteArray()), Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP) }
            "refresh_token" -> refresh != null && form["refresh_token"] == refresh
            else -> false
        }
        if (!valid) return null
        refresh = "fixture-refresh-${UUID.randomUUID()}"
        // The first token is already inside the runtime's expiry margin; a refreshed one is not.
        JSONObject().put("access_token", "fixture-access-${grants.size}").put("refresh_token", refresh).put("expires_in", if (grants.size == 1) 1 else 3600).put("scope", "read")
    }

    override fun close() {
        instrumentation.removeMonitor(browser); server.close()
        HttpsURLConnection.setDefaultSSLSocketFactory(factory); HttpsURLConnection.setDefaultHostnameVerifier(verifier)
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(ALIAS)
    }
    private companion object { const val ALIAS = "oauth-fixture-provider" }
}
