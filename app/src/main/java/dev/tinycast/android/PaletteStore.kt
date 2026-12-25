package dev.tinycast.android

import android.app.Application
import android.content.Intent
import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import dev.tinycast.android.extensions.*

data class SavedItem(val id: String, val title: String, val body: String, val alias: String = "")

internal data class EditorIdentity(val kind: String, val item: String?, val epoch: Int)
internal open class PaletteEditorDraft(val identity: EditorIdentity, val item: SavedItem?, val initialAlias: String) {
    val quicklink = if (identity.kind == "link") QuicklinkDraft(item?.body.orEmpty()) else null
    open var title by mutableStateOf(item?.title.orEmpty())
    open var body by mutableStateOf(quicklink?.link ?: item?.body.orEmpty())
    var alias by mutableStateOf(initialAlias)
}

class PaletteStore(application: Application) : AndroidViewModel(application) {
    internal val updates = dev.tinycast.android.updates.Updates.get(application)
    internal val ai = Ai.get(application)
    val extensions = ExtensionCatalog(application)
    val folderSearch = FolderSearch(application, viewModelScope)
    val emoji = EmojiStore(application, viewModelScope)
    internal val rates = ExchangeRates(java.io.File(application.cacheDir, "exchange-rates"), viewModelScope)
    internal val calendar = CalendarStore(application, viewModelScope) {
        if (query.isBlank() && category == "All" && selected > 0) { val from = selected; selected = (from + it).coerceAtLeast(0); quicklinkArguments.follow(from, selected) }
    }
    internal val camera = CameraModel(application, viewModelScope) { message = it }
    private val prefs = application.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val recentDocumentGrants = RecentDocumentGrants(
        prefs, application.contentResolver, folderSearch::configuredTreeUrisForGrantCleanup
    )
    internal val quicklinkFiles = QuicklinkFiles(prefs)
    internal val quicklinkArguments = QuicklinkArguments()
    internal var quicklinkProblem by mutableStateOf<QuicklinkProblem?>(null)
    internal val custom = CustomCommands(prefs)
    internal val commandLinks = CommandLinks(prefs)
    internal val widgets = Widgets(application, prefs)
    var apps by mutableStateOf<List<Command>>(emptyList()); private set
    private var loadingApps by mutableStateOf(true)
    val loading get() = loadingApps || !extensions.inventoryReady
    var notes by mutableStateOf(read("notes")); private set
    var links by mutableStateOf(read("links")); private set
    internal val textQuicklinks by derivedStateOf { QuicklinkFallbacks.accepting(links) }
    var clips by mutableStateOf(read("clips")); private set
    internal val clipImages = ClipImages.get(application)
    internal var clipImage by mutableStateOf<ClipImageSession?>(null)
    internal var clipType by mutableStateOf(ClipType.ALL)
    var snippets by mutableStateOf(read("snippets")); private set
    var files by mutableStateOf(read("files")); private set
    var pins by mutableStateOf(readPins()); private set
    val calculatorHistory = CalculatorHistory(application, viewModelScope)
    var usage by mutableStateOf(readMap("usage")); private set
    var aliases by mutableStateOf(readAliases()); private set
    private var queryValue by mutableStateOf("")
    private var categoryValue by mutableStateOf("All")
    private var selectedValue by mutableIntStateOf(0)
    private var calculatorSelectionRevision = 0L
    var query: String
        get() = queryValue
        set(value) { if (value != queryValue) { calculatorSelectionRevision++; queryValue = value } }
    var category: String
        get() = categoryValue
        set(value) { if (value != categoryValue) { calculatorSelectionRevision++; categoryValue = value } }
    var selected: Int
        get() = selectedValue
        set(value) { if (value != selectedValue) { calculatorSelectionRevision++; selectedValue = value } }
    var focusEpoch by mutableIntStateOf(0)
    /** The window this palette opened over, kept until the palette leaves the screen. See [PasteIntoApp]. */
    internal var pasteTarget: PasteTarget? = null
    /** The app behind may have sent the link that opened this palette, so an extension must not paste into it. */
    internal var openedByLink = false
    var closing = false
    var extensionReturnTo: String? = null
    var extensionSetupFromRun = false
    internal var textReview by mutableStateOf<TextReviewFlow?>(null)
    private val menuOwnership = PaletteMenuOwnership { ShortcutRuntime.invalidateModifierSequences() }
    val paletteMenuOpen get() = menuOwnership.open
    fun attachPaletteMenuHost(owner: Any) { menuOwnership.attach(owner); clearModifierRecording() }
    fun paletteMenuChanged(owner: Any, open: Boolean, windowFocused: Boolean): Boolean {
        val changed = menuOwnership.update(owner, open, windowFocused)
        if(changed) clearModifierRecording()
        return changed
    }
    fun detachPaletteMenuHost(owner: Any) { menuOwnership.detach(owner) }
    var dialog by mutableStateOf<String?>(null)
    var editing by mutableStateOf<SavedItem?>(null)
    // Draft text belongs to this palette session. Keep large bodies out of the
    // Activity saved-state Bundle; recreation retains this ViewModel.
    private var retainedEditorDraft: PaletteEditorDraft? = null
    internal val noteDrafts = NoteDrafts.get(application)
    internal val noteTransfer = NoteTransfer(this)
    internal val noteFind = NoteFind()
    internal val deletedNotes = DeletedNotes(this)
    internal fun editorDraft(kind: String): PaletteEditorDraft {
        if (kind == "note") return noteDrafts.open(editing?.id)
        val identity = EditorIdentity(kind, editing?.id, focusEpoch)
        retainedEditorDraft?.takeIf { it.identity == identity }?.let { return it }
        val item = editing
        val initialAlias = if (kind == "link" && item != null) aliases[item.id] ?: item.alias else item?.alias.orEmpty()
        return PaletteEditorDraft(identity, item, initialAlias).also { retainedEditorDraft = it }
    }
    internal fun ownsEditorDraft(draft: PaletteEditorDraft) = retainedEditorDraft === draft &&
        dialog == draft.identity.kind && editing?.id == draft.identity.item && focusEpoch == draft.identity.epoch
    internal fun discardEditorDraft() { retainedEditorDraft = null }
    /** An open snippet expansion. Held here so filled-in values survive rotation. */
    internal var snippetSession by mutableStateOf<SnippetSession?>(null)
    internal var textAction by mutableStateOf<TextActionSession?>(null)

    internal val dictionary by lazy(LazyThreadSafetyMode.NONE) { DictionarySession(application, viewModelScope) }
    internal val dictation = Dictation(AndroidSpeechEngine(application), DictationPreferences(application.getSharedPreferences("dictation", Context.MODE_PRIVATE))) { delay, action ->
        val job = viewModelScope.launch { kotlinx.coroutines.delay(delay); action() }
        ({ job.cancel() })
    }

    var actionCommand by mutableStateOf<Command?>(null)
    var message by mutableStateOf<String?>(null)
    var backupCategories by mutableStateOf(BackupCategory.entries.toSet())
    var restoreCategories by mutableStateOf<Set<BackupCategory>>(emptySet())
    var restorePolicy by mutableStateOf(RestorePolicy.MERGE)
    var backupDocument by mutableStateOf<BackupDocument?>(null); private set
    var backupError by mutableStateOf<String?>(null)
    var backupBusy by mutableStateOf(false); private set
    /** An encrypted export waiting for its password. The password itself is never kept here. */
    var lockedImport by mutableStateOf<android.net.Uri?>(null); private set
    var importJob by mutableStateOf<kotlinx.coroutines.Job?>(null); private set
    var pendingExport: String? = null; private set
    private val loadedShortcuts = ShortcutCodec.load(prefs.getString("shortcuts", null))
    var shortcutConfiguration by mutableStateOf(loadedShortcuts.first); private set
    var shortcutError by mutableStateOf(loadedShortcuts.second)
    var recordingTarget by mutableStateOf<String?>(null); private set
    var recordingCandidate by mutableStateOf<KeyChord?>(null)
    var recordingTap by mutableStateOf<KeyChord?>(null); private set
    private val modifierRecorder = ModifierTapDetector()
    var recordingError by mutableStateOf<String?>(null)
    var pendingShortcut by mutableStateOf<ShortcutInvocation?>(null)

    // MainActivity and SettingsActivity keep separate ViewModels over the same preferences.
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        custom.reload(key)
        commandLinks.reload(key)
        if (key == null || key == "notes") { notes = read("notes"); noteDrafts.notesChanged() }
        if (key == null || key == "links") links = read("links")
        if (key == null || key == "clips") clips = read("clips")
        if (key == null || key == "snippets") snippets = read("snippets")
        if (key == null || key == "files") files = read("files")
        if (key == null || key == "pins") pins = readPins()
        if (key == null || key == "aliases") aliases = readAliases()
        if (key == null || key == "usage") usage = readMap("usage")
        widgets.preferencesChanged(key)
        if (key == null || key == "shortcuts") {
            val (configuration, error) = ShortcutCodec.load(prefs.getString("shortcuts", null))
            shortcutConfiguration = configuration
            shortcutError = error
        }
    }

    // Android can report many changes in a row, and a reading cannot be interrupted. One runs at a time, and one more after it if something changed.
    private val appChanges = Channel<Unit>(Channel.CONFLATED)

    init {
        prefs.registerOnSharedPreferenceChangeListener(preferenceListener)
        retryRecentDocumentCleanup()
        deletedNotes.purge()
        viewModelScope.launch { extensions.loadInstalled() }
        viewModelScope.launch { for (change in appChanges) readApps() }
        refreshApps()
    }
    private val stopObservingApps = ProfileApps.observe(application, ::refreshApps)

    fun refreshApps() { appChanges.trySend(Unit) }

    /** A reading can fail while an app or a profile is being added or removed. The earlier list stays until one succeeds. */
    private suspend fun readApps() {
        repeat(3) {
            withContext(Dispatchers.IO) { runCatching {
                val context = getApplication<Application>()
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                @Suppress("DEPRECATION")
                context.packageManager.queryIntentActivities(intent, 0)
                    .filter { it.activityInfo.packageName != context.packageName }
                    .distinctBy { "${it.activityInfo.packageName}/${it.activityInfo.name}" }
                    .map { Command("app:${it.activityInfo.packageName}/${it.activityInfo.name}", it.loadLabel(context.packageManager).toString(), AppActions.OPEN, Kind.APP, "app", it.activityInfo.packageName, "${it.activityInfo.packageName}/${it.activityInfo.name}") }
                    .plus(ProfileApps.load(context)).sortedBy { it.title.lowercase() }
            } }.onSuccess { apps = it; loadingApps = false; return }
            delay(1000)
        }
        loadingApps = false
    }

    private fun catalog(): List<Command> = (listOf(
        Command("calculator", "Calculator", "Math, units, dates & time zones", icon = "calculator", keywords = "math convert units temperature length weight percentages date time zone", alias = "calc"),
        Command("emoji", "Search Emoji & Symbols", "Offline emoji, flags and common text symbols", icon = "keyboard", keywords = "emoji smiley face unicode characters picker symbols"),
        Command("calculator-history", "Calculator history", "Find and copy answers you used before", icon = "calculator", keywords = "math previous results past saved calculations"),
        Command("define", "Define word", "Look up a word offline, or type define and the word", icon = "book", keywords = "dictionary definition meaning synonym thesaurus lookup"),
        Command("new-note", "Create a note", "Capture a thought without breaking your flow", icon = "note", keywords = "new note write markdown memo", alias = "note"),
        Command("note-window", "Open the note window", "Write in a separate window beside your other apps", icon = "note", keywords = "floating scratchpad split screen resize companion"),
        Command("search-notes", "Search notes", "Find a note by its name or text", icon = "note", keywords = "browse list markdown memo"),
        Command("deleted-notes", "Recently deleted notes", "Restore a note, or erase it now", icon = "trash", keywords = "trash bin recover undelete removed markdown"),
        Command("import-notes", "Import notes", "Add Markdown and text files to your notes", icon = "folder", keywords = "md markdown txt file open add"),
        Command("export-notes", "Export all notes", "Save every note as a Markdown file in one ZIP", icon = "folder", keywords = "md markdown zip file share save"),
        Command("browse-files", "Open a document", "Browse device & connected storage", icon = "folder", keywords = "file document storage picker", alias = "files"),
        Command("search-files", "Search files", "Search names and paths in folders you choose", icon = "folder", keywords = "file folder filename index find"),
        Command("search-folders", "Search folders", "Choose, refresh and manage searchable folders", icon = "folder", keywords = "directory scope grant index"),
        Command(MenuSearch.COMMAND, "Search app actions", "Find and press a control in the app behind Droidcast", icon = "app", keywords = "menu bar items buttons controls frontmost screen"),
        Command("folder-add", "Add search folder", "Choose a folder with Android's system picker", icon = "folder", keywords = "directory scope choose grant"),
        Command("new-link", "Create a quicklink", "Turn a website, search or app link into a command", icon = "link", keywords = "new quicklink url custom bookmark", alias = "link"),
        Command("search-quicklinks", "Search quicklinks", "Find and open your saved links, files and folders", icon = "link", keywords = "url bookmark library browse"),
        Command("new-snippet", "Create a snippet", "Reusable text with dates, arguments and other placeholders", icon = "snippet", keywords = "new snippet template text expand placeholder variable"),
        Command("search-snippets", "Search snippets", "Find, fill in and copy your saved templates", icon = "snippet", keywords = "template text library browse"),
        Command("open-camera", "Open camera", "See yourself live and take a photo", icon = "camera", keywords = "photo picture selfie webcam mirror capture"),
        Command("new-custom-command", "Create a custom command", "Open an app, send text or start an Android intent", icon = "terminal", keywords = "new custom command automation intent shortcut action"),
        Command("search-custom-commands", "Search custom commands", "Run, edit or turn on your saved commands", icon = "terminal", keywords = "automation library browse intent"),
        Command("save-clip", "Save clipboard", "Keep the text or image you just copied", icon = "clipboard", keywords = "copy paste history save text image picture", alias = "clip"),
        Command("search-clips", "Search saved clips", "Find text, links, images and colors you saved", icon = "clipboard", keywords = "clipboard history paste image link color browse"),
        Command("dictate", "Dictate", "Turn speech into text you can edit, copy or save", icon = "microphone", keywords = "dictation voice speech microphone transcribe talk speak"),
        Command("shortcuts", "Keyboard shortcuts", "Record global and per-command shortcuts", icon = "keyboard", keywords = "help hotkey keys ctrl space global configure bindings", alias = "keys"),
        Command("widgets", "Manage widgets", "Choose the cards shown above the results", icon = "app", keywords = "cards clock weather memory network now playing row"),
        Command("settings", "Android settings", "Open device settings", icon = "settings", keywords = "android system device configuration preferences", alias = "settings"),
        Command("app-settings", "Droidcast preferences", "Global shortcut, privacy & app information", icon = "settings", keywords = "accessibility global keyboard permission setup", alias = "prefs"),
        Command("check-updates", "Check for Updates", "Find, verify and install a newer Droidcast nightly", icon = "command", keywords = "ota upgrade download version nightly"),
        Command("backup", "Backup and restore", "Export your collections or preview an import", icon = "folder", keywords = "export import restore json data transfer"),
        Command("backup-export", "Export Droidcast backup", "Choose categories and save a JSON backup", icon = "folder", keywords = "backup save collections"),
        Command("backup-import", "Import Droidcast backup", "Preview a backup before applying changes", icon = "folder", keywords = "backup restore collections tinycast raycast rayconfig")
    ) + aiCommands(ai) + CalendarCommands.catalog() + AppActions.commands() + SystemSettings.commands() + SystemActions.commands() + listOf(Command("extensions", "Raycast Store", "Find, install & manage extensions", icon = "extension", keywords = "plugins addons marketplace extensions store", alias = "store")) + apps +
        extensions.installed.flatMap { extension -> extension.commands.map { cmd -> Command("ext:${extension.listing.id}/${cmd.name}", cmd.title, extensions.access[extension.listing.id].subtitles[cmd.name] ?: extension.listing.title, Kind.EXTENSION, "extension", "${extension.listing.title} ${cmd.description}", "${extension.listing.id}/${cmd.name}") } } +
        notes.map { Command(it.id, NoteTitles.display(it), it.body.lineSequence().firstOrNull().orEmpty().ifBlank { "Empty note" }, Kind.NOTE, "note", it.body, it.body) } +
        links.map(::quicklinkCommand) +
        clips.map { Command(it.id, it.title, "${ClipText.type(it.body).rowLabel} · Enter to ${if (PasteIntoApp.active(getApplication())) "paste" else "copy"}", Kind.CLIP, "clipboard", it.body, it.body) } +
        clipImages.items.map { it.command() } +
        snippets.map { Command(it.id, it.title, it.body.lineSequence().firstOrNull(String::isNotBlank).orEmpty().trim().take(200).ifEmpty { "Empty snippet" }, Kind.SNIPPET, "snippet", "${it.alias} ${it.body}".trim(), it.body, keyword = it.alias) } +
        custom.commands() +
        files.map { Command(it.id, it.title, "Recent document · permission granted by you", Kind.FILE, "note", it.title, it.body) } +
        folderSearch.matches.map { it.command() } + folderSearch.retainedCommands(pins + aliases.keys)
    ).distinctBy { it.id }
    fun commands(): List<Command> = catalog().map { it.copy(alias = aliases[it.id] ?: it.alias) }
    internal fun settingsFileCommands(): List<Command> = catalog().filter { SettingsFileSchema.recordPath(it.id) != null }
    fun configurationCommands(): List<Command> = (commands() + folderSearch.configurationCommands().map { it.copy(alias = aliases[it.id] ?: it.alias) }).distinctBy { it.id }
    fun command(id: String): Command? = commands().firstOrNull { it.id == id } ?: folderSearch.command(id)?.let { it.copy(alias = aliases[id].orEmpty()) }

    fun shortcutTitle(id: String): String = if (id == ShortcutRules.PALETTE) "Show or hide Droidcast" else command(id)?.title ?: "Unavailable command · $id"
    private fun saveShortcuts(configuration: ShortcutConfiguration) {
        ShortcutRules.validate(configuration)
        PalettePreferences.write(prefs, "shortcuts", ShortcutCodec.encode(configuration).toString())
        shortcutConfiguration = configuration; shortcutError = null
    }
    fun setShortcut(target: String, chord: KeyChord?) {
        require(!backupBusy) { "Wait for backup to finish" }
        require(target == ShortcutRules.PALETTE || target in shortcutConfiguration.bindings || command(target) != null) { "Command is unavailable" }
        if (chord != null) {
            require(ShortcutRules.error(chord) == null) { ShortcutRules.error(chord)!! }
            val owner = shortcutConfiguration.bindings.entries.firstOrNull { it.key != target && ShortcutRules.overlaps(it.value, chord) }?.key
            require(owner == null) { "Already assigned to ${shortcutTitle(owner!!)}" }
        }
        saveShortcuts(ShortcutConfiguration(if (chord == null) shortcutConfiguration.bindings - target else shortcutConfiguration.bindings + (target to chord)))
    }
    fun resetShortcuts() { require(!backupBusy); saveShortcuts(ShortcutConfiguration()) }
    fun beginShortcutRecording(target: String) {
        require(target == ShortcutRules.PALETTE || target in shortcutConfiguration.bindings || command(target) != null) { "Command is unavailable" }
        modifierRecorder.clear()
        recordingTarget = target; recordingCandidate = shortcutConfiguration.bindings[target]
        recordingTap = recordingCandidate?.takeIf { it.trigger == ShortcutTrigger.DOUBLE_TAP }; recordingError = null
        ShortcutRuntime.recordingOwner = this; dialog = "shortcut-record"
    }
    fun cancelShortcutRecording(toManager: Boolean = true) {
        modifierRecorder.clear()
        if (recordingTarget == null) return
        recordingTarget = null; recordingCandidate = null; recordingTap = null; recordingError = null
        if (ShortcutRuntime.recordingOwner === this) ShortcutRuntime.recordingOwner = null
        if (toManager) dialog = "shortcut-settings"
    }
    fun captureShortcut(chord: KeyChord) {
        val target = recordingTarget ?: return
        recordingTap = chord.takeIf { it.trigger == ShortcutTrigger.DOUBLE_TAP }
        val error = ShortcutRules.error(chord)
        val owner = shortcutConfiguration.bindings.entries.firstOrNull { it.key != target && ShortcutRules.overlaps(it.value, chord) }?.key
        recordingError = error ?: owner?.let { "Already assigned to ${shortcutTitle(it)}" }
        recordingCandidate = if (recordingError == null) chord else null
    }
    fun observeRecordingKey(input: ShortcutEngine.Input) {
        if (recordingTarget == null) { modifierRecorder.clear(); return }
        modifierRecorder.handle(input)?.let { captureShortcut(it.copy(side = ModifierSide.ANY)) }
    }
    fun clearModifierRecording() = modifierRecorder.clear()
    fun setRecordingModifierSide(side: ModifierSide) { recordingTap?.let { captureShortcut(it.copy(side = side)) } }
    fun saveRecordedShortcut() {
        val target = recordingTarget ?: return
        val chord = recordingCandidate ?: return
        runCatching { setShortcut(target, chord) }.onSuccess { cancelShortcutRecording() }.onFailure { recordingError = it.message }
    }
    override fun onCleared() {
        stopObservingApps()
        prefs.unregisterOnSharedPreferenceChangeListener(preferenceListener)
        clearTextReview()
        dictation.close()
        extensions.close()
        snippetSession = null
        closeClipImage()
        retainedEditorDraft = null
        editing = null
        if (ShortcutRuntime.recordingOwner === this) ShortcutRuntime.recordingOwner = null
        super.onCleared()
    }

    fun backupSnapshot() = BackupData(notes, links, clips, pins.filterNot { it.startsWith("files:") }.toSet(), aliases.filterKeys { !it.startsWith("files:") }, usage.filterKeys { !it.startsWith("files:") }, ShortcutConfiguration(shortcutConfiguration.bindings.filterKeys { !it.startsWith("files:") }), emoji.portableSettings(), snippets, custom.items, calculatorHistory.entries, widgets.portable(), folderSearch.rules, ai.library.content)
    fun restorePlan(): RestorePlan = BackupPlanner.plan(backupSnapshot(), requireNotNull(backupDocument).fitting(clips, restorePolicy), restoreCategories, restorePolicy,
        catalog().filter { it.kind !in listOf(Kind.NOTE, Kind.LINK, Kind.CLIP, Kind.SNIPPET) }.associate { it.id to it.alias } + aliases.filterKeys { it.startsWith("files:") }, shortcutConfiguration.bindings.filterKeys { it.startsWith("files:") })
    fun beginBackup() { backupError = null; backupDocument = null; lockedImport = null; dialog = "backup" }
    fun discardImport() { if (!backupBusy) { backupDocument = null; backupError = null; lockedImport = null; dialog = "backup" } }
    fun cancelImport() {
        val job = importJob ?: return
        // Released here, because a provider that never answers would hold these for as long as it likes.
        importJob = null; backupBusy = false
        job.cancel(); lockedImport = null; dialog = "backup"; message = "Import cancelled"
    }
    fun prepareExport(ready: () -> Unit) {
        if (backupBusy) return
        noteDrafts.flush()
        val snapshot = backupSnapshot(); val selected = backupCategories.toSet()
        backupBusy = true; backupError = null
        viewModelScope.launch {
            try { pendingExport = withContext(Dispatchers.IO) { BackupCodec.encode(snapshot, selected) }; ready() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { backupError = e.message ?: "Could not prepare backup" }
            finally { backupBusy = false }
        }
    }
    fun writeExport(uri: android.net.Uri?) {
        val text = pendingExport; pendingExport = null
        if (uri == null) { message = "Export cancelled"; return }
        if (text == null) { backupError = "Export expired. Please try again."; return }
        backupBusy = true; backupError = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt")) { "Cannot write this document" }.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                message = "Backup exported"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { backupError = e.message ?: "Could not export backup" }
            finally { backupBusy = false }
        }
    }
    fun readBackup(uri: android.net.Uri?, password: String? = null) {
        if (uri == null) { message = "Import cancelled"; return }
        if (backupBusy) return
        // The new operation replaces prior feedback, which could cover preview controls.
        message = null
        backupBusy = true; backupError = null; backupDocument = null
        val aliasOwners = commands().filter { it.alias.isNotEmpty() }.associate { it.alias to (it.id to it.title) }
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val document = readDocument(getApplication<Application>().contentResolver, uri) {
                    ForeignImport(ForeignImport::validateForBackup, aliasOwners::get).read(it, password, BackupCodec::read)
                }
                lockedImport = null; backupDocument = document; restoreCategories = document.categories; restorePolicy = RestorePolicy.MERGE; dialog = "backup-preview"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: PasswordNeeded) { lockedImport = uri; backupError = e.message; dialog = "backup-password" }
            catch (e: Exception) { lockedImport = null; backupError = e.message ?: "Could not read backup"; dialog = "backup" }
            // A cancelled import can end after the next one has started.
            finally { if (importJob === coroutineContext[kotlinx.coroutines.Job]) { backupBusy = false; importJob = null } }
        }
        importJob = job; job.start()
    }
    fun applyBackup() {
        if (backupBusy) return
        if (PalettePreferences.restoring) {
            backupError = "A backup is being applied in another window. Try again when it finishes."
            return
        }
        noteDrafts.flush()
        val plan = runCatching { restorePlan() }.getOrElse { backupError = it.message; return }
        // One SharedPreferences transaction: no category is published independently.
        val data = plan.data
        val restoredShortcuts = ShortcutConfiguration(data.shortcuts.bindings + shortcutConfiguration.bindings.filterKeys { it.startsWith("files:") })
        val changes = buildMap<String, Any> {
            for (category in plan.categories) when (category) {
                BackupCategory.NOTES -> put("notes", encodeItems(data.notes))
                BackupCategory.LINKS -> put("links", encodeItems(data.links))
                BackupCategory.CLIPS -> put("clips", encodeItems(data.clips))
                BackupCategory.SNIPPETS -> put("snippets", encodeItems(data.snippets))
                BackupCategory.CUSTOM -> putAll(custom.restored(data.custom, restorePolicy))
                BackupCategory.CALCULATIONS -> put(CalculatorHistory.ITEMS, CalculationRules.encode(data.calculations).toString())
                BackupCategory.PREFERENCES -> {
                    put("pins", data.pins + pins.filter { it.startsWith("files:") })
                    data.widgets?.let { put(Widgets.LAYOUT_KEY, it.encode().toString()) }
                    put("aliases", JSONObject(data.aliases + aliases.filterKeys { it.startsWith("files:") }).toString())
                }
                BackupCategory.LEARNING -> put("usage", JSONObject(data.usage + usage.filterKeys { it.startsWith("files:") }).toString())
                BackupCategory.SHORTCUTS -> put("shortcuts", ShortcutCodec.encode(restoredShortcuts).toString())
                BackupCategory.FILE_RULES -> put(FileSearchRules.KEY, data.fileRules.encode().toString())
                BackupCategory.AI -> put(AiLibrary.KEY, AiLibrary.encode(data.ai))
                BackupCategory.EMOJI -> {
                    put(EmojiStore.FAVORITES_KEY, JSONArray(data.emoji.favorites).toString())
                    put(EmojiStore.GRID_KEY, data.emoji.gridColumns ?: 0)
                }
            }
        }
        backupBusy = true; backupError = null
        viewModelScope.launch {
            try {
                if (!PalettePreferences.restore(prefs, changes)) {
                    backupError = "Could not save the backup. Check available storage and try again."
                    return@launch
                }
                backupDocument = null; dialog = "backup"; selected = 0
                message = plan.completionMessage()
            } finally {
                backupBusy = false
                // Drafts wait for the outcome, because a failed restore puts the old notes back.
                noteDrafts.notesChanged()
            }
        }
    }

    internal val calculations = CalculatorMemo { CalcClock(java.time.ZonedDateTime.now(), java.util.Locale.getDefault(), android.text.format.DateFormat.is24HourFormat(getApplication())) }
    internal var appView by mutableStateOf<AppView?>(null); private set
    internal fun showAppView(view: AppView) { appView = view; dialog = null; actionCommand = null; filter(view.title) }
    internal val shownAppView get() = appView?.takeIf { it.title == category }

    fun results(): List<Command> {
        shownAppView?.let { return it.results(query) }
        // Inside Snippets a first @, #, : or > belongs to the keyword, and inside Clips to the text, such as #FF5733.
        val prefixKind = if (category == "Snippets" || category == "Clips") null else when (query.firstOrNull()) { '@' -> Kind.APP; '#' -> Kind.NOTE; ':' -> Kind.LINK; '>' -> Kind.COMMAND; else -> null }
        val q = if (prefixKind != null) query.drop(1).trimStart() else query
        val filter = prefixKind ?: when (category) { "Apps" -> Kind.APP; "Notes" -> Kind.NOTE; "Quicklinks" -> Kind.LINK; "Clips" -> Kind.CLIP; "Snippets" -> Kind.SNIPPET; CustomCommands.CATEGORY -> Kind.CUSTOM; "Files" -> Kind.FILE; "Extensions" -> Kind.EXTENSION; else -> null }
        fun row(event: MeetingEvent) = CalendarCommands.command(event, calendar.now, calendar.text())
        val all = (commands() + ExtensionDrafts.rows(extensions) + Agenda.matches(calendar.events, q, calendar.now).map(::row)).filter { filter == null || it.kind == filter }.filter { category != "Pinned" || it.id in pins }
            .filter { it.kind != Kind.CUSTOM || category == CustomCommands.CATEGORY || custom.isEnabled(it.id) }
            .filter { category != "Files" || folderSearch.type == FileSearchType.ALL || it.mimeType?.let(folderSearch.type::acceptsMime) == true }
            .filter { category != "Clips" || clipType.accepts(it) }
        val result = rankResults(all, q)
        if (category == "All" && (prefixKind == null || prefixKind == Kind.NOTE)) LeadCards.add(result, query, rates)
        // A keyword may start with one of those characters too, and typing it still has to find its snippet.
        val typed = query.trim()
        if (prefixKind != null && category in setOf("All", "Pinned") && typed.length > 1) result.addAll(0, commands()
            .filter { it.kind == Kind.SNIPPET && (category == "All" || it.id in pins) && it.keyword.startsWith(typed, true) }.sortedBy { it.keyword.length })
        if (filter == null && category != "Pinned") {
            val calculation = calculations.answer(q)
            // One answer only: the list needs every id once, and the calculator goes before a color or a currency.
            calculation?.let { result.removeAll { c -> c.id == "result" }; result.add(0, Command("result", it.result, it.expression, Kind.CALC, "calculator", payload = it.copy, badges = it.badges)) }
            all.firstOrNull { it.id == "define" }?.let { define ->
                val typed = q.trim()
                val term = wordToDefine(q, define.alias)?.takeUnless { typed.equals(define.title, true) } ?: return@let
                result.removeAll { it.id == define.id }
                // Something named exactly what was typed, such as a note called "Define scope", stays first.
                result.add(result.takeWhile { it.title.equals(typed, true) }.size, define.copy(title = "Define “$term”", payload = term))
            }
            val word = q.substringBefore(' ')
            all.firstOrNull { it.kind == Kind.LINK && it.alias.isNotBlank() && it.alias.equals(word, true) && q.contains(' ') }?.let {
                result.removeAll { c -> c.id == it.id }
                // Only a search is announced as one. A link with other fields shows just what goes into it.
                result.add(0, it.copy(subtitle = if ("{query}" in it.payload) "Search for ${q.substringAfter(' ')}" else q.substringAfter(' '), payload = it.payload.replace("{query}", android.net.Uri.encode(q.substringAfter(' '))), argument = q.substringAfter(' ')))
            }
            if (q.isNotBlank() && calculation == null && !q.startsWith('=')) result.add(Command("web", "Search the web", q, icon = "search", payload = "https://www.google.com/search?q=${android.net.Uri.encode(q)}"))
            if (q.isNotBlank() && calculation == null && !q.startsWith('=')) result.addAll(QuicklinkFallbacks.rows(textQuicklinks, q, pins))
        }
        return if(q.isBlank()) listOfNotNull(calendar.card.takeIf { filter == null && category == "All" }?.let(::row)) + result.sortedWith(compareBy<Command> { if(it.id in pins) 0 else if(ExtensionDrafts.isRow(it.id)) 1 else 2 }.thenBy { if(it.id in pins) -1 else it.kind.ordinal }) else result
    }

    fun search(value: String) { query = value; selected = 0; widgets.selected = null; syncFileSearch() }
    internal fun calculatorSelection(command: Command?) = CalculatorSelection(query, category, selected,
        calculatorSelectionRevision, focusEpoch, dialog, command)
    internal fun currentCalculatorSelection(): CalculatorSelection {
        val current = results()
        return calculatorSelection(current.getOrNull(selected.coerceIn(0, current.lastIndex.coerceAtLeast(0))))
    }
    fun syncFileSearch() { folderSearch.search(query, category == "Files" || (folderSearch.includeInLauncher && query.isNotBlank() && category in setOf("All", "Pinned"))) }
    fun openExtension(extension: InstalledExtension, command: ExtensionCommand, draft: Boolean = false) {
        TextReviewOwnership.revoke()
        clearTextReview()
        extensionReturnTo = when (dialog) { "extensions" -> "extensions"; "extension-run", "extension-setup" -> extensionReturnTo; else -> null }
        extensionSetupFromRun = false
        extensions.launch(extension, command, draft = draft)
        val prefs = extensions.preferences(extension, command)
        val needsSetup = command.definition.optJSONArray("arguments").objects().isNotEmpty() || extension.fields(command).any { it.optBoolean("required") && (!prefs.has(it.getString("name")) || prefs.optString(it.getString("name")).isBlank()) }
        dialog = if (needsSetup) "extension-setup" else "extension-run"
    }
    fun installExtension(listing: StoreExtension) { viewModelScope.launch {
        try { extensions.install(listing); message = "${listing.title} installed" }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { extensions.error = e.message ?: "Installation failed" }
    } }
    fun uninstallExtension(extension: InstalledExtension) { viewModelScope.launch {
        try { extensions.uninstall(extension) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { extensions.error = e.message ?: "Uninstallation failed" }
    } }
    internal fun resetExtensionAccess(extension: InstalledExtension) { viewModelScope.launch {
        val given = extensions.access[extension.listing.id]
        val ended = listOfNotNull("is signed out".takeIf { given.signedIn }, "no longer sees your app list".takeIf { given.apps }).joinToString(" and ")
        try { extensions.access.reset(extension.listing.id); message = "${extension.listing.title} $ended" }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { extensions.error = "Could not take back what ${extension.listing.title} was given. Try again." }
    } }
    fun filter(value: String) { category = value; clipType = ClipType.ALL; folderSearch.filterType(FileSearchType.ALL); search(""); focusEpoch++ }
    fun reset() { noteFind.close(); clearTextReview(); extensions.close(); if (backupBusy) return; discardEditorDraft(); snippetSession = null; quicklinkArguments.clear(); quicklinkProblem = null; textAction?.stop(); textAction = null; custom.close(); closeClipImage(); cancelShortcutRecording(toManager = false); category = "All"; clipType = ClipType.ALL; folderSearch.filterType(FileSearchType.ALL); search(""); dialog = null; actionCommand = null; focusEpoch++ }
    fun used(id: String) { if (id.startsWith(MeetingEvent.PREFIX) || ExtensionDrafts.isRow(id)) return; usage = usage + (id to ((usage[id] ?: 0).coerceAtMost(Int.MAX_VALUE - 1) + 1)); PalettePreferences.write(prefs, "usage", JSONObject(usage).toString()) }
    fun togglePin(row: String) { val id = QuicklinkFallbacks.linkId(row); if (id.startsWith(MeetingEvent.PREFIX)) return; pins = if (id in pins) pins - id else pins + id; PalettePreferences.write(prefs, "pins", pins) }
    private fun aliasInUse(id: String?, alias: String, commands: List<Command>, overrides: Map<String, String>): Boolean =
        overrides.any { it.key != id && it.value == alias } ||
            commands.any { it.id != id && (overrides[it.id] ?: it.alias) == alias }

    fun setAlias(id: String, value: String) {
        val alias = value.trim().lowercase()
        require(alias.isEmpty() || Regex("[a-z][a-z0-9_-]{0,23}").matches(alias)) { "Use one word: letters, numbers, _ or -" }
        require(alias.isEmpty() || !aliasInUse(id, alias, catalog(), aliases)) { "That alias is already in use" }
        aliases = aliases + (id to alias)
        PalettePreferences.write(prefs, "aliases", JSONObject(aliases).toString())
    }

    internal fun saveEditor(draft: PaletteEditorDraft) {
        require(ownsEditorDraft(draft)) { "Reopen this editor to save your changes" }
        val kind = when (draft.identity.kind) { "note" -> "notes"; "link" -> "links"; "snippet" -> "snippets"; else -> "clips" }
        val id = draft.identity.item?.takeIf { it.isNotEmpty() }
        var alias: String? = draft.alias
        if (kind == "links" && id != null) {
            val link = requireNotNull(links.find { it.id == id }) { "This quicklink was removed" }
            val currentAlias = aliases[id] ?: link.alias
            if (draft.alias == draft.initialAlias) alias = null
            else require(currentAlias == draft.initialAlias || currentAlias == draft.alias) {
                "The alias changed in Settings. Reopen the quicklink to edit it."
            }
        }
        val saved = saveItem(kind, draft.title, draft.quicklink?.body(draft.body) ?: draft.body, alias, id)
        if (draft.quicklink != null) quicklinkFileSaved(saved, draft.quicklink.chosen.takeIf { draft.quicklink.file != null })
    }
    /** Keeps access to a file chosen for a quicklink, and gives up access nothing uses any more. */
    private fun quicklinkFileSaved(id: String, uri: String?) {
        if (uri != null) {
            quicklinkFiles.put(links.first { it.id == id }, uri)
            acquireRecentDocumentGrant(android.net.Uri.parse(uri), "Access to this item could not be saved. Edit the quicklink and choose it again.")
        }
        RecentDocumentGrants.referencesChanged()
        retryRecentDocumentCleanup()
    }
    internal fun saveQuicklinkFile(item: SavedItem, file: QuicklinkFile, uri: String) {
        quicklinkFileSaved(saveItem("links", item.title, file.body, null, item.id), uri)
    }
    internal fun duplicateQuicklink(id: String) {
        val item = links.firstOrNull { it.id == id } ?: return
        val copy = save("links", "${item.title} copy", item.body)
        quicklinkFiles.address(item)?.let { quicklinkFiles.put(links.first { it.id == copy }, it) }
        message = "Quicklink duplicated"
    }

    fun save(kind: String, title: String, body: String, alias: String = "", id: String? = null): String =
        saveItem(kind, title, body, alias, id)

    private fun saveItem(kind: String, title: String, body: String, alias: String?, id: String?): String {
        // An untouched alias in an existing link editor preserves both portable fields.
        val embeddedAlias = alias?.trim() ?: links.first { it.id == id }.alias
        val item = SavedItem(id ?: "$kind:${UUID.randomUUID()}", title.trim(), body, embeddedAlias)
        require(item.title.isNotEmpty()) { "Give it a name first" }
        if (kind == "links") {
            LinkTarget.parse(body)
            require(body.length <= LinkTarget.MAX_LENGTH) { LinkTarget.TOO_LONG }
            if (alias != null && alias.isNotBlank()) {
                require(Regex("[a-z][a-z0-9_-]{0,23}").matches(alias)) { "Alias must be one lowercase word" }
                val commands = catalog()
                require(!aliasInUse(id, alias, commands, aliases)) { "That alias is already in use" }
                PalettePreferences.rollbackAliases?.let { rollback ->
                    require(!aliasInUse(id, alias, commands, rollback)) { "That alias is in use until the backup finishes" }
                }
            }
        }
        if (kind == "snippets") SnippetRules.validate(item)
        if (kind == "clips") ClipText.validate(item)
        if (kind == "notes") NoteRules.validate(item, notes)
        val old = when (kind) { "notes" -> notes; "links" -> links; "clips" -> clips; "snippets" -> snippets; else -> read("files") }
        val next = listOf(item) + old.filter { it.id != item.id }
        if (kind == "clips") require(next.size <= ClipText.MAX_COUNT) { "Delete a saved clip first. Droidcast keeps up to ${ClipText.MAX_COUNT}." }
        if (kind == "snippets") require(next.size <= SnippetRules.MAX_COUNT) { "Delete a snippet first. Droidcast keeps up to ${SnippetRules.MAX_COUNT}." }
        if (kind == "links" && alias != null) {
            PalettePreferences.writeLinkAlias(prefs, encodeItems(next), aliases, item.id)
        } else write(kind, next)
        when (kind) { "notes" -> notes = next; "links" -> links = next; "clips" -> clips = next; "snippets" -> snippets = next; else -> files = next }
        return item.id
    }
    internal fun addNotes(items: List<SavedItem>) { val next = items + notes; write("notes", next); notes = next }
    fun delete(id: String) {
        if (PalettePreferences.restoring && custom.items.any { it.id == id }) { message = CustomCommands.WAIT; return }
        custom.remove(id)
        clipImages.delete(id)
        listOf("notes", "links", "clips", "snippets", "files").forEach { key ->
            val old = read(key)
            val next = old.filter { it.id != id }
            if (next.size == old.size) return@forEach
            write(key, next)
            if (key == "files") {
                message = "Removed from recent files. Your original file was kept."
                retryRecentDocumentCleanup()
            }
            if (key == "links") { RecentDocumentGrants.referencesChanged(); retryRecentDocumentCleanup() }
            when (key) { "notes" -> notes = next; "links" -> links = next; "clips" -> clips = next; "snippets" -> snippets = next; else -> files = next }
        }
        ai.library.delete(id)
        pins = pins - id; PalettePreferences.write(prefs, "pins", pins)
        aliases = aliases - id; PalettePreferences.write(prefs, "aliases", JSONObject(aliases).toString())
        if (id in shortcutConfiguration.bindings) saveShortcuts(ShortcutConfiguration(shortcutConfiguration.bindings - id))
        selected = 0
    }
    internal fun acquireRecentDocumentGrant(uri: android.net.Uri, failure: String = "Document access could not be saved. Choose the document again to retry.") {
        viewModelScope.launch {
            try { recentDocumentGrants.acquire(uri) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { message = failure }
        }
    }
    private fun retryRecentDocumentCleanup() {
        viewModelScope.launch {
            try { recentDocumentGrants.releaseUnused() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { message = "Document permission cleanup is pending. Reopen Droidcast to retry." }
        }
    }
    private fun read(key: String): List<SavedItem> = if (key == NoteStorage.KEY) NoteStorage.readOrNull(prefs).orEmpty() else runCatching {
        val raw = prefs.getString(key, "[]")!!
        parsedCollections[key]?.takeIf { it.first == raw }?.let { return it.second }
        val array = JSONArray(raw)
        (0 until array.length()).map { array.getJSONObject(it).let { o -> SavedItem(o.getString("id"), o.getString("title"), o.getString("body"), o.optString("alias")) } }
            .also { parsedCollections[key] = raw to it }
    }.getOrDefault(emptyList())
    private fun write(key: String, items: List<SavedItem>) {
        if (key == "files") RecentDocumentGrants.referencesChanged()
        PalettePreferences.write(prefs, key, encodeItems(items))
    }
    private fun encodeItems(items: List<SavedItem>): String {
        val array = JSONArray()
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("alias", it.alias)) }
        return array.toString()
    }
    private fun readPins(): Set<String> =
        prefs.getStringSet("pins", setOf("calculator", "new-note", "browse-files", "new-link"))!!.toSet()

    private fun readMap(key: String): Map<String, Int> = runCatching { val o = JSONObject(prefs.getString(key, "{}")!!); o.keys().asSequence().associateWith { o.getInt(it) } }.getOrDefault(emptyMap())
    private fun readAliases(): Map<String, String> = PalettePreferences.decodeAliases(prefs.all["aliases"] as? String)

    private companion object {
        // The palette and Settings each create a store on the main thread. An unchanged
        // collection is parsed once per process, not again while Settings is opening.
        val parsedCollections = java.util.concurrent.ConcurrentHashMap<String, Pair<String, List<SavedItem>>>()
    }
}
