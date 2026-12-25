package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.database.ContentObserver
import android.net.Uri
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.util.AtomicFile
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.ref.WeakReference

internal sealed interface SettingsFileStatus {
    data object Off : SettingsFileStatus
    data class UpToDate(val at: Long) : SettingsFileStatus
    /** Both sides changed the same keys. Nothing moves until the user picks a side. */
    data class Conflict(val changes: List<SettingChange>) : SettingsFileStatus
    /** The file was read, but none of it can be used. */
    data class Unusable(val message: String) : SettingsFileStatus
    /** The file could not be read or written. */
    data class Unavailable(val message: String) : SettingsFileStatus
}
/** Asked before the first use of a file that already has content. [error] means only replacing it is possible. */
internal data class SettingsFileQuestion(val name: String, val changes: List<SettingChange>, val issues: List<FileIssue>, val error: String?)
internal data class EarlierSettings(val at: Long, val reason: String, val values: MirroredSettings) {
    companion object {
        const val LIMIT = 20
        const val APP_CHANGE = "Before a change in Droidcast"
        const val APP_CHANGE_GROUP_MS = 10 * 60_000L
        /** Newest first. A run of small changes in the app is one step back, not many. */
        fun add(history: List<EarlierSettings>, next: EarlierSettings): List<EarlierSettings> {
            val latest = history.firstOrNull()
            if (latest?.values == next.values || (next.reason == APP_CHANGE && latest?.reason == APP_CHANGE && next.at - latest.at in 0 until APP_CHANGE_GROUP_MS)) return history
            return (listOf(next) + history).take(LIMIT)
        }
    }
}
private class SettingsFileUnavailable(message: String) : Exception(message)

/**
 * Keeps a document the user chose and the mirrored settings in step. The app's own preferences stay the store.
 * One instance serves the palette and Settings. All document and private file access runs off the main thread.
 */
internal class SettingsFile(private val context: Context, private val directory: File = File(context.filesDir, "settings-file"), timeoutMillis: Long = 10_000) {
    companion object {
        private const val DOCUMENT_ACCESS = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        private val keys = setOf("pins", "aliases", "shortcuts", EmojiStore.FAVORITES_KEY, EmojiStore.GRID_KEY)
        @android.annotation.SuppressLint("StaticFieldLeak") // Holds only the application context.
        private var instance: SettingsFile? = null
        fun get(context: Context) = instance ?: SettingsFile(context.applicationContext).also { instance = it }
    }
    /** [base] is what the app and the file last agreed on. [writing] is text whose arrival in the file is not confirmed yet, and [sent] the settings it holds. */
    private data class Saved(val uri: String? = null, val name: String = "", val base: MirroredSettings = emptyMap(),
                             val writing: String? = null, val sent: MirroredSettings? = null, val candidate: String? = null, val announced: String? = null)

    /** True once the first operation is over. Until then [status] says nothing about the file. */
    var loaded by mutableStateOf(false); private set
    var status by mutableStateOf<SettingsFileStatus>(SettingsFileStatus.Off); private set
    var question by mutableStateOf<SettingsFileQuestion?>(null); private set
    var pickError by mutableStateOf<String?>(null); private set
    var issues by mutableStateOf<List<FileIssue>>(emptyList()); private set
    var history by mutableStateOf<List<EarlierSettings>>(emptyList()); private set
    var name by mutableStateOf(""); private set
    var busy by mutableStateOf(false); private set
    /** The Settings page shows problems itself, so they are not announced as well. */
    var pageVisible = false
        set(value) {
            field = value
            // The page says the same, and the message would cover its buttons.
            if (value) visible.get()?.run { if (message != null && message == announcement) message = null }
        }
    private var announcement: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private val prefs = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val resolver = context.contentResolver
    private val documents = DocumentProviderQueries(resolver, timeoutMillis)
    private val stateFile = AtomicFile(File(directory, "state.json"))
    private val historyFile = AtomicFile(File(directory, "history.json"))
    private var saved = Saved()
    private var restored = false
    private var names = CommandNames()
    private var visible = WeakReference<PaletteStore>(null)
    private var pending: Job? = null
    private var fetched = ByteArray(0)
    /** What the file in use held when it was called unusable, and what a newly picked one held when the user was asked. Replacing either checks that this is still so. */
    private var seen = ByteArray(0)
    private var asked = ByteArray(0)
    private var askedSettings: MirroredSettings = emptyMap()

    private val changed = SharedPreferences.OnSharedPreferenceChangeListener { _, key -> if (key == null || key in keys) schedule(300) }
    private val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = schedule(500)
    }
    private var observed: String? = null

    // Entry points, all on the main thread.

    fun resumed(store: PaletteStore) {
        meet(store)
        if (loaded && saved.uri == null && saved.candidate == null) return
        perform {
            if (saved.candidate != null && question == null) examine()
            // A file that is on stays in step while the question about another one is open.
            if (saved.uri != null) { observe(); syncAndAnnounce() }
        }
    }
    fun picked(store: PaletteStore, uri: Uri?) {
        if (uri == null) return
        meet(store)
        // Older installs keep emoji favorites elsewhere and default pins nowhere. Store both where the mirror reads.
        val emoji = store.emoji.portableSettings()
        PalettePreferences.write(prefs, mapOf("pins" to store.pins, EmojiStore.FAVORITES_KEY to JSONArray(emoji.favorites).toString(), EmojiStore.GRID_KEY to (emoji.gridColumns ?: 0)))
        perform {
            dropCandidate()
            pickError = null
            try { withContext(Dispatchers.IO) { resolver.takePersistableUriPermission(uri, DOCUMENT_ACCESS) } }
            catch (_: SecurityException) {
                pickError = "Droidcast needs lasting access to read and change this file, and the app that stores it did not allow that. Choose a file somewhere else."
                return@perform
            }
            save(saved.copy(candidate = uri.toString()))
            examine()
        }
    }
    fun useFile() = answer(replace = false)
    fun replaceCandidate() = answer(replace = true)
    fun cancelQuestion() = perform { dropCandidate() }
    fun checkNow() = perform { pickError = null; sync() }
    fun resolve(side: SettingsSide) { val shown = (status as? SettingsFileStatus.Conflict)?.changes ?: return; perform { pickError = null; sync(side, shown) } }
    /** For a file whose contents can't be used. */
    fun replaceUnusable() = perform { if (stillHolds(seen, uri(), name)) { rememberAppChange(readApp().first); replace() } else sync() }
    fun turnOff() = perform {
        if (pending?.isActive == true) { pending?.cancel(); runCatching { sync() }.onFailure { if (it is CancellationException) throw it } }
        dropCandidate(); pickError = null
        val uri = saved.uri
        save(Saved()); observe()
        status = SettingsFileStatus.Off; issues = emptyList(); name = ""
        uri?.let { release(it) }
    }
    fun restore(entry: EarlierSettings) = perform {
        var refused = emptyMap<SettingsPath, String>()
        while (!publish("Before restoring earlier settings") { app, links ->
            SettingsFilePlan.settle(app, app.with(entry.values), names, links).let { (settings, taken) -> refused = taken; settings }
        }) delay(50)
        visible.get()?.message = if (refused.isEmpty()) "Earlier settings restored" else "Earlier settings restored, except: ${refused.values.first()}"
        if (saved.uri != null) sync()
    }
    /** Fails with a message for the user when the current settings can't be read. */
    suspend fun changesTo(entry: EarlierSettings): Result<List<SettingChange>> =
        try { Result.success(readApp().let { (app, _) -> SettingsFileSchema.changes(app.mirrored(), entry.values) }) } catch (e: SettingsFileUnavailable) { Result.failure(e) }

    private fun meet(store: PaletteStore) {
        visible = WeakReference(store)
        val commands = store.settingsFileCommands()
        names = CommandNames(commands.associate { it.id to it.title }, commands.associate { it.id to it.alias })
    }
    private fun schedule(delayMillis: Long) {
        if (saved.uri == null) return
        pending?.cancel()
        pending = scope.launch { delay(delayMillis); perform { syncAndAnnounce() } }
    }

    /** Runs one operation at a time and turns a failure into the status the page explains. */
    private fun perform(operation: suspend () -> Unit): Job = scope.launch {
        mutex.withLock {
            busy = true
            try { load(); operation() }
            catch (e: CancellationException) { throw e }
            catch (e: SettingsFileError) { issues = emptyList(); seen = fetched; status = SettingsFileStatus.Unusable(e.message!!) }
            catch (e: SettingsFileUnavailable) { status = SettingsFileStatus.Unavailable(e.message!!) }
            catch (_: java.io.IOException) { status = SettingsFileStatus.Unavailable("Droidcast could not save its own record of the file. Check available storage, then try again.") }
            finally { loaded = true; busy = false }
        }
    }
    private suspend fun syncAndAnnounce() {
        var applied = false
        var problem: String? = null
        try {
            applied = sync()
            problem = if (status is SettingsFileStatus.Conflict) "Settings changed both here and in the file. Choose which to keep in Settings, Settings file."
                else issues.firstOrNull()?.let { "$it" + if (issues.size > 1) " (+${issues.size - 1} more)" else "" }
        } catch (e: SettingsFileError) { problem = e.message; throw e }
        catch (e: SettingsFileUnavailable) { problem = e.message; throw e }
        finally {
            if (saved.uri != null) {
                if (!pageVisible) {
                    if (problem != null && problem != saved.announced) announce("$name: $problem")
                    else if (applied) announce("Settings updated from $name")
                }
                if (problem != saved.announced) save(saved.copy(announced = problem))
            }
        }
    }

    private fun announce(text: String) { announcement = text; visible.get()?.message = text }

    // Choosing a file

    private suspend fun examine() {
        val uri = Uri.parse(saved.candidate ?: return)
        val called: String
        try {
            called = displayName(uri)
            if (!writable(uri)) throw SettingsFileUnavailable("$called is read-only, so Droidcast can't keep settings in it. Choose another file.")
            val (app, links) = readApp()
            question = try {
                val text = read(uri, called)
                if (text.isBlank()) null else {
                    val plan = plan(app.mirrored(), app, text, links)
                    SettingsFileQuestion(called, SettingsFileSchema.changes(app.mirrored(), plan.settings.mirrored()), plan.issues, null)
                }
            } catch (e: SettingsFileError) { SettingsFileQuestion(called, emptyList(), emptyList(), e.message) }
            asked = fetched; askedSettings = app.mirrored()
        } catch (e: SettingsFileUnavailable) { dropCandidate(); pickError = e.message; return }
        // From here the file is on, so a problem writing it belongs to its status.
        if (question == null) adopt(uri, called, replace = true)
    }
    private fun answer(replace: Boolean) = perform {
        val uri = Uri.parse(saved.candidate ?: return@perform)
        val called = question?.name ?: return@perform
        val same = try { stillHolds(asked, uri, called) && readApp().first.mirrored() == askedSettings } catch (e: SettingsFileUnavailable) { dropCandidate(); pickError = e.message; return@perform }
        // The preview must describe what is about to happen.
        if (same) adopt(uri, called, replace) else examine()
    }
    private suspend fun adopt(uri: Uri, called: String, replace: Boolean) {
        val former = saved.uri
        val app = readApp().first.mirrored()
        // If replacing fails, the file still has its old settings. As the base they lose to the app's at the next check.
        val base = if (!replace) app else withContext(Dispatchers.Default) {
            try { SettingsFileSchema.read(SettingsFileFormat.parse(SettingsFileFormat.decode(fetched)), app, names.titles.keys).values }
            catch (_: SettingsFileError) { app }
        }
        save(Saved(uri.toString(), called, base))
        name = called; question = null; issues = emptyList()
        observe()
        if (former != null && former != uri.toString()) release(former)
        if (replace) replace() else sync(SettingsSide.FILE)
    }
    private suspend fun dropCandidate() {
        val candidate = saved.candidate
        question = null
        if (candidate == null) return
        save(saved.copy(candidate = null))
        if (candidate != saved.uri) release(candidate)
    }
    /** A recent document may point at the same file and still need to read it. */
    private suspend fun release(uri: String) {
        val kept = RecentDocumentGrants.takeOver(prefs, uri)
        withContext(Dispatchers.IO) { runCatching { resolver.releasePersistableUriPermission(Uri.parse(uri), if (kept) Intent.FLAG_GRANT_WRITE_URI_PERMISSION else DOCUMENT_ACCESS) } }
    }
    private fun observe() {
        if (observed != null && observed == saved.uri) return
        prefs.unregisterOnSharedPreferenceChangeListener(changed)
        resolver.unregisterContentObserver(observer)
        observed = null
        val uri = saved.uri ?: return
        prefs.registerOnSharedPreferenceChangeListener(changed)
        // Without the provider or its grant this throws. The next resume tries again.
        runCatching { resolver.registerContentObserver(Uri.parse(uri), false, observer) }.onSuccess { observed = uri }
    }

    // Keeping both sides in step

    /** Returns whether the file changed the app's settings. */
    private suspend fun sync(prefer: SettingsSide? = null, shown: List<SettingChange>? = null): Boolean {
        val uri = saved.uri?.let(Uri::parse) ?: return false
        repeat(5) {
            val stored = stored()
            val (app, links) = readApp()
            val text = read(uri)
            // A write that stopped partway leaves the start of its text. Carry on from the full text.
            val interrupted = saved.writing?.takeIf { it != text && it.startsWith(text) }
            val plan = plan(saved.base, app, interrupted ?: text, links, prefer, saved.sent)
            issues = plan.issues
            if (plan.conflicts.isNotEmpty() && (prefer == null || (shown != null && plan.conflicts != shown))) {
                status = SettingsFileStatus.Conflict(plan.conflicts)
                return false
            }
            rememberAppChange(app)
            val updates = plan.settings != app
            if (updates) { if (!publish("Before changes from the file", stored) { _, _ -> plan.settings }) return@repeat }
            else {
                // The file must not get ahead of settings that are still on their way to storage.
                if (!withContext(Dispatchers.IO) { prefs.edit().commit() }) throw SettingsFileUnavailable("Droidcast could not save its settings. Check available storage, then try again.")
                if (stored() != stored) return@repeat
            }
            // The app has the file's changes now. If the write below fails, a later change in the app must win over what the file still holds.
            if (plan.held != saved.base) save(saved.copy(base = plan.held))
            val next = plan.text ?: interrupted
            if (next != null) {
                if (read(uri) != text) return@repeat
                write(uri, next, plan.settings.mirrored())
            }
            val base = plan.settings.mirrored()
            val called = displayName(uri)
            if (base != saved.base || saved.writing != null || called != saved.name) save(saved.copy(base = base, writing = null, sent = null, name = called))
            name = called
            status = SettingsFileStatus.UpToDate(System.currentTimeMillis())
            return updates
        }
        throw SettingsFileUnavailable("$name keeps changing, so Droidcast stopped for now. Try again in a moment.")
    }
    private suspend fun replace() {
        val uri = uri(); val values = readApp().first.mirrored()
        write(uri, withContext(Dispatchers.Default) { SettingsFileSchema.write(values) }, values)
        save(saved.copy(base = values, writing = null, sent = null))
        issues = emptyList(); status = SettingsFileStatus.UpToDate(System.currentTimeMillis())
    }
    private suspend fun plan(base: MirroredSettings, app: AppSettings, text: String, links: Map<String, String>, prefer: SettingsSide? = null, sent: MirroredSettings? = null) =
        withContext(Dispatchers.Default) {
            SettingsFilePlan.make(base, app, SettingsFileSchema.read(SettingsFileFormat.parse(text), base, names.titles.keys), names, links, prefer, sent)
        }

    /** The raw stored values, read without leaving the main thread so nothing can change in between. */
    private fun stored(): Map<String, Any?> = prefs.all.let { all -> (keys + "links").associateWith { all[it] } }
    private suspend fun readApp(): Pair<AppSettings, Map<String, String>> {
        val stored = stored()
        return withContext(Dispatchers.Default) {
            val (shortcuts, error) = ShortcutCodec.load(stored["shortcuts"] as String?)
            if (error != null) throw SettingsFileUnavailable(error)
            fun array(key: String) = JSONArray(stored[key] as String? ?: "[]")
            val favorites = array(EmojiStore.FAVORITES_KEY).let { a -> (0 until a.length()).map(a::getString) }
            val links = runCatching { array("links").let { a -> (0 until a.length()).map(a::getJSONObject).associate { it.getString("id") to it.optString("alias") } } }.getOrDefault(emptyMap())
            AppSettings(shortcuts.bindings, (stored["pins"] as Set<*>?).orEmpty().map { it as String }.toSet(), PalettePreferences.decodeAliases(stored["aliases"] as String?),
                favorites, (stored[EmojiStore.GRID_KEY] as Int?)?.takeIf { it in 1..10 }) to links
        }
    }
    /** Saves through the same guarded path as a backup restore. False means the settings changed meanwhile. */
    private suspend fun publish(reason: String, expected: Map<String, Any?>? = null, change: (AppSettings, Map<String, String>) -> AppSettings): Boolean {
        val before = expected ?: stored()
        val (app, links) = readApp()
        val next = change(app, links)
        val values = buildMap<String, Any> {
            if (next.pins != app.pins) put("pins", next.pins)
            if (next.aliases != app.aliases) put("aliases", JSONObject(next.aliases).toString())
            if (next.shortcuts != app.shortcuts) put("shortcuts", ShortcutCodec.encode(ShortcutConfiguration(next.shortcuts)).toString())
            if (next.emojiFavorites != app.emojiFavorites) put(EmojiStore.FAVORITES_KEY, JSONArray(next.emojiFavorites).toString())
            if (next.emojiColumns != app.emojiColumns) put(EmojiStore.GRID_KEY, next.emojiColumns ?: 0)
        }
        if (values.isEmpty()) return true
        if (stored() != before) return false
        remember(reason, app.mirrored())
        while (PalettePreferences.restoring) delay(50)
        if (stored() != before) return false
        if (!PalettePreferences.restore(prefs, values)) throw SettingsFileUnavailable("Droidcast could not save the new settings. Check available storage, then try again.")
        return true
    }

    // The document

    private fun uri() = Uri.parse(saved.uri ?: throw SettingsFileUnavailable("No settings file is chosen."))
    private suspend fun displayName(uri: Uri) = runCatching { documents.displayName(uri) }.onFailure { if (it is CancellationException) throw it }.getOrNull()
        ?: name.ifEmpty { "Your settings file" }
    private suspend fun stillHolds(contents: ByteArray, uri: Uri, called: String): Boolean { fetch(uri, called); return fetched.contentEquals(contents) }
    /** Providers that are not document providers have no flags to ask about. */
    private suspend fun writable(uri: Uri): Boolean {
        if (!DocumentsContract.isDocumentUri(context, uri)) return true
        val flags = open("this file") { signal ->
            resolver.query(uri, arrayOf(Document.COLUMN_FLAGS), null, null, null, signal)?.use { if (it.moveToFirst()) it.getInt(0) else null }
        }
        return flags == null || flags and Document.FLAG_SUPPORTS_WRITE != 0
    }
    private suspend fun read(uri: Uri, called: String = name): String { fetch(uri, called); return SettingsFileFormat.decode(fetched) }
    private suspend fun fetch(uri: Uri, called: String) { fetched = open(called) { signal ->
        val output = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16 * 1024)
        resolver.openAssetFileDescriptor(uri, "r", signal)!!.createInputStream().use { input ->
            while (output.size() <= SettingsFileFormat.MAX_BYTES) {
                val count = input.read(buffer)
                if (count < 0) break
                output.write(buffer, 0, count)
            }
        }
        output.toByteArray()
    } }
    /** Writes in place, because a document can't be swapped atomically, then reads it back to be sure. */
    private suspend fun write(uri: Uri, text: String, settings: MirroredSettings) {
        val bytes = text.toByteArray()
        if (bytes.size > SettingsFileFormat.MAX_BYTES) throw SettingsFileUnavailable("Your settings are too large for one settings file.")
        save(saved.copy(writing = text, sent = settings))
        open(name) { signal -> resolver.openAssetFileDescriptor(uri, "wt", signal)!!.createOutputStream().use {
            // Opening can outlast the time limit. By then newer settings may be in the file, and this text would undo them.
            signal.throwIfCanceled()
            it.write(bytes)
        } }
        if (read(uri) != text) throw SettingsFileUnavailable("Droidcast wrote to $name, but the app that stores it does not show the change yet. Try again in a moment.")
    }
    private suspend fun <T> open(called: String, operation: (CancellationSignal) -> T): T = try { documents.query(operation) }
        catch (e: CancellationException) { throw e }
        catch (_: DocumentProviderTimeout) { throw SettingsFileUnavailable("The app that stores $called did not answer in time. Try again.") }
        catch (e: Exception) {
            throw SettingsFileUnavailable(if (e is SecurityException || e is java.io.FileNotFoundException)
                "Droidcast can't open $called. It may have been renamed, moved or deleted, or its access was removed. Choose it again or create a new file."
                else "The app that stores $called could not read or save it. Try again, or choose another file.")
        }

    // Private storage

    private suspend fun load() {
        if (restored) return
        withContext(Dispatchers.IO) {
            fun read(file: AtomicFile) = runCatching { file.readFully().toString(Charsets.UTF_8) }.getOrNull()
            fun values(text: String) = SettingsFileSchema.read(SettingsFileFormat.parse(text), AppSettings().mirrored(), emptySet()).values
            val state = runCatching {
                JSONObject(read(stateFile) ?: "{}").let { json ->
                    fun text(key: String) = json.optString(key).ifEmpty { null }
                    Saved(text("uri"), json.optString("name"), text("base")?.let(::values) ?: emptyMap(), text("writing"), text("sent")?.let(::values), text("candidate"), text("announced"))
                }
            }.getOrDefault(Saved())
            val earlier = runCatching {
                JSONArray(read(historyFile) ?: "[]").let { rows -> (0 until rows.length()).map(rows::getJSONObject).map { EarlierSettings(it.getLong("at"), it.getString("reason"), values(it.getString("settings"))) } }
            }.getOrDefault(emptyList())
            state to earlier
        }.let { (state, earlier) -> saved = state; history = earlier; name = state.name }
        if (saved.uri != null) observe()
        restored = true
    }
    private suspend fun save(next: Saved) {
        store(stateFile, JSONObject().put("uri", next.uri).put("name", next.name).put("writing", next.writing).put("candidate", next.candidate)
            .put("announced", next.announced).put("sent", next.sent?.let { SettingsFileSchema.write(it) }).put("base", next.uri?.let { SettingsFileSchema.write(next.base) }))
        saved = next
    }
    private suspend fun rememberAppChange(app: AppSettings) { if (app.mirrored() != saved.base) remember(EarlierSettings.APP_CHANGE, saved.base) }
    private suspend fun remember(reason: String, values: MirroredSettings) {
        val next = EarlierSettings.add(history, EarlierSettings(System.currentTimeMillis(), reason, values))
        if (next === history) return
        store(historyFile, JSONArray().also { rows -> next.forEach { rows.put(JSONObject().put("at", it.at).put("reason", it.reason).put("settings", SettingsFileSchema.write(it.values))) } })
        history = next
    }
    private suspend fun store(file: AtomicFile, json: Any) = withContext(Dispatchers.IO) {
        if (!directory.isDirectory && !directory.mkdirs()) throw java.io.IOException("No private folder")
        val stream = file.startWrite()
        try { stream.write(json.toString().toByteArray()); file.finishWrite(stream) } catch (e: java.io.IOException) { file.failWrite(stream); throw e }
    }
}
