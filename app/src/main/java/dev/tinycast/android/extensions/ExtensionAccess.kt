package dev.tinycast.android.extensions

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** What an installed extension was given: sign-ins, the app list, the AI provider it may use, and its commands' launcher subtitles. */
internal class ExtensionAccess(private val context: Context) {
    data class Grants(val signedIn: Boolean = false, val apps: Boolean = false, val subtitles: Map<String, String> = emptyMap(), val ai: String? = null)
    private var grants by mutableStateOf<Map<String, Grants>>(emptyMap())
    operator fun get(extensionId: String): Grants = grants[extensionId] ?: Grants()
    private fun prefs(id: String) = context.getSharedPreferences("extension-$id", Context.MODE_PRIVATE)
    private fun read(id: String) = Grants(ExtensionTokens(context, id).signedIn(), prefs(id).getBoolean("apps-allowed", false),
        JSONObject(prefs(id).getString("subtitles", "{}")!!).let { saved -> saved.keys().asSequence().associateWith { saved.getString(it) } }, prefs(id).getString("ai-allowed", null))

    suspend fun load(extensionIds: List<String>) { grants = withContext(Dispatchers.IO) { extensionIds.associateWith(::read) } }
    fun refresh(extensionId: String) { grants = grants + (extensionId to read(extensionId)) }

    fun allowApps(extensionId: String) { prefs(extensionId).edit().putBoolean("apps-allowed", true).apply(); refresh(extensionId) }
    /** Remembers which provider this extension may send text to, or with null that it must ask. */
    fun setAi(extensionId: String, provider: String?) { prefs(extensionId).edit().putString("ai-allowed", provider).apply(); refresh(extensionId) }
    fun setSubtitle(extensionId: String, command: String, subtitle: String?) {
        val next = this[extensionId].subtitles.let { if (subtitle == null) it - command else it + (command to subtitle) }
        prefs(extensionId).edit().putString("subtitles", JSONObject(next).toString()).apply(); refresh(extensionId)
    }
    /** Signs out of every provider and forgets the app-list choice. The extension must ask again. */
    suspend fun reset(extensionId: String) {
        withContext(Dispatchers.IO) { prefs(extensionId).edit().remove("apps-allowed").apply(); ExtensionTokens(context, extensionId).clear() }
        refresh(extensionId)
    }
}
