package dev.tinycast.android

import android.content.ContentValues
import android.content.Context
import android.content.SharedPreferences
import android.database.Cursor
import android.database.DatabaseUtils
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The provider key, encrypted by a key that never leaves the Android Keystore. The endpoint is
 * authenticated with it, so the stored key cannot be decrypted for any other address.
 */
internal class AiKeyStore(private val prefs: SharedPreferences) {
    fun encrypt(endpoint: AiEndpoint, key: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION).apply { init(Cipher.ENCRYPT_MODE, secret()); updateAAD(binding(endpoint)) }
        return "${encode(cipher.iv)}.${encode(cipher.doFinal(key.toByteArray()))}"
    }

    fun read(endpoint: AiEndpoint): String? {
        val stored = prefs.getString(PREFERENCE, null) ?: return null
        return try {
            val (iv, text) = stored.split('.').map { Base64.decode(it, Base64.NO_WRAP) }
            val secret = keyStore().getKey(ALIAS, null) as SecretKey
            Cipher.getInstance(TRANSFORMATION).run {
                init(Cipher.DECRYPT_MODE, secret, GCMParameterSpec(128, iv)); updateAAD(binding(endpoint))
                String(doFinal(text))
            }
        } catch (_: Exception) { throw AiFailure(R.string.ai_the_saved_api_key_cant_be_read_on_this) }
    }

    fun destroy() { runCatching { keyStore().deleteEntry(ALIAS) } }

    private fun binding(endpoint: AiEndpoint) = "${endpoint.format} ${endpoint.base}".toByteArray()
    private fun encode(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun keyStore() = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
    private fun secret(): SecretKey = keyStore().getKey(ALIAS, null) as? SecretKey
        ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).setKeySize(256).build())
            generateKey()
        }

    companion object {
        const val PREFERENCE = "key"
        private const val ALIAS = "droidcast-ai-key"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}

internal enum class AiMessageState { COMPLETE, REPLYING, STOPPED, FAILED }
/** One tool a reply called. What was sent to it and what it returned are never saved. */
internal data class AiSavedTool(val server: String, val tool: String, val state: String)
/** [files] holds the names of attached files. Their contents are never saved. */
internal data class AiSavedMessage(val user: Boolean, val text: String, val state: AiMessageState, val note: KeptText?, val files: List<String> = emptyList(), val tools: List<AiSavedTool> = emptyList(),
                                  val searches: List<AiSearchUse>? = null)
/** [title] is the one to show: the name the user gave it, else the one the model gave it, else its first message. */
internal data class AiSavedChat(val id: String, val title: String, val updated: Long, val pinned: Boolean = false, val search: Boolean = false)

/** What a chat was started with. Later changes to its preset, the custom instructions or AI settings don't reach it. */
internal data class AiChatSettings(val preset: String?, val instructions: String?, val address: String, val use: AiModelUse) {
    fun encode(): String = JSONObject().put("preset", preset).put("instructions", instructions).put("address", address).put("model", AiLibraryCodec.encode(use)).toString()
    companion object {
        fun decode(text: String): AiChatSettings? = runCatching { JSONObject(text).run {
            AiChatSettings(opt("preset") as? String, opt("instructions") as? String, getString("address"), AiLibraryCodec.use(getJSONObject("model")))
        } }.getOrNull()
    }
}

/** Saved chats, in app-private storage only. Every call belongs off the main thread. */
internal class AiChatStore(context: Context, name: String? = "ai-chats.db") : SQLiteOpenHelper(context, name, null, 5) {
    private val resources = context.resources
    // A write-ahead log would keep deleted text until its next checkpoint.
    init { setWriteAheadLoggingEnabled(false) }
    override fun onConfigure(db: SQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        // Overwrite deleted text instead of leaving it in free pages.
        db.rawQuery("PRAGMA secure_delete = ON", null).use { it.moveToFirst() }
        db.rawQuery("PRAGMA journal_mode = TRUNCATE", null).use { it.moveToFirst() }
    }
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE chat (id TEXT PRIMARY KEY, title TEXT NOT NULL, updated INTEGER NOT NULL, settings TEXT, pinned INTEGER NOT NULL DEFAULT 0, search INTEGER NOT NULL DEFAULT 0, named TEXT, renamed TEXT)")
        db.execSQL("CREATE TABLE message (chat TEXT NOT NULL REFERENCES chat(id) ON DELETE CASCADE, position INTEGER NOT NULL, " +
            "user INTEGER NOT NULL, text TEXT NOT NULL, state TEXT NOT NULL, note TEXT, files TEXT, tools TEXT, searches TEXT, PRIMARY KEY (chat, position))")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) { db.execSQL("ALTER TABLE chat ADD COLUMN settings TEXT"); db.execSQL("ALTER TABLE message ADD COLUMN files TEXT") }
        if (oldVersion < 3) db.execSQL("ALTER TABLE message ADD COLUMN tools TEXT")
        if (oldVersion < 4) {
            db.execSQL("ALTER TABLE chat ADD COLUMN pinned INTEGER NOT NULL DEFAULT 0"); db.execSQL("ALTER TABLE chat ADD COLUMN search INTEGER NOT NULL DEFAULT 0")
            db.execSQL("ALTER TABLE message ADD COLUMN searches TEXT")
        }
        if (oldVersion < 5) { db.execSQL("ALTER TABLE chat ADD COLUMN named TEXT"); db.execSQL("ALTER TABLE chat ADD COLUMN renamed TEXT") }
    }

    /** A reply still marked as running belongs to a process that ended. */
    fun repair() {
        writableDatabase.execSQL("UPDATE message SET state = ?, note = ? WHERE state = ?",
            arrayOf(AiMessageState.FAILED.name, KeptText(R.string.ai_the_reply_was_interrupted).encode(resources), AiMessageState.REPLYING.name))
    }

    /** Writes [messages] from [changed] on, and any earlier ones that a failed save left out. Only [setPinned] changes a pin, and only [name] and [rename] change a saved title. */
    fun put(chat: AiSavedChat, changed: Int, messages: List<AiSavedMessage>, settings: AiChatSettings? = null) = transaction { db ->
        val row = ContentValues().apply { put("id", chat.id); put("updated", chat.updated); put("settings", settings?.encode()); put("search", chat.search) }
        if (db.update("chat", row, "id = ?", arrayOf(chat.id)) == 0) {
            db.insertOrThrow("chat", null, row.apply { put("title", chat.title) })
            db.execSQL("DELETE FROM chat WHERE pinned = 0 AND id != ?1 AND id NOT IN (SELECT id FROM chat WHERE pinned = 0 ORDER BY id = ?1 DESC, updated DESC LIMIT $MAX_CHATS)", arrayOf(chat.id))
        }
        val stored = DatabaseUtils.queryNumEntries(db, "message", "chat = ?", arrayOf(chat.id)).toInt()
        val position = minOf(changed, stored)
        messages.drop(position).forEachIndexed { index, message ->
            db.replaceOrThrow("message", null, ContentValues().apply {
                put("chat", chat.id); put("position", position + index); put("user", message.user)
                put("text", message.text); put("state", message.state.name); put("note", message.note?.encode(resources))
                put("files", if (message.files.isEmpty()) null else JSONArray(message.files).toString())
                put("tools", if (message.tools.isEmpty()) null else JSONArray(message.tools.map { JSONArray(listOf(it.server, it.tool, it.state)) }).toString())
                put("searches", message.searches?.let(AiSearchUse::encode))
            })
        }
    }

    fun chats(query: String): List<AiSavedChat> {
        val words = "%${query.trim().take(200).replace(Regex("[\\\\%_]")) { "\\" + it.value }}%"
        return readableDatabase.rawQuery("SELECT $SUMMARY FROM chat WHERE $TITLE LIKE ?1 ESCAPE '\\' OR EXISTS " +
            "(SELECT 1 FROM message WHERE chat = chat.id AND text LIKE ?1 ESCAPE '\\') ORDER BY pinned DESC, updated DESC", arrayOf(words)).use {
            buildList { while (it.moveToNext()) add(summary(it)) }
        }
    }
    private fun summary(row: Cursor) = AiSavedChat(row.getString(0), row.getString(1), row.getLong(2), row.getInt(3) != 0, row.getInt(4) != 0)
    fun chat(id: String): AiSavedChat? = readableDatabase.rawQuery("SELECT $SUMMARY FROM chat WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) summary(it) else null }
    /** The chat that changed last, pinned or not. */
    fun recent(): AiSavedChat? = readableDatabase.rawQuery("SELECT $SUMMARY FROM chat ORDER BY updated DESC LIMIT 1", null).use { if (it.moveToFirst()) summary(it) else null }
    /** Whether neither the user nor the model has named this chat. */
    fun unnamed(id: String): Boolean = DatabaseUtils.queryNumEntries(readableDatabase, "chat", "id = ? AND $UNNAMED", arrayOf(id)) > 0
    /** Keeps the model's title. False when the chat has a name by now, or is gone. */
    fun name(id: String, title: String): Boolean = writableDatabase.update("chat", ContentValues().apply { put("named", title) }, "id = ? AND $UNNAMED", arrayOf(id)) > 0
    /** Keeps the user's title, or goes back to the automatic one for null. Returns the title to show, or null when the chat is gone. */
    fun rename(id: String, title: String?): String? {
        writableDatabase.update("chat", ContentValues().apply { put("renamed", title) }, "id = ?", arrayOf(id))
        return chat(id)?.title
    }
    fun setPinned(id: String, on: Boolean) = set(id, "pinned", on)
    fun setSearch(id: String, on: Boolean) = set(id, "search", on)
    private fun set(id: String, column: String, on: Boolean) { writableDatabase.update("chat", ContentValues().apply { put(column, on) }, "id = ?", arrayOf(id)) }

    fun messages(id: String): List<AiSavedMessage> =
        readableDatabase.rawQuery("SELECT user, text, state, note, files, tools, searches FROM message WHERE chat = ? ORDER BY position", arrayOf(id)).use {
            buildList { while (it.moveToNext()) add(AiSavedMessage(it.getInt(0) != 0, it.getString(1), AiMessageState.valueOf(it.getString(2)), it.getString(3)?.let { note -> KeptText.decode(note, resources) }, names(it.getString(4)), tools(it.getString(5)), it.getString(6)?.let(AiSearchUse::decode))) }
        }

    /** Like [tools] and the searches, names that can't be read are left out. They must not keep the chat from opening. */
    private fun names(text: String?): List<String> = try {
        if (text == null) emptyList() else JSONArray(text).run { List(length()) { getString(it) } }
    } catch (_: JSONException) { emptyList() }

    private fun tools(text: String?): List<AiSavedTool> = try {
        if (text == null) emptyList() else JSONArray(text).run { List(length()) { getJSONArray(it).run { AiSavedTool(getString(0), getString(1), getString(2)) } } }
    } catch (_: JSONException) { emptyList() }

    /** Null for a chat saved before chats kept their settings. */
    fun settings(id: String): AiChatSettings? = readableDatabase.rawQuery("SELECT settings FROM chat WHERE id = ?", arrayOf(id)).use {
        if (it.moveToFirst() && !it.isNull(0)) AiChatSettings.decode(it.getString(0)) else null
    }

    fun any(): Boolean = DatabaseUtils.queryNumEntries(readableDatabase, "chat") > 0

    fun delete(id: String) { writableDatabase.delete("chat", "id = ?", arrayOf(id)) }
    /** Pinned chats stay. */
    fun deleteAll() { writableDatabase.delete("chat", "pinned = 0", null) }

    /** How many chats [prune] would delete. */
    fun expired(cutoff: Long, open: String): Int = DatabaseUtils.queryNumEntries(readableDatabase, "chat", expiredBefore(cutoff), arrayOf(open)).toInt()
    /** Deletes the chats whose last message is from before [cutoff], except pinned ones and the [open] one. */
    fun prune(cutoff: Long, open: String) { writableDatabase.delete("chat", expiredBefore(cutoff), arrayOf(open)) }
    private fun expiredBefore(cutoff: Long) = "pinned = 0 AND updated < $cutoff AND id != ?"

    private fun transaction(work: (SQLiteDatabase) -> Unit) = writableDatabase.run {
        beginTransaction()
        try { work(this); setTransactionSuccessful() } finally { endTransaction() }
    }

    companion object { const val MAX_CHATS = 500; private const val TITLE = "COALESCE(renamed, named, title)"
        private const val UNNAMED = "named IS NULL AND renamed IS NULL"; private const val SUMMARY = "id, $TITLE, updated, pinned, search" }
}
