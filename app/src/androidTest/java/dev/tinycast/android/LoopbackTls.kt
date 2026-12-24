package dev.tinycast.android

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.io.Closeable
import java.net.InetAddress
import java.security.KeyPairGenerator
import java.security.KeyStore
import javax.net.ssl.*

/** Real TLS on localhost. While open, HTTPS and WebSocket calls trust only this throwaway certificate. */
internal class LoopbackTls(private val alias: String) : Closeable {
    private val factory = HttpsURLConnection.getDefaultSSLSocketFactory()
    private val verifier = HttpsURLConnection.getDefaultHostnameVerifier()
    val server: SSLServerSocket

    init {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, "AndroidKeyStore").apply {
            initialize(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_SIGN).setDigests(KeyProperties.DIGEST_NONE, KeyProperties.DIGEST_SHA256).build())
        }.generateKeyPair()
        val certificate = store.getCertificate(alias)
        val own = object : X509ExtendedKeyManager() {
            override fun chooseServerAlias(type: String?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = alias
            override fun chooseEngineServerAlias(type: String?, issuers: Array<out java.security.Principal>?, engine: SSLEngine?) = alias
            override fun getServerAliases(type: String?, issuers: Array<out java.security.Principal>?) = arrayOf(alias)
            override fun getCertificateChain(name: String?) = arrayOf(certificate as java.security.cert.X509Certificate)
            override fun getPrivateKey(name: String?) = store.getKey(alias, null) as java.security.PrivateKey
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out java.security.Principal>?, socket: java.net.Socket?) = null
            override fun getClientAliases(type: String?, issuers: Array<out java.security.Principal>?) = null
        }
        server = SSLContext.getInstance("TLS").apply { init(arrayOf(own), null, null) }.serverSocketFactory
            .createServerSocket(0, 8, InetAddress.getByName("127.0.0.1")) as SSLServerSocket
        val trusted = KeyStore.getInstance(KeyStore.getDefaultType()).apply { load(null); setCertificateEntry("fixture", certificate) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(trusted) }
        HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory)
        HttpsURLConnection.setDefaultHostnameVerifier { host, _ -> host == "localhost" }
    }
    override fun close() {
        server.close()
        HttpsURLConnection.setDefaultSSLSocketFactory(factory); HttpsURLConnection.setDefaultHostnameVerifier(verifier)
        KeyStore.getInstance("AndroidKeyStore").apply { load(null) }.deleteEntry(alias)
    }
}
