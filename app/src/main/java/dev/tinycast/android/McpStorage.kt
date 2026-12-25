package dev.tinycast.android

import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Per-server MCP secrets, encrypted under an Android Keystore AES-256-GCM key.
 * AAD binds the ciphertext to both the server ID and exact endpoint URL, so editing a server's
 * URL can never lend an existing credential to the new destination.
 */
internal class McpSecretStore(private val prefs: SharedPreferences) : McpSecrets {
    override fun write(serverId: String, url: String, secret: String) = try { encrypt(serverId, url, secret) } catch (failure: AiFailure) { throw failure } catch (_: Exception) {
        // A damaged Keystore entry can't read any saved credential, so a new one replaces it. Full storage is not that.
        clearAll()
        try { encrypt(serverId, url, secret) } catch (failure: AiFailure) { throw failure } catch (_: Exception) { throw AiFailure("This device couldn't store the server credential safely.") }
    }

    private fun encrypt(serverId: String, url: String, secret: String) {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply {
            init(Cipher.ENCRYPT_MODE, key())
            updateAAD(binding(serverId, url))
        }
        val encoded = "${encode(cipher.iv)}.${encode(cipher.doFinal(secret.toByteArray(Charsets.UTF_8)))}"
        if (!prefs.edit().putString(prefKey(serverId), encoded).commit())
            throw AiFailure("Couldn't save the server credential. Check available storage.")
    }

    override fun read(serverId: String, url: String): String? {
        val stored = prefs.getString(prefKey(serverId), null) ?: return null
        return try {
            val parts = stored.split('.')
            if (parts.size != 2) return null
            val iv = Base64.decode(parts[0], Base64.NO_WRAP)
            val data = Base64.decode(parts[1], Base64.NO_WRAP)
            val secret = keyStore().getKey(ALIAS, null) as SecretKey // A key that is gone is a failure too, not "nothing saved".
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv))
                updateAAD(binding(serverId, url))
                String(doFinal(data), Charsets.UTF_8)
            }
        } catch (_: Exception) {
            throw AiFailure("The saved MCP credential can't be read for this address. Enter it again in AI settings.")
        }
    }

    override fun remove(serverId: String) { prefs.edit().remove(prefKey(serverId)).commit() }

    fun has(serverId: String): Boolean = prefs.contains(prefKey(serverId))

    fun clearAll() {
        val edits = prefs.edit()
        prefs.all.keys.filter { it.startsWith(PREFIX) }.forEach(edits::remove)
        edits.commit()
        runCatching { keyStore().deleteEntry(ALIAS) }
    }

    private fun prefKey(id: String) = "$PREFIX$id"
    private fun binding(serverId: String, url: String) = "$serverId\n$url".toByteArray(Charsets.UTF_8)
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun key(): SecretKey = (keyStore().getKey(ALIAS, null) as? SecretKey)
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256).build())
            generateKey()
        }

    companion object {
        private const val PREFIX = "secret:"
        private const val ALIAS = "droidcast-mcp-key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

/**
 * Stores MCP enablement, round limit and server configs in its own private preferences ("mcp"),
 * never inside "palette", so backups can neither carry nor grant any MCP server or consent.
 */
internal class McpPrefs(private val prefs: SharedPreferences, val secrets: McpSecretStore = McpSecretStore(prefs)) {
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }

    var rounds: McpRounds
        get() = McpRounds.fromId(prefs.getString("rounds", null))
        set(value) { prefs.edit().putString("rounds", value.id).apply() }

    fun hasSecret(id: String, oauth: Boolean) = secrets.has(if (oauth) McpSessions.tokenKey(id) else id)

    fun loadServers(): List<McpServerConfig> {
        val raw = prefs.getString("servers", null) ?: return emptyList()
        val array = runCatching { JSONArray(raw) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { i ->
            val obj = array.optJSONObject(i) ?: return@mapNotNull null
            val id = obj.optString("id").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val name = obj.optString("name").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val slug = obj.optString("slug").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val url = obj.optString("url").takeIf(String::isNotBlank) ?: return@mapNotNull null
            val oauth = obj.optBoolean("oauth", false)
            McpServerConfig(
                id = id,
                name = name,
                slug = slug,
                url = url,
                localHttp = obj.optBoolean("localHttp", false),
                headerName = obj.optString("headerName", ""),
                hasSecret = hasSecret(id, oauth),
                enabled = obj.optBoolean("enabled", true),
                trust = McpTrust.fromId(obj.optString("trust", null)),
                oauth = oauth,
                clientId = obj.optString("clientId", "")
            )
        }
    }

    fun saveServers(servers: List<McpServerConfig>) {
        val array = JSONArray()
        servers.forEach { s ->
            array.put(JSONObject()
                .put("id", s.id).put("name", s.name).put("slug", s.slug).put("url", s.url)
                .put("localHttp", s.localHttp).put("headerName", s.headerName)
                .put("enabled", s.enabled).put("trust", s.trust.id)
                .put("oauth", s.oauth).put("clientId", s.clientId))
        }
        prefs.edit().putString("servers", array.toString()).commit()
    }
}
