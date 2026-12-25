package dev.tinycast.android

import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.PersistableBundle
import android.provider.Settings
import android.view.KeyEvent
import android.view.KeyboardShortcutGroup
import android.view.KeyboardShortcutInfo
import android.view.Menu
import android.view.WindowManager
import android.hardware.input.InputManager
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.lifecycleScope
import dev.tinycast.android.extensions.ExtensionSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class MainActivity : LocalizedActivity(), InputManager.InputDeviceListener {
    val store: PaletteStore by viewModels()
    var shortcutEnabled by mutableStateOf(false)
    private val customCommands by lazy { CustomCommandRunner(this) }
    private val modifierShortcuts = ModifierShortcutObserver()
    private val calendar = CalendarActions(this)
    private var documentNameJob: Job? = null
    private var documentOpenJob: Job? = null
    private val documentReader by lazy { DocumentProviderQueries(applicationContext.contentResolver) }
    private val noteDocuments = NoteDocuments(this) { store }
    private val itemFiles = ItemFileDocuments(this) { store }
    private fun cancelDocumentOpen() { documentOpenJob?.cancel(); documentOpenJob = null; calendar.cancelJoin() }
    private val createBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { store.writeExport(it) }
    private val importBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { store.readBackup(it) }
    private val openDocument = registerForActivityResult(ActivityResultContracts.OpenDocument()) { rememberDocument(it) }
    private val browseIndexedFolder = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) rememberDocument(result.data?.data)
    }
    internal fun rememberDocument(uri: Uri?, reader: RecentDocumentReader = documentReader) {
        if (uri == null) return
        documentNameJob?.cancel()
        val existing = store.files.firstOrNull { it.body == uri.toString() }
        // Track the granted URI immediately. A cancelled metadata lookup must not
        // leave an untracked permission or discard the user's selected document.
        val id = store.save("files", existing?.title ?: "Document", uri.toString(), id = existing?.id)
        store.message = tr(R.string.commands_document_added_to_recent_files)
        store.acquireRecentDocumentGrant(uri)
        documentNameJob = lifecycleScope.launch {
            try {
                val title = reader.displayName(uri)
                // Do not resurrect a reference removed while its provider was busy.
                store.files.firstOrNull { it.id == id && it.body == uri.toString() }?.let { saved ->
                    if (title != null) store.save("files", title, saved.body, saved.alias, saved.id)
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { store.message = tr(R.string.commands_document_saved_its_name_could_not_be_read) }
        }
    }
    internal fun openRecentDocument(command: Command, reader: RecentDocumentReader = documentReader) {
        cancelDocumentOpen()
        val uri = Uri.parse(command.payload)
        val query = store.query; val category = store.category; val route = store.dialog; val epoch = store.focusEpoch
        val indexed = command.id.startsWith("files:index:")
        val searchRevision = store.folderSearch.navigationRevision
        fun current() = store.query == query && store.category == category && store.dialog == route &&
            store.focusEpoch == epoch && !isFinishing && window.decorView.hasWindowFocus() &&
            (!indexed || (store.folderSearch.navigationRevision == searchRevision &&
                store.folderSearch.command(command.id)?.payload == command.payload))
        documentOpenJob = lifecycleScope.launch {
            try {
                val type = if (indexed) documentReader.indexedMimeType(uri) else reader.mimeType(uri) ?: "*/*"
                if (!current()) return@launch
                if (type == android.provider.DocumentsContract.Document.MIME_TYPE_DIR) {
                    browseFolder(uri)
                } else {
                    open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, type)
                        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: DocumentProviderTimeout) {
                if (current()) store.message = tr(R.string.commands_storage_provider_timed_out_select_the)
            }
            catch (_: Exception) {
                if (current()) store.message = if (indexed) tr(R.string.commands_item_unavailable_refresh_the_index_in_search)
                    else tr(R.string.commands_document_access_expired_choose_it_again_with)
            }
        }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!ShortcutRuntime.paletteOpening()) { finish(); return }
        getSystemService(InputManager::class.java).registerInputDeviceListener(this, null)
        Appearance.follow(this, R.style.AppTheme, R.style.AppTheme_Light)
        fitKeyboard(resources.configuration)
        if (savedInstanceState == null) receive(intent)
        else if (store.textReview != null || savedInstanceState.getBoolean("text-review-active")) {
            store.expireTextReview(store.textReview?.origin ?: if (savedInstanceState.getBoolean("text-review-shared")) TextInputOrigin.SHARE else TextInputOrigin.SELECTION)
            scrubTextIntent(intent)
        } else if (isTextIntent(intent)) scrubTextIntent(intent)
        if (savedInstanceState?.getBoolean("clip-image-new") == true && store.clipImage == null) store.message = tr(R.string.commands_the_image_was_not_saved_share_or_copy_it)
        savedInstanceState?.getString("note")?.takeIf { store.dialog == null && store.textReview == null }?.let { id ->
            // A restore in Settings can have removed the note meanwhile. An empty new one in its place would only confuse.
            if (savedInstanceState.getBoolean("note-saved") && store.notes.none { it.id == id }) return@let
            store.editing = store.notes.firstOrNull { it.id == id } ?: SavedItem(id, "", ""); store.dialog = "note"
        }
        calendar.start()
        setContent {
            val windowFocused = LocalWindowInfo.current.isWindowFocused
            LaunchedEffect(store.pendingShortcut, store.loading, store.folderSearch.loading, windowFocused) {
                val request = store.pendingShortcut ?: return@LaunchedEffect
                if (store.loading || store.folderSearch.loading) return@LaunchedEffect
                if (!ShortcutRuntime.requests.isFresh(request) || store.shortcutConfiguration.bindings[request.target] != request.chord) {
                    store.pendingShortcut = null
                    store.message = tr(R.string.commands_shortcut_changed_or_expired_try_again)
                    return@LaunchedEffect
                }
                val command = store.command(request.target)
                // A resumed palette may still be waiting for its window. Starting
                // the MIME lookup here can discard a valid file launch at its focus check,
                // and Android hides the clipboard from a template until the window has focus.
                // Joining a meeting checks focus the same way once the calendar is read.
                if ((command?.kind in setOf(Kind.FILE, Kind.SNIPPET, Kind.LINK, Kind.CUSTOM) || command?.id in setOf("save-clip", CalendarCommands.JOIN_NEXT)) && !windowFocused) return@LaunchedEffect
                store.pendingShortcut = null
                if (command != null) execute(command)
                else store.message = tr(R.string.commands_this_shortcuts_command_is_unavailable_clear)
            }
            InterfaceScale { TinycastApp(store, shortcutEnabled, ::execute, ::copyText, ::enableShortcut, { finish() }, { target, chord -> ShortcutRuntime.dispatch(this, target, chord) }) }
        }
    }
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Appearance.systemChanged(newConfig)
        fitKeyboard(newConfig)
    }
    /** A large screen opens without the on-screen keyboard. */
    private fun fitKeyboard(configuration: Configuration) = window.setSoftInputMode(
        (window.attributes.softInputMode and WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE.inv()) or
            if (configuration.smallestScreenWidthDp >= 600) WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN else WindowManager.LayoutParams.SOFT_INPUT_STATE_UNSPECIFIED)
    override fun onStart() {
        // Still the app behind: the palette has no window on screen yet.
        if (store.pasteTarget == null) store.pasteTarget = PasteIntoApp.windowInFront(this)
        super.onStart()
    }
    override fun onResume() {
        super.onResume()
        ShortcutRuntime.resumed(this)
        store.folderSearch.revalidate()
        SettingsFile.get(this).resumed(store)
        resumeAppAccess()
        if (store.dialog == "updates") store.updates.refresh()
        if (store.dialog == null) store.calculations.refresh()
        if (store.dialog == null) store.rates.recheck()
        shortcutEnabled = KeyboardServiceConsent.read(this) == KeyboardConsent.APPROVED
    }
    override fun onPause() {
        if (!isChangingConfigurations) store.dictation.leave()
        store.pendingShortcut = null
        cancelDocumentOpen()
        modifierShortcuts.clear()
        store.clearModifierRecording()
        ShortcutRuntime.paused(this)
        super.onPause()
    }
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) { modifierShortcuts.clear(); store.clearModifierRecording() }
    }
    @android.annotation.SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            val connection = ShortcutRuntime.keyboardConnection
            // The connected service owns taps globally, including this window.
            // Modifier pairs continue to Android unchanged; never consume only UP.
            val tap = modifierShortcuts.handle(event.asShortcutInput(), store.shortcutConfiguration.byChord,
                !connection.connected && window.decorView.hasWindowFocus() && !isFinishing &&
                    !store.backupBusy && !store.paletteMenuOpen && ShortcutRuntime.recordingOwner == null, connection.epoch, ShortcutRuntime.recordingEpoch)
            tap?.let { (target, binding) -> ShortcutRuntime.dispatch(this, target, binding) }
        }
        return super.dispatchKeyEvent(event)
    }
    override fun onInputDeviceAdded(deviceId: Int) = Unit
    override fun onInputDeviceChanged(deviceId: Int) { modifierShortcuts.clear(); store.clearModifierRecording() }
    override fun onInputDeviceRemoved(deviceId: Int) { modifierShortcuts.clear(); store.clearModifierRecording() }
    override fun onDestroy() { if (isFinishing) store.clearTextReview(); getSystemService(InputManager::class.java).unregisterInputDeviceListener(this); super.onDestroy() }
    override fun onSaveInstanceState(outState: Bundle) {
        // Only the expiry marker survives; never the preview or approved text.
        outState.putBoolean("text-review-active", store.textReview != null)
        outState.putBoolean("text-review-shared", store.textReview?.origin == TextInputOrigin.SHARE)
        outState.putBoolean("clip-image-new", store.clipImage?.mode == ClipImageSession.Mode.NEW)
        // Reopens the note after process death. Its text comes from the saved draft, not this bundle.
        if (store.dialog == "note") outState.run { putString("note", store.editing?.id.orEmpty()); putBoolean("note-saved", store.notes.any { it.id == store.editing?.id }) }
        super.onSaveInstanceState(outState)
    }
    // Not onPause for links: Android 8 and 9 briefly resume and pause a waiting palette when one reaches it.
    override fun onStop() { if (!isChangingConfigurations) { MenuSearch.paletteStopped(); store.pasteTarget = null; store.openedByLink = false; store.cancelShortcutRecording(); store.commandLinks.request = null }; super.onStop() }
    fun acceptShortcut(token: String?, toggleExisting: Boolean = false) {
        val request = ShortcutRuntime.requests.consume(token)
        cancelDocumentOpen()
        if (request == null || !ShortcutRuntime.requests.isFresh(request) || store.shortcutConfiguration.bindings[request.target] != request.chord) { store.message = tr(R.string.commands_shortcut_changed_or_expired_try_again); return }
        if (store.backupBusy || ShortcutRuntime.recordingOwner != null) { store.message = tr(R.string.commands_finish_the_current_operation_before_running); return }
        store.pendingShortcut = null
        store.commandLinks.clear()
        // On the open Dictate screen its own shortcut starts and stops, and keeps the text.
        if (request.target == "dictate" && store.dialog == "dictate") { store.dictation.run { if (busy) stop() else requestStart?.invoke() }; return }
        TextReviewOwnership.revoke()
        if (request.target == ShortcutRules.PALETTE) { if (toggleExisting) finish() else store.reset() }
        else if (toggleExisting && request.target == "calculator" && store.dialog == null && store.category == "All" && store.query.trimStart().startsWith("=")) finish()
        else { store.reset(); store.pendingShortcut = request }
    }
    public override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // Coming back from the browser, or from a code app, must not close the command that is signing in.
        if (intent.action == ExtensionSignIn.RETURN || ExtensionSignIn.waiting && onlyOpens(intent)) return
        if (intent.action == MenuSearch.SHOW) { receive(intent); return }
        cancelDocumentOpen()
        modifierShortcuts.clear(); store.clearModifierRecording()
        if (store.backupBusy) {
            TextReviewOwnership.revoke()
            store.clearTextReview()
            if (isTextIntent(intent)) scrubTextIntent(intent)
            store.message = tr(R.string.commands_backup_in_progress_please_try_again_when_it); return
        }
        store.pendingShortcut = null
        val link = CommandLinks.isLink(intent)
        if (!link) store.commandLinks.clear()
        if (!isTextIntent(intent) && !link) store.reset()
        receive(intent)
    }
    /** The app icon, the Quick Settings tile, the assistant gesture and the palette's own keyboard shortcut. */
    private fun onlyOpens(value: Intent) = value.action in listOf(null, Intent.ACTION_MAIN, Intent.ACTION_ASSIST) ||
        value.action == ShortcutRuntime.ACTION && ShortcutRuntime.requests.opensPalette(value.getStringExtra(ShortcutRuntime.TOKEN))
    private fun isTextIntent(value: Intent) = value.action in listOf(Intent.ACTION_SEND, Intent.ACTION_PROCESS_TEXT) && !AiFiles.isShare(value) && !isImageShare(value)
    private fun scrubTextIntent(value: Intent) {
        // Keep neither extras nor ClipData on this Activity's retained intent.
        runCatching { value.removeExtra(Intent.EXTRA_TEXT); value.removeExtra(Intent.EXTRA_PROCESS_TEXT); value.clipData = null }
        setIntent(Intent(this, MainActivity::class.java).setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER))
    }
    private fun receive(intent: Intent) {
        // Both share targets take images. The one the user picked decides.
        if (AiFiles.isShare(intent)) { TextReviewOwnership.revoke(); store.receiveAiShare(intent); scrubTextIntent(intent); return }
        if (isImageShare(intent)) { receiveImageShare(intent); return }
        if (!isTextIntent(intent)) TextReviewOwnership.revoke()
        if (isTextIntent(intent) && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) {
            TextReviewOwnership.revoke()
            store.expireTextReview(if (intent.action == Intent.ACTION_SEND) TextInputOrigin.SHARE else TextInputOrigin.SELECTION)
            scrubTextIntent(intent)
            return
        }
        if (store.commandLinks.receive(store, intent)) { store.openedByLink = true; scrubTextIntent(intent); return }
        if (intent.action == MenuSearch.SHOW) { MenuSearch.returned(); store.dialog = MenuSearch.COMMAND; return }
        if (intent.action == "dev.droidcast.SHOW_FILES") { store.filter("Files"); return }
        if (intent.action == ShortcutRuntime.ACTION) { acceptShortcut(intent.getStringExtra(ShortcutRuntime.TOKEN)); return }
        if (isTextIntent(intent)) {
            val origin = if (intent.action == Intent.ACTION_PROCESS_TEXT) TextInputOrigin.SELECTION else TextInputOrigin.SHARE
            try {
                store.receiveTextReview(origin) {
                    if (intent.type?.substringBefore(';')?.trim()?.equals("text/plain", true) != true)
                        throw TextInputRejected(TextInputProblem.INVALID_TYPE)
                    @Suppress("DEPRECATION") val extras = intent.extras
                    @Suppress("DEPRECATION") val raw = extras?.get(if (origin == TextInputOrigin.SELECTION) Intent.EXTRA_PROCESS_TEXT else Intent.EXTRA_TEXT)
                    @Suppress("DEPRECATION") val flag = extras?.get(Intent.EXTRA_PROCESS_TEXT_READONLY)
                    if (origin == TextInputOrigin.SELECTION && flag != null && flag !is Boolean)
                        throw TextInputRejected(TextInputProblem.INVALID_TYPE)
                    TextIntentPayload(raw, origin == TextInputOrigin.SHARE || flag as? Boolean != false)
                }
            } finally { scrubTextIntent(intent) }
        }
    }
    override fun onProvideKeyboardShortcuts(data: MutableList<KeyboardShortcutGroup>?, menu: Menu?, deviceId: Int) {
        data?.add(KeyboardShortcutGroup("Droidcast", listOf(
            KeyboardShortcutInfo(tr(R.string.commands_focus_search), KeyEvent.KEYCODE_L, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(tr(R.string.actions), KeyEvent.KEYCODE_K, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(tr(R.string.commands_new_note), KeyEvent.KEYCODE_N, KeyEvent.META_CTRL_ON),
            KeyboardShortcutInfo(tr(R.string.commands_pin_or_unpin), KeyEvent.KEYCODE_D, KeyEvent.META_CTRL_ON)
        )))
        val titles = store.commands().associate { it.id to it.title } + (ShortcutRules.PALETTE to tr(R.string.commands_show_or_hide_droidcast))
        val bindings = store.shortcutConfiguration.bindings.entries.filter { it.value.trigger == ShortcutTrigger.CHORD }.take(50)
            .map { (id, chord) -> KeyboardShortcutInfo(titles[id] ?: tr(R.string.commands_unavailable_command, id), chord.keyCode, chord.nativeModifiers()) }
        if (bindings.isNotEmpty()) data?.add(KeyboardShortcutGroup(if (store.shortcutConfiguration.bindings.size > 50) tr(R.string.commands_configured_shortcuts_first_50) else tr(R.string.commands_configured_shortcuts), bindings))
        super.onProvideKeyboardShortcuts(data, menu, deviceId)
    }
    /** Uses a snippet that needs no input; otherwise opens its fields and preview. */
    private fun openSnippet(id: String, preview: Boolean, paste: Boolean = PasteIntoApp.active(this)) {
        val item = store.snippets.firstOrNull { it.id == id } ?: run { store.message = tr(R.string.commands_this_snippet_was_removed); return }
        val session = SnippetSession(item, store.snippets, SnippetSession.capture(this, store.clips), paste = paste)
        val expansion = session.expansion
        if (!preview && !session.asksForInput && expansion is SnippetExpansion.Ready) { if (paste) pasteText(expansion.text, session.isSensitive) else copyText(expansion.text, session.isSensitive); return }
        fillIn(session)
    }
    private fun fillIn(session: SnippetSession) {
        store.snippetSession = session
        store.focusEpoch++
        store.dialog = "snippet-fill"
    }
    /** Opens a quicklink that needs no input; otherwise asks for its values first. */
    private fun openLink(command: Command, defaultApp: Boolean = false) {
        val item = store.links.firstOrNull { it.id == QuicklinkFallbacks.linkId(command.id) } ?: run { store.message = tr(R.string.commands_this_quicklink_was_removed); return }
        QuicklinkFile.parse(item.body)?.let { openLinkFile(item, it, defaultApp); return }
        val session = SnippetSession(item, emptyList(), SnippetSession.capture(this, store.clips), link = true, typed = command.argument)
        session.defaultApp = defaultApp
        when (store.quicklinkArguments.next(store, session, ArgumentPlacement.of(resources.configuration))) {
            QuicklinkArguments.Step.OPEN -> openTarget(item, (session.expansion as SnippetExpansion.Ready).text, session.defaultApp)
            QuicklinkArguments.Step.ASK -> Unit
            QuicklinkArguments.Step.FILL -> fillIn(session)
        }
    }
    private fun openTarget(item: SavedItem, link: String, defaultApp: Boolean) {
        val target = LinkTarget.parse(link).let { if (defaultApp) it.inDefaultApp() else it }
        if (open(target.intent(), target.unavailable)) store.used(item.id)
        else if (target.app != null) showProblem(QuicklinkProblem(item, target.app, link))
    }
    private fun showProblem(problem: QuicklinkProblem) { store.message = null; store.quicklinkProblem = problem; store.dialog = "link-problem" }
    private fun openLinkFile(item: SavedItem, file: QuicklinkFile, defaultApp: Boolean) {
        cancelDocumentOpen()
        fun place() = listOf(store.query, store.category, store.dialog, store.focusEpoch)
        val asked = place()
        documentOpenJob = lifecycleScope.launch {
            val found = store.quicklinkFiles.find(item, file.folder, documentReader)
            if (place() != asked || isFinishing) return@launch
            val app = file.app.takeUnless { defaultApp }
            when (found) {
                QuicklinkFiles.Found.Busy -> store.message = tr(R.string.commands_storage_provider_timed_out_open_the)
                QuicklinkFiles.Found.Lost, QuicklinkFiles.Found.NeverChosen ->
                    showProblem(QuicklinkProblem(item, neverChosen = found is QuicklinkFiles.Found.NeverChosen))
                is QuicklinkFiles.Found.Ready -> if (file.folder) { store.used(item.id); browseFolder(found.uri) }
                    else if (open(Intent(Intent.ACTION_VIEW).setDataAndType(found.uri, found.type).setPackage(app)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_CLEAR_TOP), tr(R.string.commands_no_app_on_this_device_opens_this_kind_of))) store.used(item.id)
                    else if (app != null) showProblem(QuicklinkProblem(item, app))
            }
        }
    }
    private fun openInDefaultApp(command: Command) {
        val problem = store.quicklinkProblem
        when {
            command.payload.isNotEmpty() -> openLink(command.copy(id = command.payload), defaultApp = true)
            problem == null || isFinishing -> Unit
            problem.link != null -> openTarget(problem.item, problem.link, defaultApp = true)
            else -> QuicklinkFile.parse(problem.item.body)?.let { openLinkFile(problem.item, it, defaultApp = true) }
        }
    }
    private fun browseFolder(uri: Uri) = browseIndexedFolder.launch(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
        .putExtra(android.provider.DocumentsContract.EXTRA_INITIAL_URI, uri))
    private fun enableShortcut() { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    fun copyText(text: String, sensitive: Boolean = false) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("Droidcast", text).apply {
            if (sensitive) description.extras = PersistableBundle().apply { putBoolean(CLIP_IS_SENSITIVE, true) }
        })
        store.message = tr(R.string.copied_to_clipboard)
    }
    /** Copies, closes the palette and pastes into the app behind it. Only copies while pasting is off. */
    fun pasteText(text: String, sensitive: Boolean = false) {
        // A second Enter can arrive while the palette is closing.
        if (isFinishing) return
        copyText(text, sensitive)
        if (!PasteIntoApp.active(this)) return
        val target = store.pasteTarget
        if (target == null) { store.message = tr(R.string.commands_copied_droidcast_could_not_tell_which_app_is); return }
        finish()
        PasteIntoApp.start(applicationContext, target.window)
    }
    /** The Copy action, for when Enter pastes. */
    private fun copyItem(id: String) {
        store.used(id)
        store.clips.firstOrNull { it.id == id }?.let { copyText(it.body) } ?: openSnippet(id, preview = false, paste = false)
    }
    internal fun open(intent: Intent, unavailableMessage: String = tr(R.string.commands_no_available_app_can_open_this_item)): Boolean {
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            store.closing = true
            finish()
            return true
        } catch (_: ActivityNotFoundException) {
            store.message = unavailableMessage
        } catch (_: SecurityException) {
            store.message = unavailableMessage
        }
        return false
    }
    fun openSystemSettings(destination: SettingsDestination) = open(destination.intent(packageName), tr(R.string.commands_this_device_cant_open, destination.title))
    private fun openSettings(page: String = "general", command: String? = null, editor: String = "", operation: String? = null) {
        if (store.backupBusy) return
        startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", page).putExtra("command", command)
            .putExtra("editor", editor).putExtra("operation", operation).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        store.closing = true
        finish()
    }
    fun execute(command: Command) {
        if (store.backupBusy || store.textReview != null) return
        store.pendingShortcut = null
        // A notice about the last command must not cover the controls this one opens.
        store.message = null
        TextReviewOwnership.revoke()
        cancelDocumentOpen()
        if (executeFile(command)) return
        if (noteDocuments.run(command) || itemFiles.run(command)) return
        if (executeClip(command)) return
        if (runAppCommand(command)) return
        if (command.kind !in setOf(Kind.LINK, Kind.CUSTOM) && command.id !in setOf("custom-command-run", "backup", "backup-export", "backup-import", "backup-write", "backup-read", "snippet-preview", PasteIntoApp.COPY, "link-fill", "link-open", "link-default-app")) store.used(command.id)
        if (calendar.run(command)) return
        if (command.kind == Kind.COMMAND) {
            SystemSettings.find(command.id)?.let { openSystemSettings(it); return }
            SystemActions.find(command.id)?.let { SystemActions.run(this, it); return }
        }
        store.calculatorHistory.record(command)
        when (command.kind) {
            Kind.CALC -> if (command.payload.isEmpty()) LeadCards.retry(store.query, store.rates) else copyText(command.payload)
            Kind.CLIP -> pasteText(command.payload)
            Kind.APP -> openApp(command)
            Kind.NOTE -> { store.editing = store.notes.firstOrNull { it.id == command.id }; store.dialog = "note" }
            Kind.LINK -> if (!isFinishing) openLink(command)
            Kind.SNIPPET -> openSnippet(command.id, preview = false)
            Kind.CUSTOM -> customCommands.open(command.id)
            Kind.FILE -> openRecentDocument(command)
            Kind.EVENT -> Unit // Handled by CalendarActions above.
            Kind.EXTENSION -> {
                val parts = command.payload.split('/', limit = 2)
                val extension = store.extensions.installed.firstOrNull { it.listing.id == parts[0] }
                val entry = extension?.commands?.firstOrNull { it.name == parts.getOrNull(1) }
                if (extension != null && entry != null) store.openExtension(extension, entry, draft = dev.tinycast.android.extensions.ExtensionDrafts.isRow(command.id)) else store.message = tr(R.string.commands_this_extension_is_no_longer_installed)
            }
            Kind.COMMAND -> if (!store.runAiCommand(command.id, asked = true)) when (command.id) {
                "check-updates" -> { store.updates.check(); store.dialog = "updates" }
                "backup", "backup-export" -> openSettings("backup")
                "backup-import" -> openSettings("backup", operation = "import")
                "import-quicklinks", "import-snippets" -> openSettings("backup", operation = "import-items")
                "backup-write" -> store.prepareExport { createBackup.launch("Droidcast-${java.time.LocalDate.now()}.json") }
                "backup-read" -> importBackup.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                "extensions" -> store.dialog = "extensions"
                "calculator" -> { store.category = "All"; store.search("= "); store.focusEpoch++ }
                "calculator-history" -> { store.calculatorHistory.open(); store.dialog = "calculator-history" }
                "emoji" -> { store.emoji.search(""); store.emoji.chooseFilter("All"); store.dialog = "emoji" }
                "define" -> { store.dictionary.open(command.payload); store.dialog = "define" }
                "new-note" -> { store.editing = null; store.dialog = "note" }
                "new-link" -> { store.editing = null; store.dialog = "link" }
                "new-snippet" -> { store.discardEditorDraft(); store.editing = null; store.dialog = "snippet" }
                "link-open" -> store.snippetSession?.takeIf { it.link && !isFinishing }?.let { openTarget(it.item, command.payload, it.defaultApp) }
                "link-default-app" -> openInDefaultApp(command)
                "search-quicklinks" -> store.filter("Quicklinks")
                "link-fill" -> store.links.firstOrNull { it.id == command.payload }?.let {
                    fillIn(SnippetSession(it, emptyList(), SnippetSession.capture(this, store.clips), link = true))
                }
                "open-camera" -> { store.camera.open(); store.focusEpoch++; store.dialog = "camera" }
                "dictate" -> store.dialog = "dictate"
                "search-snippets" -> store.filter("Snippets")
                "snippet-preview" -> openSnippet(command.payload, preview = true, paste = command.argument != PasteIntoApp.COPY && PasteIntoApp.active(this))
                "new-custom-command" -> editCustomCommand(store, null)
                "search-custom-commands" -> store.filter(CustomCommands.CATEGORY)
                "custom-command-run" -> customCommands.run()
                PasteIntoApp.COPY -> copyItem(command.payload)
                "browse-files" -> openDocument.launch(arrayOf("*/*"))
                "search-files" -> store.filter("Files")
                "search-folders" -> openSettings("folders")
                "folder-add", "folder-reauthorize" -> openSettings("folders")
                MenuSearch.COMMAND -> { store.dialog = MenuSearch.COMMAND; MenuSearch.read(this) }
                "shortcuts" -> openSettings("shortcuts")
                "widgets" -> openSettings("widgets")
                "configure-command" -> openSettings("shortcuts", command.payload)
                "configure-shortcut" -> openSettings("shortcuts", command.payload, "hotkey")
                "configure-alias" -> openSettings("shortcuts", command.payload, "alias")
                "settings" -> open(Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
                "app-settings" -> openSettings()
                "web" -> open(Intent(Intent.ACTION_VIEW, Uri.parse(command.payload)))
            }
        }
    }
}
