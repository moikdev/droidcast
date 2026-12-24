package dev.tinycast.android.extensions

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * One extension's OAuth tokens, encrypted with a Keystore key only it uses. The ciphertext is bound
 * to its extension and provider, lives in no-backup app storage, and is unreadable once the key is gone.
 */
internal class ExtensionTokens(context: Context, private val extensionId: String) {
    private val prefs = context.getSharedPreferences("extension-$extensionId", Context.MODE_PRIVATE)
    private val alias = "extension-oauth-$extensionId"
    private fun keystore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun stored() = JSONObject(prefs.getString(KEY, "{}")!!)
    private fun binding(provider: String) = "$extensionId\n$provider".toByteArray()

    fun get(provider: String): String? = synchronized(prefs) {
        val sealed = stored().optString(provider).ifEmpty { return null }
        try {
            val bytes = Base64.decode(sealed, Base64.NO_WRAP)
            val key = keystore().getKey(alias, null) as? SecretKey ?: throw GeneralSecurityException()
            val cipher = Cipher.getInstance(TRANSFORMATION).apply {
                init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, IV_BYTES)); updateAAD(binding(provider))
            }
            String(cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES), Charsets.UTF_8)
        } catch (_: GeneralSecurityException) { set(provider, null); null } // A lost key means signing in again.
        catch (_: IllegalArgumentException) { set(provider, null); null }
    }

    /** [allowed] is read under the lock, so a write that loses a race with [clear] stores nothing. */
    fun set(provider: String, tokens: String?, allowed: () -> Boolean = { true }): Unit = synchronized(prefs) {
        require(provider.isNotBlank() && provider.length <= 256) { "This sign-in has no valid provider name" }
        check(allowed()) { "This command session has ended" }
        val values = stored()
        if (tokens == null) values.remove(provider) else {
            require(tokens.length <= 64 * 1024 && (values.has(provider) || values.length() < 16)) { "These sign-in tokens exceed the Android limit" }
            val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, key()); updateAAD(binding(provider)) }
            values.put(provider, Base64.encodeToString(cipher.iv + cipher.doFinal(tokens.toByteArray()), Base64.NO_WRAP))
        }
        check(prefs.edit().putString(KEY, values.toString()).commit()) { "Could not save this sign-in" }
    }

    fun signedIn(): Boolean = synchronized(prefs) { stored().length() > 0 }

    fun clear(): Unit = synchronized(prefs) {
        prefs.edit().remove(KEY).commit()
        keystore().deleteEntry(alias)
    }

    private fun key(): SecretKey = keystore().getKey(alias, null) as? SecretKey
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }

    private companion object {
        const val KEY = "oauth"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
    }
}
