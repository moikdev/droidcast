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
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import dev.tinycast.android.extensions.*

data class SavedItem(val id: String, val title: String, val body: String, val alias: String = "",
                     /** Only quicklinks have these two. An empty icon is chosen by the kind of link. */ val icon: String = "", val hidden: Boolean = false)

internal data class EditorIdentity(val kind: String, val item: String?, val epoch: Int)
internal open class PaletteEditorDraft(val identity: EditorIdentity, val item: SavedItem?, val initialAlias: String) {
    val quicklink = if (identity.kind == "link") QuicklinkDraft(item?.body.orEmpty(), item?.icon.orEmpty(), item?.hidden == true) else null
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
    internal var backupFailure by mutableStateOf<KeptText?>(null)
    val backupError: String? get() = backupFailure?.text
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
        viewModelScope.launch { snapshotFlow { Languages.shown }.drop(1).collect { refreshApps() } }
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
                    .map { Command("app:${it.activityInfo.packageName}/${it.activityInfo.name}", Languages.appName(context, it.activityInfo) { it.loadLabel(context.packageManager) }, AppActions.OPEN, Kind.APP, "app", it.activityInfo.packageName, "${it.activityInfo.packageName}/${it.activityInfo.name}") }
                    .plus(ProfileApps.load(context)).sortedWith(compareBy(Languages.byName()) { it.title })
            } }.onSuccess { apps = it; loadingApps = false; return }
            delay(1000)
        }
        loadingApps = false
    }

    private fun catalog(): List<Command> = (listOf(
        builtIn("calculator", R.string.calculator, R.string.commands_math_units_dates_time_zones, icon = "calculator", keywords = "math convert units temperature length weight percentages date time zone", alias = "calc"),
        builtIn("emoji", R.string.commands_search_emoji_symbols, R.string.commands_offline_emoji_flags_and_common_text_symbols, icon = "keyboard", keywords = "emoji smiley face unicode characters picker symbols"),
        builtIn("calculator-history", R.string.commands_calculator_history, R.string.commands_find_and_copy_answers_you_used_before, icon = "calculator", keywords = "math previous results past saved calculations"),
        builtIn("define", R.string.commands_define_word, R.string.commands_look_up_a_word_offline_or_type_define_and, icon = "book", keywords = "dictionary definition meaning synonym thesaurus lookup"),
        builtIn("new-note", R.string.create_a_note, R.string.commands_capture_a_thought_without_breaking_your_flow, icon = "note", keywords = "new note write markdown memo", alias = "note"),
        builtIn("note-window", R.string.commands_open_the_note_window, R.string.commands_write_in_a_separate_window_beside_your_other, icon = "note", keywords = "floating scratchpad split screen resize companion"),
        builtIn("search-notes", R.string.commands_search_notes, R.string.commands_find_a_note_by_its_name_or_text, icon = "note", keywords = "browse list markdown memo"),
        builtIn("deleted-notes", R.string.commands_recently_deleted_notes, R.string.commands_restore_a_note_or_erase_it_now, icon = "trash", keywords = "trash bin recover undelete removed markdown"),
        builtIn("import-notes", R.string.commands_import_notes, R.string.commands_add_markdown_and_text_files_to_your_notes, icon = "folder", keywords = "md markdown txt file open add"),
        builtIn("export-notes", R.string.commands_export_all_notes, R.string.commands_save_every_note_as_a_markdown_file_in_one, icon = "folder", keywords = "md markdown zip file share save"),
        builtIn("browse-files", R.string.commands_open_a_document, R.string.commands_browse_device_connected_storage, icon = "folder", keywords = "file document storage picker", alias = "files"),
        builtIn("search-files", R.string.search_files, R.string.commands_search_names_and_paths_in_folders_you_choose, icon = "folder", keywords = "file folder filename index find"),
        builtIn("search-folders", R.string.search_folders, R.string.commands_choose_refresh_and_manage_searchable_folders, icon = "folder", keywords = "directory scope grant index"),
        builtIn(MenuSearch.COMMAND, R.string.commands_search_app_actions, R.string.commands_find_and_press_a_control_in_the_app_behind, icon = "app", keywords = "menu bar items buttons controls frontmost screen"),
        builtIn("folder-add", R.string.commands_add_search_folder, R.string.commands_choose_a_folder_with_androids_system_picker, icon = "folder", keywords = "directory scope choose grant"),
        builtIn("new-link", R.string.create_a_quicklink, R.string.commands_turn_a_website_search_or_app_link_into_a, icon = "link", keywords = "new quicklink url custom bookmark", alias = "link"),
        builtIn("search-quicklinks", R.string.commands_search_quicklinks, R.string.commands_find_and_open_your_saved_links_files_and, icon = "link", keywords = "url bookmark library browse"),
        builtIn("new-snippet", R.string.create_a_snippet, R.string.commands_reusable_text_with_dates_arguments_and_other, icon = "snippet", keywords = "new snippet template text expand placeholder variable"),
        builtIn("search-snippets", R.string.commands_search_snippets, R.string.commands_find_fill_in_and_copy_your_saved_templates, icon = "snippet", keywords = "template text library browse"),
        builtIn("open-camera", R.string.commands_open_camera, R.string.commands_see_yourself_live_and_take_a_photo, icon = "camera", keywords = "photo picture selfie webcam mirror capture"),
        builtIn("new-custom-command", R.string.create_a_custom_command, R.string.commands_open_an_app_send_text_or_start_an_android, icon = "terminal", keywords = "new custom command automation intent shortcut action"),
        builtIn("search-custom-commands", R.string.commands_search_custom_commands, R.string.commands_run_edit_or_turn_on_your_saved_commands, icon = "terminal", keywords = "automation library browse intent"),
        builtIn("save-clip", R.string.commands_save_clipboard, R.string.commands_keep_the_text_or_image_you_just_copied, icon = "clipboard", keywords = "copy paste history save text image picture", alias = "clip"),
        builtIn("search-clips", R.string.commands_search_saved_clips, R.string.commands_find_text_links_images_and_colors_you_saved, icon = "clipboard", keywords = "clipboard history paste image link color browse"),
        builtIn("dictate", R.string.commands_dictate, R.string.commands_turn_speech_into_text_you_can_edit_copy_or, icon = "microphone", keywords = "dictation voice speech microphone transcribe talk speak"),
        builtIn("shortcuts", R.string.keyboard_shortcuts, R.string.commands_record_global_and_per_command_shortcuts, icon = "keyboard", keywords = "help hotkey keys ctrl space global configure bindings", alias = "keys"),
        builtIn("widgets", R.string.commands_manage_widgets, R.string.commands_choose_the_cards_shown_above_the_results, icon = "app", keywords = "cards clock weather memory network now playing row"),
        builtIn("settings", R.string.commands_android_settings, R.string.commands_open_device_settings, icon = "settings", keywords = "android system device configuration preferences", alias = "settings"),
        builtIn("app-settings", R.string.commands_droidcast_preferences, R.string.commands_global_shortcut_privacy_app_information, icon = "settings", keywords = "accessibility global keyboard permission setup", alias = "prefs"),
        builtIn("check-updates", R.string.commands_check_for_updates, R.string.commands_find_verify_and_install_a_newer_droidcast, icon = "command", keywords = "ota upgrade download version nightly"),
        builtIn("backup", R.string.backup_and_restore, R.string.commands_export_your_collections_or_preview_an_import, icon = "folder", keywords = "export import restore json data transfer"),
        builtIn("backup-export", R.string.commands_export_droidcast_backup, R.string.commands_choose_categories_and_save_a_json_backup, icon = "folder", keywords = "backup save collections"),
        builtIn("backup-import", R.string.commands_import_droidcast_backup, R.string.commands_preview_a_backup_before_applying_changes, icon = "folder", keywords = "backup restore collections tinycast raycast rayconfig")
    ) + ItemFileDocuments.commands() + aiCommands(ai) + CalendarCommands.catalog() + AppActions.commands() + SystemSettings.commands() + SystemActions.commands() + listOf(builtIn("extensions", R.string.commands_raycast_store, R.string.commands_find_install_manage_extensions, icon = "extension", keywords = "plugins addons marketplace extensions store", alias = "store")) + apps +
        extensions.installed.flatMap { extension -> extension.commands.map { cmd -> Command("ext:${extension.listing.id}/${cmd.name}", cmd.title, extensions.access[extension.listing.id].subtitles[cmd.name] ?: extension.listing.title, Kind.EXTENSION, "extension", "${extension.listing.title} ${cmd.description}", "${extension.listing.id}/${cmd.name}") } } +
        notes.map { Command(it.id, NoteTitles.shown(NoteTitles.display(it)), it.body.lineSequence().firstOrNull().orEmpty().ifBlank { tr(R.string.commands_empty_note) }, Kind.NOTE, "note", it.body, it.body) } +
        links.map(::quicklinkCommand) +
        clips.map { Command(it.id, it.title, "${ClipText.type(it.body).rowLabel} · ${if (PasteIntoApp.active(getApplication())) tr(R.string.commands_enter_to_paste) else tr(R.string.commands_enter_to_copy)}", Kind.CLIP, "clipboard", it.body, it.body) } +
        clipImages.items.map { it.command() } +
        snippets.map { Command(it.id, it.title, it.body.lineSequence().firstOrNull(String::isNotBlank).orEmpty().trim().take(200).ifEmpty { tr(R.string.commands_empty_snippet) }, Kind.SNIPPET, "snippet", "${it.alias} ${it.body}".trim(), it.body, keyword = it.alias) } +
        custom.commands() +
        files.map { Command(it.id, it.title, tr(R.string.commands_recent_document_permission_granted_by_you), Kind.FILE, "note", it.title, it.body) } +
        folderSearch.matches.map { it.command() } + folderSearch.retainedCommands(pins + aliases.keys)
    ).distinctBy { it.id }
    fun commands(): List<Command> = catalog().map { it.copy(alias = aliases[it.id] ?: it.alias) }
    internal fun settingsFileCommands(): List<Command> = catalog().filter { SettingsFileSchema.recordPath(it.id) != null }
    fun configurationCommands(): List<Command> = (commands() + folderSearch.configurationCommands().map { it.copy(alias = aliases[it.id] ?: it.alias) }).distinctBy { it.id }
    fun command(id: String): Command? = commands().firstOrNull { it.id == id } ?: folderSearch.command(id)?.let { it.copy(alias = aliases[id].orEmpty()) }

    fun shortcutTitle(id: String): String = if (id == ShortcutRules.PALETTE) tr(R.string.commands_show_or_hide_droidcast) else command(id)?.title ?: tr(R.string.commands_unavailable_command, id)
    private fun saveShortcuts(configuration: ShortcutConfiguration) {
        ShortcutRules.validate(configuration)
        PalettePreferences.write(prefs, "shortcuts", ShortcutCodec.encode(configuration).toString())
        shortcutConfiguration = configuration; shortcutError = null
    }
    fun setShortcut(target: String, chord: KeyChord?) {
        require(!backupBusy) { tr(R.string.commands_wait_for_backup_to_finish) }
        require(target == ShortcutRules.PALETTE || target in shortcutConfiguration.bindings || command(target) != null) { tr(R.string.commands_command_is_unavailable) }
        if (chord != null) {
            require(ShortcutRules.error(chord) == null) { ShortcutRules.error(chord)!! }
            val owner = shortcutConfiguration.bindings.entries.firstOrNull { it.key != target && ShortcutRules.overlaps(it.value, chord) }?.key
            require(owner == null) { tr(R.string.commands_already_assigned_to, shortcutTitle(owner!!)) }
        }
        saveShortcuts(ShortcutConfiguration(if (chord == null) shortcutConfiguration.bindings - target else shortcutConfiguration.bindings + (target to chord)))
    }
    fun resetShortcuts() { require(!backupBusy); saveShortcuts(ShortcutConfiguration()) }
    fun beginShortcutRecording(target: String) {
        require(target == ShortcutRules.PALETTE || target in shortcutConfiguration.bindings || command(target) != null) { tr(R.string.commands_command_is_unavailable) }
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
        recordingError = error ?: owner?.let { tr(R.string.commands_already_assigned_to, shortcutTitle(it)) }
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
    fun beginBackup() { backupFailure = null; backupDocument = null; lockedImport = null; dialog = "backup" }
    fun discardImport() { if (!backupBusy) { backupDocument = null; backupFailure = null; lockedImport = null; dialog = "backup" } }
    fun cancelImport() {
        val job = importJob ?: return
        // Released here, because a provider that never answers would hold these for as long as it likes.
        importJob = null; backupBusy = false
        job.cancel(); lockedImport = null; dialog = "backup"; message = tr(R.string.commands_import_cancelled)
    }
    fun prepareExport(ready: () -> Unit) {
        if (backupBusy) return
        noteDrafts.flush()
        val snapshot = backupSnapshot(); val selected = backupCategories.toSet()
        backupBusy = true; backupFailure = null
        viewModelScope.launch {
            try { pendingExport = withContext(Dispatchers.IO) { BackupCodec.encode(snapshot, selected) }; ready() }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { backupFailure = e.said() ?: KeptText(R.string.commands_could_not_prepare_backup) }
            finally { backupBusy = false }
        }
    }
    fun writeExport(uri: android.net.Uri?) {
        val text = pendingExport; pendingExport = null
        if (uri == null) { message = tr(R.string.commands_export_cancelled); return }
        if (text == null) { backupFailure = KeptText(R.string.commands_export_expired_please_try_again); return }
        backupBusy = true; backupFailure = null
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    requireNotNull(getApplication<Application>().contentResolver.openOutputStream(uri, "wt")) { tr(R.string.commands_cannot_write_this_document) }.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }
                message = tr(R.string.commands_backup_exported)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { backupFailure = e.said() ?: KeptText(R.string.commands_could_not_export_backup) }
            finally { backupBusy = false }
        }
    }
    fun readBackup(uri: android.net.Uri?, password: String? = null) = readImport(listOfNotNull(uri), password)
    /** Several files make one preview. Only a single one can be a backup. */
    internal fun readImport(uris: List<android.net.Uri>, password: String? = null) {
        if (uris.isEmpty()) { message = tr(R.string.commands_import_cancelled); return }
        if (backupBusy) return
        // The new operation replaces prior feedback, which could cover preview controls.
        message = null
        backupBusy = true; backupFailure = null; backupDocument = null
        val aliasOwners = commands().filter { it.alias.isNotEmpty() }.associate { it.alias to (it.id to it.title) }
        val job = viewModelScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            try {
                val icons = withContext(Dispatchers.IO) { ExtensionIcons.names(getApplication()) }
                val document = ForeignImport(ForeignImport::validateForBackup, aliasOwners::get, icons = icons).read(getApplication<Application>().contentResolver, uris, password)
                lockedImport = null; backupDocument = document; restoreCategories = document.categories; restorePolicy = RestorePolicy.MERGE; dialog = "backup-preview"
            } catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: PasswordNeeded) { lockedImport = uris.single(); backupFailure = e.said; dialog = "backup-password" }
            catch (e: Exception) { lockedImport = null; backupFailure = e.said() ?: KeptText(R.string.commands_could_not_read_backup); dialog = "backup" }
            // A cancelled import can end after the next one has started.
            finally { if (importJob === coroutineContext[kotlinx.coroutines.Job]) { backupBusy = false; importJob = null } }
        }
        importJob = job; job.start()
    }
    fun applyBackup() {
        if (backupBusy) return
        if (PalettePreferences.restoring) {
            backupFailure = KeptText(R.string.commands_a_backup_is_being_applied_in_another_window)
            return
        }
        noteDrafts.flush()
        val plan = runCatching { restorePlan() }.getOrElse { backupFailure = it.said(); return }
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
        backupBusy = true; backupFailure = null
        viewModelScope.launch {
            try {
                if (!PalettePreferences.restore(prefs, changes)) {
                    backupFailure = KeptText(R.string.commands_could_not_save_the_backup_check_available)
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

    internal val calculations = CalculatorMemo({ listOf(Languages.shown, Languages.device, NumberStyle.english, rates.loaded) }) {
        CalcClock(java.time.ZonedDateTime.now(), Languages.device.first(), android.text.format.DateFormat.is24HourFormat(getApplication()), ShownDateLabels(), NumberStyle.current, Currencies.of(Languages.device.first()), rates.loaded)
    }
    /** Gets the rates the calculator's answer to what is typed needs. */
    internal fun loadRates(force: Boolean = false) { calculations.answer(query)?.rates?.let { rates.refresh(it.feeds, force) } }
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
            .let { rows -> if (category != "All" || prefixKind != null) rows else links.filter { it.hidden }.mapTo(HashSet()) { it.id }.let { hidden -> rows.filter { it.id !in hidden } } }
        val result = rankResults(all, q)
        if (category == "All" && (prefixKind == null || prefixKind == Kind.NOTE)) LeadCards.add(result, query)
        // A keyword may start with one of those characters too, and typing it still has to find its snippet.
        val typed = query.trim()
        if (prefixKind != null && category in setOf("All", "Pinned") && typed.length > 1) result.addAll(0, commands()
            .filter { it.kind == Kind.SNIPPET && (category == "All" || it.id in pins) && it.keyword.startsWith(typed, true) }.sortedBy { it.keyword.length })
        if (filter == null && category != "Pinned") {
            val calculation = calculations.answer(q)
            // One answer only: the list needs every id once, and the calculator goes before a color or a currency.
            calculation?.let { result.removeAll { c -> c.id == "result" }; result.add(0, LeadCards.calculation(it, q, rates)) }
            all.firstOrNull { it.id == "define" }?.let { define ->
                val typed = q.trim()
                val term = wordToDefine(q, define) ?: return@let
                result.removeAll { it.id == define.id }
                // Something named exactly what was typed, such as a note called "Define scope", stays first.
                result.add(result.takeWhile { it.title.equals(typed, true) }.size, define.copy(title = tr(R.string.commands_define, term), payload = term))
            }
            val word = q.substringBefore(' ')
            all.firstOrNull { it.kind == Kind.LINK && it.alias.isNotBlank() && it.alias.equals(word, true) && q.contains(' ') }?.let {
                result.removeAll { c -> c.id == it.id }
                // Only a search is announced as one. A link with other fields shows just what goes into it.
                result.add(0, it.copy(subtitle = if ("{query}" in it.payload) tr(R.string.commands_search_for, q.substringAfter(' ')) else q.substringAfter(' '), payload = it.payload.replace("{query}", android.net.Uri.encode(q.substringAfter(' '))), argument = q.substringAfter(' ')))
            }
            // Money is a search as often as a sum.
            val searches = q.isNotBlank() && (calculation == null || calculation.rates != null) && !q.startsWith('=')
            if (searches) result.add(Command("web", tr(R.string.commands_search_the_web), q, icon = "search", payload = "https://www.google.com/search?q=${android.net.Uri.encode(q)}"))
            if (searches) result.addAll(QuicklinkFallbacks.rows(textQuicklinks, q, pins))
        }
        return if(q.isBlank()) listOfNotNull(calendar.card.takeIf { filter == null && category == "All" }?.let(::row)) + result.sortedWith(compareBy<Command> { if(it.id in pins) 0 else if(ExtensionDrafts.isRow(it.id)) 1 else 2 }.thenBy { if(it.id in pins) -1 else it.kind.ordinal }) else result
    }

    fun search(value: String) { query = value; selected = 0; widgets.selected = null; syncFileSearch() }
    internal fun calculatorSelection(command: Command?) = CalculatorSelection(query, category, selected,
        calculatorSelectionRevision, focusEpoch, dialog, command, NumberStyle.current)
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
        try { extensions.install(listing); message = tr(R.string.commands_installed, listing.title) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { extensions.failure = storeProblem(e) ?: KeptText(R.string.commands_installation_failed) }
    } }
    fun uninstallExtension(extension: InstalledExtension) { viewModelScope.launch {
        try { extensions.uninstall(extension) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (e: Throwable) { extensions.failure = e.said() ?: KeptText(R.string.commands_uninstallation_failed) }
    } }
    internal fun resetExtensionAccess(extension: InstalledExtension) { viewModelScope.launch {
        val given = extensions.access[extension.listing.id]
        val ended = when {
            given.signedIn && given.apps -> R.string.commands_is_signed_out_and_no_longer_sees_your_apps
            given.signedIn -> R.string.commands_is_signed_out
            else -> R.string.commands_no_longer_sees_your_app_list
        }
        try { extensions.access.reset(extension.listing.id); message = tr(ended, extension.listing.title) }
        catch (e: kotlinx.coroutines.CancellationException) { throw e }
        catch (_: Exception) { extensions.failure = KeptText(R.string.commands_could_not_take_back_what_was_given, extension.listing.title) }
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
        require(alias.isEmpty() || Regex("[a-z][a-z0-9_-]{0,23}").matches(alias)) { tr(R.string.commands_use_one_word_letters_numbers_or) }
        require(alias.isEmpty() || !aliasInUse(id, alias, catalog(), aliases)) { tr(R.string.commands_that_alias_is_already_in_use) }
        aliases = aliases + (id to alias)
        PalettePreferences.write(prefs, "aliases", JSONObject(aliases).toString())
    }

    internal fun saveEditor(draft: PaletteEditorDraft) {
        require(ownsEditorDraft(draft)) { tr(R.string.commands_reopen_this_editor_to_save_your_changes) }
        val kind = when (draft.identity.kind) { "note" -> "notes"; "link" -> "links"; "snippet" -> "snippets"; else -> "clips" }
        val id = draft.identity.item?.takeIf { it.isNotEmpty() }
        var alias: String? = draft.alias
        if (kind == "links" && id != null) {
            val link = requireNotNull(links.find { it.id == id }) { tr(R.string.commands_this_quicklink_was_removed) }
            val currentAlias = aliases[id] ?: link.alias
            if (draft.alias == draft.initialAlias) alias = null
            else require(currentAlias == draft.initialAlias || currentAlias == draft.alias) {
                tr(R.string.commands_the_alias_changed_in_settings_reopen_the)
            }
        }
        val saved = saveItem(kind, draft.title, draft.quicklink?.body(draft.body) ?: draft.body, alias, id, draft.quicklink)
        if (draft.quicklink != null) quicklinkFileSaved(saved, draft.quicklink.chosen.takeIf { draft.quicklink.file != null })
    }
    /** Keeps access to a file chosen for a quicklink, and gives up access nothing uses any more. */
    private fun quicklinkFileSaved(id: String, uri: String?) {
        if (uri != null) {
            quicklinkFiles.put(links.first { it.id == id }, uri)
            acquireRecentDocumentGrant(android.net.Uri.parse(uri), tr(R.string.commands_access_to_this_item_could_not_be_saved_edit))
        }
        RecentDocumentGrants.referencesChanged()
        retryRecentDocumentCleanup()
    }
    internal fun saveQuicklinkFile(item: SavedItem, file: QuicklinkFile, uri: String) {
        quicklinkFileSaved(saveItem("links", item.title, file.body, null, item.id), uri)
    }
    internal fun duplicateQuicklink(id: String) {
        val item = links.firstOrNull { it.id == id } ?: return
        val copy = saveItem("links", "${item.title} copy", item.body, "", null, QuicklinkDraft(item.body, item.icon, item.hidden))
        quicklinkFiles.address(item)?.let { quicklinkFiles.put(links.first { it.id == copy }, it) }
        message = tr(R.string.commands_quicklink_duplicated)
    }

    internal fun setQuicklinkHidden(id: String, hidden: Boolean) {
        val item = links.firstOrNull { it.id == id } ?: return
        val next = links.map { if (it.id == id) it.copy(hidden = hidden) else it }
        write("links", next); links = next
        message = tr(if (hidden) R.string.itemfiles_is_now_only_in_quicklinks else R.string.itemfiles_is_in_main_search_again, item.title)
    }

    fun save(kind: String, title: String, body: String, alias: String = "", id: String? = null): String =
        saveItem(kind, title, body, alias, id)

    private fun saveItem(kind: String, title: String, body: String, alias: String?, id: String?, look: QuicklinkDraft? = null): String {
        // An untouched alias in an existing link editor preserves both portable fields.
        val embeddedAlias = alias?.trim() ?: links.first { it.id == id }.alias
        val before = if (kind == "links" && look == null) links.firstOrNull { it.id == id } else null
        val item = SavedItem(id ?: "$kind:${UUID.randomUUID()}", title.trim(), body, embeddedAlias, look?.icon ?: before?.icon.orEmpty(), look?.hidden ?: (before?.hidden == true))
        require(item.title.isNotEmpty()) { tr(R.string.commands_give_it_a_name_first) }
        if (kind == "links") {
            LinkTarget.parse(body)
            require(body.length <= LinkTarget.MAX_LENGTH) { LinkTarget.TOO_LONG }
            if (alias != null && alias.isNotBlank()) {
                require(Regex("[a-z][a-z0-9_-]{0,23}").matches(alias)) { tr(R.string.commands_alias_must_be_one_lowercase_word) }
                val commands = catalog()
                require(!aliasInUse(id, alias, commands, aliases)) { tr(R.string.commands_that_alias_is_already_in_use) }
                PalettePreferences.rollbackAliases?.let { rollback ->
                    require(!aliasInUse(id, alias, commands, rollback)) { tr(R.string.commands_that_alias_is_in_use_until_the_backup) }
                }
            }
        }
        if (kind == "snippets") SnippetRules.validate(item)
        if (kind == "clips") ClipText.validate(item)
        if (kind == "notes") NoteRules.validate(item, notes)
        val old = when (kind) { "notes" -> notes; "links" -> links; "clips" -> clips; "snippets" -> snippets; else -> read("files") }
        val next = listOf(item) + old.filter { it.id != item.id }
        if (kind == "clips") require(next.size <= ClipText.MAX_COUNT) { tr(R.string.commands_delete_a_saved_clip_first_droidcast_keeps_up, ClipText.MAX_COUNT) }
        if (kind == "snippets") require(next.size <= SnippetRules.MAX_COUNT) { tr(R.string.commands_delete_a_snippet_first_droidcast_keeps_up_to, SnippetRules.MAX_COUNT) }
        if (kind == "links" && alias != null) {
            PalettePreferences.writeLinkAlias(prefs, encodeItems(next), aliases, item.id)
        } else write(kind, next)
        when (kind) { "notes" -> notes = next; "links" -> links = next; "clips" -> clips = next; "snippets" -> snippets = next; else -> files = next }
        return item.id
    }
    internal fun addNotes(items: List<SavedItem>) { val next = items + notes; write("notes", next); notes = next }
    fun delete(id: String) {
        if (PalettePreferences.restoring && custom.items.any { it.id == id }) { message = tr(R.string.custom_wait_for_the_backup_to_finish); return }
        custom.remove(id)
        clipImages.delete(id)
        listOf("notes", "links", "clips", "snippets", "files").forEach { key ->
            val old = read(key)
            val next = old.filter { it.id != id }
            if (next.size == old.size) return@forEach
            write(key, next)
            if (key == "files") {
                message = tr(R.string.commands_removed_from_recent_files_your_original_file)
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
    internal fun acquireRecentDocumentGrant(uri: android.net.Uri, failure: String = tr(R.string.commands_document_access_could_not_be_saved_choose)) {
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
            catch (_: Exception) { message = tr(R.string.commands_document_permission_cleanup_is_pending) }
        }
    }
    private fun read(key: String): List<SavedItem> = if (key == NoteStorage.KEY) NoteStorage.readOrNull(prefs).orEmpty() else runCatching {
        val raw = prefs.getString(key, "[]")!!
        parsedCollections[key]?.takeIf { it.first == raw }?.let { return it.second }
        val array = JSONArray(raw)
        (0 until array.length()).map { array.getJSONObject(it).let { o -> SavedItem(o.getString("id"), o.getString("title"), o.getString("body"), o.optString("alias"), o.optString("icon"), o.optBoolean("hidden")) } }
            .also { parsedCollections[key] = raw to it }
    }.getOrDefault(emptyList())
    private fun write(key: String, items: List<SavedItem>) {
        if (key == "files") RecentDocumentGrants.referencesChanged()
        PalettePreferences.write(prefs, key, encodeItems(items))
    }
    private fun encodeItems(items: List<SavedItem>): String {
        val array = JSONArray()
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("body", it.body).put("alias", it.alias).putLook(it, true)) }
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
