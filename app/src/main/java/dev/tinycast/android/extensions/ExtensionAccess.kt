package dev.tinycast.android.extensions

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/** What an installed extension was given: sign-ins, the app list, the AI provider it may use, and its commands' launcher subtitles and form drafts. */
internal class ExtensionAccess(private val context: Context) {
    data class Grants(val signedIn: Boolean = false, val apps: Boolean = false, val subtitles: Map<String, String> = emptyMap(), val ai: String? = null,
                      /** What each unsent form says, by command. */ val drafts: Map<String, String> = emptyMap())
    private var grants by mutableStateOf<Map<String, Grants>>(emptyMap())
    operator fun get(extensionId: String): Grants = grants[extensionId] ?: Grants()
    private fun prefs(id: String) = context.getSharedPreferences("extension-$id", Context.MODE_PRIVATE)
    private fun read(id: String) = Grants(ExtensionTokens(context, id).signedIn(), prefs(id).getBoolean("apps-allowed", false),
        JSONObject(prefs(id).getString("subtitles", "{}")!!).let { saved -> saved.keys().asSequence().associateWith { saved.getString(it) } }, prefs(id).getString("ai-allowed", null),
        prefs(id).all.keys.filter { it.startsWith(DRAFT_KEY) }.mapNotNull { key -> savedForm(prefs(id).getString(key, null))?.let { key.removePrefix(DRAFT_KEY) to it.optString("summary") } }.toMap())

    suspend fun load(extensionIds: List<String>) { grants = withContext(Dispatchers.IO) { extensionIds.associateWith(::read) } }
    fun refresh(extensionId: String) { grants = grants + (extensionId to read(extensionId)) }
    /** Reading sign-ins waits for a save that is under way, so a running command does it off the main thread. */
    suspend fun refreshSignIn(extensionId: String) {
        val signedIn = withContext(Dispatchers.IO) { ExtensionTokens(context, extensionId).signedIn() }
        change(extensionId) { it.copy(signedIn = signedIn) }
    }
    private fun change(extensionId: String, next: (Grants) -> Grants) { grants = grants + (extensionId to next(this[extensionId])) }

    fun allowApps(extensionId: String) { prefs(extensionId).edit().putBoolean("apps-allowed", true).apply(); change(extensionId) { it.copy(apps = true) } }
    /** Remembers which provider this extension may send text to, or with null that it must ask. */
    fun setAi(extensionId: String, provider: String?) { prefs(extensionId).edit().putString("ai-allowed", provider).apply(); change(extensionId) { it.copy(ai = provider) } }
    fun setSubtitle(extensionId: String, command: String, subtitle: String?) {
        val next = this[extensionId].subtitles.let { if (subtitle == null) it - command else it + (command to subtitle) }
        prefs(extensionId).edit().putString("subtitles", JSONObject(next).toString()).apply(); change(extensionId) { it.copy(subtitles = next) }
    }
    fun draftValues(extensionId: String, command: String): JSONObject? = savedForm(prefs(extensionId).getString(DRAFT_KEY + command, null))
        ?.optJSONObject("values")?.let { withoutLostFiles(it, File(context.filesDir, "extension-data/$extensionId")) }
    /** Keeps [draft], or with null forgets it. */
    fun setDraft(extensionId: String, command: String, draft: String?) {
        prefs(extensionId).edit().putString(DRAFT_KEY + command, draft).apply()
        val summary = savedForm(draft)?.optString("summary")
        change(extensionId) { it.copy(drafts = if (summary == null) it.drafts - command else it.drafts + (command to summary)) }
    }
    /** Signs out of every provider and forgets the app-list choice. The extension must ask again. */
    suspend fun reset(extensionId: String) {
        withContext(Dispatchers.IO) { prefs(extensionId).edit().remove("apps-allowed").apply(); ExtensionTokens(context, extensionId).clear() }
        refresh(extensionId)
    }
}
