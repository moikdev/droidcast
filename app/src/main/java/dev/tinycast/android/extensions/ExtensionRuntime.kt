package dev.tinycast.android.extensions

import android.annotation.SuppressLint
import android.app.Application
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import android.util.Base64
import android.webkit.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import dev.tinycast.android.Ai
import dev.tinycast.android.Appearance
import dev.tinycast.android.KeptText
import dev.tinycast.android.PasteResult
import dev.tinycast.android.CLIP_IS_SENSITIVE
import dev.tinycast.android.R
import dev.tinycast.android.Said
import dev.tinycast.android.TextInputProblem
import dev.tinycast.android.TextInputRejected
import dev.tinycast.android.readText
import dev.tinycast.android.said
import dev.tinycast.android.tr

@SuppressLint("SetJavaScriptEnabled")
class ExtensionRuntime internal constructor(private val context: Context, private val catalog: ExtensionCatalog,
    private val extension: InstalledExtension, private val command: ExtensionCommand,
    private val canUseForegroundActions: () -> Boolean, private val screen: ExtensionScreen?) {
    constructor(context: Context, catalog: ExtensionCatalog, extension: InstalledExtension, command: ExtensionCommand) :
        this(context, catalog, extension, command, { false }, null)
    private val textContext = catalog.captureText(extension,command)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + CoroutineExceptionHandler { _, error ->
        fail(error.said() ?: KeptText(R.string.extensions_could_not_start_this_extension))
    })
    private val session = UUID.randomUUID().toString()
    private val storage = context.getSharedPreferences("extension-${extension.listing.id}", Context.MODE_PRIVATE)
    private val support = File(context.filesDir, "extension-data/${extension.listing.id}").apply { mkdirs() }
    @Volatile private var destroyed = false
    // One write at a time, in the order the command made them. Each one rewrites up to 4 MB.
    private val saves = Dispatchers.IO.limitedParallelism(1)
    private var started = false
    private var watchdog: Job? = null
    private var appsQuestion: Deferred<Boolean>? = null
    private val tokens = ExtensionTokens(context, extension.listing.id)
    private var calls = 0
    private var activeCalls = 0
    private val failures = HostFailures()
    private var popToRoot: Boolean? = null // Whether to also clear the search, once requested.
    private var lastFeedback: String? = null
    private val pasteTurn = ExtensionPasteTurn()
    private var pasting: Pair<String, Deferred<PasteResult>>? = null // The one paste of this run.
    private val deciding = Mutex()
    private var nextToast = 1
    // A large view takes megabytes, so trees that a newer one replaced must not wait in a queue.
    private var newestTree = AtomicReference<String?>()
    private var waiting = 0
    private val webSockets = ExtensionWebSockets()
    private val openFiles = ExtensionOpenFiles()
    private val ai = ExtensionAi(Ai.get(context.applicationContext as Application), catalog, extension, scope)
    private val cleanupHandler = Handler(Looper.getMainLooper())
    private var pendingLaunchAcknowledgement: Any? = null
    internal val forms = ExtensionFormMemory(command.name, JSONObject(textContext.launchProperties).has("draftValues"), { storage.getString(it, null) }) { key, value ->
        if (key.startsWith(DRAFT_KEY)) catalog.access.setDraft(extension.listing.id, command.name, value) else storage.edit().putString(key, value).apply()
    }
    /** Where the extension asked to put the focus, until that field takes it. */
    internal var fieldFocus by mutableStateOf<FormFieldOwner?>(null)
    private var acknowledgementTimeout: Runnable? = null
    private var engineDestroyed = false
    private val engineGate = ExtensionEngineGate()
    private var engineCheckDeadline: Job? = null
    val webView = WebView(context).apply {
        // This is a headless JavaScript engine; visible native controls own input.
        isFocusable = false; isFocusableInTouchMode = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false; settings.allowContentAccess = false
        settings.domStorageEnabled = false; settings.javaScriptCanOpenWindowsAutomatically = false
        settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        settings.cacheMode = WebSettings.LOAD_NO_CACHE
        addJavascriptInterface(Bridge(), "AndroidHost")
        webChromeClient = object : WebChromeClient() {
            // Extension output can contain reviewed input. Consume engine
            // console messages instead of forwarding them to Android logs.
            override fun onConsoleMessage(message: ConsoleMessage?): Boolean = true
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?) = true
            override fun shouldInterceptRequest(view: WebView?, request: WebResourceRequest?) = WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
            override fun onPageFinished(view: WebView?, url: String?) { if(started && active())boot() }
            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                fail(KeptText(R.string.extensions_the_javascript_engine_stopped_close_this))
                destroyEngine(); return true
            }
        }
    }
    private val runtimeRegistration = catalog.attachRuntime(textContext.owner, extension, command) {
        keepDraft(last = true)
        engineGate.close()
        scope.cancel()
        if (pendingLaunchAcknowledgement == null) webView.stopLoading()
    }
    init {
        // However this session ends, its connections and open files end with it.
        scope.launch(Dispatchers.IO) { try { awaitCancellation() } finally { webSockets.close(); openFiles.close() } }
        if (runtimeRegistration == null) { engineGate.close(); scope.cancel() }
    }
    /** Raycast neither keeps nor changes a draft once the command asked to return to the root. */
    internal fun keepDraft(last: Boolean) {
        if (popToRoot == null && !forms.leave(last)) screen?.tell(tr(R.string.extensions_this_draft_is_too_long_to_keep))
    }
    private fun active() = !destroyed && scope.isActive && catalog.ownsRuntime(textContext.owner,extension,command) && catalog.runtimeError == null
    private fun authorized() = engineGate.approved && active()
    internal fun isCurrentInvocation(): Boolean = authorized()
    internal fun formFileStorage(): FormFileStorage? = if (authorized()) FormFileStorage(context.filesDir, extension.listing.id) else null
    private fun fail(message: KeptText) {
        if (!active()) return
        engineGate.block()
        ready()
        catalog.runtimeFailure = message
        scope.cancel()
    }
    private fun showToast(toast: ExtensionToast) {
        catalog.runtimeToast = toast; lastFeedback = toast.text
        catalog.runtimeStatus = if (toast.actions.isEmpty()) toast.text else ""
    }
    /** Only a button of the toast that is on screen now can call back. */
    internal fun runToastAction(toast: ExtensionToast, action: ExtensionToast.Action) {
        if (authorized() && catalog.runtimeToast === toast && action in toast.actions) { personChose(); evaluate("__tinycast.runToastAction(${quote(action.token)})") }
    }
    private fun failEngine(failure: ExtensionEngineFailure, missingApis: List<String> = emptyList()) {
        if (!active()) return
        engineGate.block()
        val provider = WebView.getCurrentWebViewPackage()
        val problem = ExtensionEngineProblem(ExtensionEngineIdentity(provider?.packageName, provider?.versionName), failure, missingApis)
        ready()
        catalog.reportEngineProblem(textContext.owner, extension, command, problem)
        scope.cancel()
    }
    fun start() {
        if(started || !active())return
        started = true
        engineCheckDeadline = scope.launch { delay(10000); if (active() && !engineGate.approved) failEngine(ExtensionEngineFailure.CHECK_TIMED_OUT) }
        startWatchdog()
        webView.loadDataWithBaseURL("https://tinycast.invalid/", "<html><head><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; script-src 'unsafe-inline' 'unsafe-eval'\"></head><body></body></html>", "text/html", "UTF-8", null)
    }
    private fun startWatchdog() {
        watchdog = scope.launch { delay(20000); if (active() && !catalog.runtimeReady) fail(KeptText(R.string.extensions_this_command_did_not_respond_it_may_require)) }
    }
    /** A person, or an AI model, may take minutes to answer. That is not a command that stopped responding. */
    private suspend fun <T> whilePersonAnswers(block: suspend () -> T): T {
        waiting++; watchdog?.cancel()
        try { return block() } finally { if (--waiting == 0 && active() && !catalog.runtimeReady) startWatchdog() }
    }
    private suspend fun allowApps() {
        val id = extension.listing.id
        if (catalog.access[id].apps) return
        // Calls made together share one question.
        val question = appsQuestion ?: scope.async {
            whilePersonAnswers { catalog.prompts.ask(ExtensionPrompt(KeptText(R.string.extensions_share_your_app_list),
                KeptText(R.string.extensions_wants_to_see_which_apps_are_on_this_device, shownName(extension.listing.title)),
                KeptText(R.string.extensions_share_app_list), KeptText(R.string.extensions_dont_share), cautious = true)) }.also { if (it) catalog.access.allowApps(id) }
        }.also { appsQuestion = it; it.invokeOnCompletion { appsQuestion = null } }
        checkSaid(question.await()) { KeptText(R.string.extensions_you_chose_not_to_share_your_app_list_with) }
    }
    /** Gives a command that is about to close 2 seconds for its last calls, and an open question all the time it needs. */
    private suspend fun untilQuiet() {
        do {
            while (catalog.prompts.current != null) delay(100)
            withTimeoutOrNull(2000) { do { val seen = calls; delay(300) } while (calls != seen || activeCalls > 0) }
        } while (catalog.prompts.current != null)
    }
    private fun requestPopToRoot(clearSearch: Boolean) {
        val first = popToRoot == null
        popToRoot = clearSearch
        // A no-view command pops when it finishes. A view may still have a last HUD or save to send.
        if (first && command.mode != "no-view") scope.launch {
            untilQuiet()
            if (active()) screen?.popToRoot(popToRoot == true, lastFeedback?.take(300))
        }
    }
    private fun evaluate(script: String, then: (() -> Unit)? = null) {
        if (authorized()) webView.evaluateJavascript(script) { if (authorized()) then?.invoke() }
    }
    private suspend fun checkEngine(stage: ExtensionEngineProbe.Stage, script: String): Boolean {
        if (!active() || engineGate.stage != stage) return false
        val result = try {
            val raw = suspendCancellableCoroutine<String?> { continuation ->
                webView.evaluateJavascript(script) { value -> if (continuation.isActive) continuation.resume(value) }
            }
            ExtensionEngineProbe.decode(raw, stage)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: RuntimeException) { ExtensionEngineProbe.Result.Rejected(ExtensionEngineFailure.CHECK_UNAVAILABLE) }
        if (!active() || engineGate.stage != stage) return false
        return when (result) {
            ExtensionEngineProbe.Result.Passed -> engineGate.accept(stage)
            is ExtensionEngineProbe.Result.Rejected -> { failEngine(result.failure, result.missingApis); false }
        }
    }
    private fun boot() {
        if (!engineGate.begin()) return
        scope.launch {
            val (adapter, runtime) = withContext(Dispatchers.IO) {
                context.assets.open("android-runtime.js").bufferedReader().use { it.readText() } to
                    context.assets.open("RaycastRuntime.generated.js").bufferedReader().use { it.readText() }
            }
            if (!checkEngine(ExtensionEngineProbe.Stage.ADAPTER, ExtensionEngineProbe.compileScript(ExtensionEngineProbe.Stage.ADAPTER, adapter)) ||
                !checkEngine(ExtensionEngineProbe.Stage.RUNTIME, ExtensionEngineProbe.compileScript(ExtensionEngineProbe.Stage.RUNTIME, runtime)) ||
                !checkEngine(ExtensionEngineProbe.Stage.APIS, ExtensionEngineProbe.apiScript())) return@launch
            engineCheckDeadline?.cancel()
            val bundle = withContext(Dispatchers.IO) { File(extension.directory, "${command.name}.js").readText() }
            evaluate(adapter) { evaluate(runtime) {
                val node = JSONObject().put("platform", "android").put("arch", "arm64").put("cwd", support.path).put("homedir", support.path).put("tmpdir", support.path).put("env", JSONObject())
                val env = JSONObject().put("extensionName", extension.listing.name).put("commandName", command.name).put("commandMode", command.mode)
                    .put("assetsPath", File(extension.directory, "assets").path).put("supportPath", support.path).put("raycastVersion", "2.0.3").put("ownerOrAuthorName", extension.listing.handle).put("launchType", "userInitiated").put("appearance", if (Appearance.dark) "dark" else "light").put("theme", if (Appearance.dark) "dark" else "light").put("textSize", "medium").put("isDevelopment", false)
                val configuration = JSONObject().put("node", node).put("environment", env).put("preferences", catalog.preferences(extension, command))
                    .put("caches", JSONObject(storage.getString("caches", "{}")!!)).put("launchProps", JSONObject(textContext.launchProperties))
                evaluate("try { __androidFormStored(${quote(savedForm(storage.getString(STORED_KEY + command.name, null))?.let { withoutLostFiles(it, support).toString() } ?: "{}")}); __tinycast.boot(${quote(configuration.toString())}); if(globalThis.process) process.platform='android'; __androidStart(${quote(session)},${quote(bundle)},${quote(File(extension.directory,"${command.name}.js").path)},${quote(extension.directory.path)},${quote(command.mode)},${quote(configuration.toString())}); } catch(e) { AndroidHost.failed(String(e.stack || e)); }")
            } }
        }
    }
    /** For an action the person chose. The extension names its handles itself, so a handle alone never says that. */
    fun choose(handle: String?, args: JSONArray = JSONArray()) {
        if (authorized() && handle?.endsWith(":onAction") == true) personChose()
        dispatch(handle, args)
    }
    private fun personChose() { pasteTurn.give(); catalog.pasteRefused -= extension.listing.id }
    fun dispatch(handle: String?, args: JSONArray = JSONArray()) {
        if (authorized() && !handle.isNullOrBlank()) evaluate("__tinycast.dispatch(${quote(session)},${quote(handle)},${quote(args.toString())})")
    }
    fun dispatchFormFocus(handle: String?, fieldId: String, focused: Boolean, value: Any) {
        if (authorized() && !handle.isNullOrBlank()) evaluate("__androidDispatchFormFocus(${quote(session)},${quote(handle)},${quote(fieldId)},${quote(if (focused) "focus" else "blur")},${quote(JSONArray().put(value).toString())})")
    }
    fun back() { evaluate("__tinycast.popNavigation(${quote(session)})") }
    fun close() {
        if (destroyed) return
        keepDraft(last = true)
        destroyed = true; engineGate.close(); catalog.detachRuntime(runtimeRegistration); textContext.input?.let(catalog.reviewedText::release); scope.cancel()
        (webView.parent as? android.view.ViewGroup)?.removeView(webView)
        // Only the acknowledgement may finish in this retired, detached engine.
        // Its authority was revoked before settlement; the timeout is independent
        // of the cancelled invocation scope and bounds retention after disposal.
        if (pendingLaunchAcknowledgement == null) destroyEngine()
    }
    private fun destroyEngine() {
        if (engineDestroyed) return
        engineDestroyed = true
        runtimeRegistration?.let { catalog.clearPasteCopy(producer = it) }
        acknowledgementTimeout?.let(cleanupHandler::removeCallbacks); acknowledgementTimeout = null; pendingLaunchAcknowledgement = null
        webView.stopLoading(); webView.removeJavascriptInterface("AndroidHost")
        (webView.parent as? android.view.ViewGroup)?.removeView(webView); webView.destroy()
    }
    private fun acknowledgeCommandLaunch(token: Any) {
        if (pendingLaunchAcknowledgement !== token) return
        pendingLaunchAcknowledgement = null
        acknowledgementTimeout?.let(cleanupHandler::removeCallbacks); acknowledgementTimeout = null
        if (destroyed) destroyEngine()
    }
    private fun inForeground() = canUseForegroundActions() && webView.isAttachedToWindow && webView.hasWindowFocus()
    private suspend fun launchCommand(id: String, raw: String) {
        checkSaid(inForeground()) { KeptText(R.string.extensions_command_handoff_needs_the_current_command) }
        val request = ExtensionCommandLaunch.parse(raw)
        var prepared = catalog.prepareCommandLaunch(textContext.owner, extension, command, request)
        if (prepared.targetExtension !== extension) {
            val asked = prepared
            checkSaid(whilePersonAnswers { catalog.prompts.ask(ExtensionPrompt.launch(extension.listing.title, asked.targetExtension.listing.title, asked.target.title, request.sendsData)) }) {
                KeptText(R.string.extensions_you_chose_not_to_run_this_command)
            }
            // The question had its own window. Focus comes back a moment after it closes.
            withTimeoutOrNull(3000) { while (!inForeground()) delay(20) }
            prepared = catalog.prepareCommandLaunch(textContext.owner, extension, command, request)
            checkSaid(prepared.targetExtension === asked.targetExtension && prepared.targetDefinition == asked.targetDefinition) { KeptText(R.string.extensions_the_target_command_has_changed) }
        }
        check(canUseForegroundActions() && webView.hasWindowFocus()) { "This command screen is no longer current" }
        val token = Any()
        check(pendingLaunchAcknowledgement == null) { "A command handoff is already pending" }
        pendingLaunchAcknowledgement = token
        val timeout = Runnable { acknowledgeCommandLaunch(token) }
        acknowledgementTimeout = timeout
        try {
            check(cleanupHandler.postDelayed(timeout, 1000)) { "Could not schedule command handoff" }
            check(catalog.commitCommandLaunch(prepared)) { "This command launch is no longer current" }
        } catch (failure: Throwable) {
            acknowledgeCommandLaunch(token)
            throw failure
        }
        // The target is selected and the parent scope/lease is already revoked.
        // Bypass active() solely for its final launch acknowledgement. Old host
        // calls, renders and completion notifications cannot affect the child.
        try {
            webView.evaluateJavascript("__tinycast.settle(${quote(id)},true,${quote("null")})") { acknowledgeCommandLaunch(token) }
        } catch (_: RuntimeException) { acknowledgeCommandLaunch(token) }
    }
    private fun ready() { catalog.runtimeReady = true; watchdog?.cancel() }
    /** Returns once the text is in the app behind the palette, and throws for every other ending. */
    private suspend fun paste(raw: String) {
        // Calls made together wait here. A second question would take the focus from a paste the person just agreed to.
        val result = deciding.withLock { earlierPaste(raw) ?: newPaste(raw).also { pasting = it } }.second
        requirePasted(result.await())
    }
    private suspend fun newPaste(raw: String): Pair<String, Deferred<PasteResult>> {
        requirePasteFocus()
        val target = screen?.pasteTarget() ?: rejectPasteWithCopyOffer(raw)
        val text = ExtensionPasteCopy.parse(raw).take().orEmpty()
        requireSaid(text.isNotEmpty()) { KeptText(R.string.extensions_there_is_no_text_to_paste) }
        if (!pasteTurn.take()) {
            val id = extension.listing.id
            if (id !in catalog.pasteRefused) {
                val question = ExtensionPrompt.paste(extension.listing.title, target.app.await().orEmpty(), text)
                if (question == null) throw HostFailure(KeptText(R.string.extensions_this_text_has_too_many_hidden_characters))
                if (!whilePersonAnswers { catalog.prompts.ask(question) }) catalog.pasteRefused += id
            }
            checkSaid(id !in catalog.pasteRefused) { KeptText(R.string.extensions_you_chose_not_to_paste_this_text) }
            withTimeoutOrNull(3000) { while (!inForeground()) delay(20) }
            if (screen.pasteTarget() !== target) rejectPasteWithCopyOffer(raw)
        }
        requirePasteFocus()
        return text to scope.async { screen.paste(target, extension.listing.title, text, ::untilQuiet) }
    }
    private fun earlierPaste(raw: String) = pasting?.also { (text, result) ->
        // A second Enter can arrive while the palette is closing. It shares the first one's ending.
        checkSaid(!result.isCompleted && ExtensionPasteCopy.parse(raw).take() == text) { KeptText(R.string.extensions_this_command_has_already_pasted) }
    }
    private fun requirePasted(result: PasteResult) = checkSaid(result == PasteResult.PASTED) { result.said ?: KeptText.raw("") }
    private fun requirePasteFocus() = checkSaid(inForeground()) { KeptText(R.string.extensions_clipboard_paste_needs_the_current_command) }
    private fun rejectPasteWithCopyOffer(raw: String): Nothing {
        requirePasteFocus()
        val registration = checkNotNull(runtimeRegistration) { "This command session has ended" }
        catalog.clearPasteCopy(producer = registration)
        val output = ExtensionPasteCopy.parse(raw)
        check(catalog.offerPasteCopy(registration, textContext.owner, extension, command, output)) { "This command session has ended" }
        throw HostFailure(KeptText(R.string.extensions_clipboard_paste_into_another_app_is))
    }
    private fun quote(s: String) = JSONObject.quote(s)
    private fun post(block: () -> Unit) { if (authorized()) scope.launch { if (authorized()) block() } }
    inner class Bridge {
        @JavascriptInterface fun render(tree: String) {
            val newest = newestTree
            if (newest.getAndSet(tree) != null) return
            post { ready(); catalog.runtimeTree = JSONObject(newest.getAndSet(null)!!).also(forms::published); catalog.runtimeStatus = catalog.runtimeToast?.lasting.orEmpty() }
        }
        /** Runs after the tree with the submitted values was drawn and before the extension receives them. */
        @JavascriptInterface fun formSubmitted() {
            // What the extension draws next must not replace the submitted tree.
            newestTree = AtomicReference()
            post { forms.submitted(catalog.runtimeTree)?.let { evaluate("__androidFormStored(${quote(it)})") } }
        }
        @JavascriptInterface fun focusField(id: String) = post {
            fieldFocus = activeRoot(catalog.runtimeTree)?.takeIf { it.optString("type") == "Form" }?.let(::formFields)?.firstOrNull { it.first.logicalId == id }?.first
        }
        @JavascriptInterface fun failed(message: String) = post { fail(failures.explain(message)) }
        @JavascriptInterface fun finished() = post { ready(); if(command.mode=="no-view")catalog.releaseText(textContext.owner); if (catalog.runtimeStatus.isBlank() || catalog.runtimeSaid == ExtensionCatalog.STARTING) catalog.runtimeSaid = KeptText(R.string.extensions_command_completed)
            if (popToRoot != null) scope.launch {
                // Leaving ends the command, and with it a save that was not awaited.
                untilQuiet()
                if (active()) popToRoot?.let { screen?.popToRoot(it, lastFeedback?.take(300)) }
            } }
        @JavascriptInterface fun depth(value: String) = post { catalog.navigationDepth = value.toIntOrNull() ?: 1 }
        @JavascriptInterface fun log(message: String) = post { if (catalog.runtimeTree == null) catalog.runtimeStatus = message.take(300) }
        @JavascriptInterface fun invoke(id: String, api: String, method: String, raw: String) {
            scope.launch {
                if(!authorized())return@launch
                // A WebSocket always has one read waiting. That is not work in progress.
                val busy = if (api == "websocket" && method == "receive") 0 else 1
                val answer = if (api == "ai") "__androidAi.settle" else "__tinycast.settle"
                calls++; activeCalls += busy
                try {
                    if (api == "system" && method == "launchCommand") {
                        launchCommand(id, raw)
                        return@launch
                    }
                    val result = if (api == "clipboard" && method == "paste") { paste(raw); null } else asyncCall(api, method, JSONArray(raw))
                    if(!authorized())return@launch
                    fun settle() = "$answer(${quote(id)},true,${quote(JSONArray().put(result ?: JSONObject.NULL).toString().drop(1).dropLast(1))})"
                    // A server chooses the size of these, up to 8 MB each, and a WebSocket can send them without a pause.
                    evaluate(if (api == "websocket" || api == "fetch") withContext(Dispatchers.Default) { settle() } else settle())
                } catch (e: CancellationException) { throw e } catch (e: Throwable) {
                    catalog.releaseText(textContext.owner); failures.remember(e)
                    evaluate("$answer(${quote(id)},false,${quote(e.message ?: "$api.$method failed on Android")})")
                } finally { activeCalls -= busy }
            }
        }
        @JavascriptInterface fun invokeSync(api: String, method: String, raw: String): String = try {
            check(authorized()) { "This command session has ended" }
            JSONObject().put("ok", true).put("value", syncCall(api, method, JSONArray(raw)) ?: JSONObject.NULL).toString()
        } catch (e: Throwable) {
            post { catalog.releaseText(textContext.owner) }; failures.remember(e)
            JSONObject().put("ok", false).put("error", e.message).put("code", when (e) { is java.io.FileNotFoundException -> "ENOENT"; is NodeError -> e.code; else -> "ENOTSUP" }).toString()
        }
    }
    /** Android 8 and 9 let an app read the clipboard and open links from behind another one. */
    private fun requireForeground(what: KeptText) = checkSaid(canUseForegroundActions()) { what }
    private suspend fun asyncCall(api: String, method: String, a: JSONArray): Any? = when (api) {
        "clipboard" -> {
            if (method == "readText" || method == "read") {
                requireForeground(KeptText(R.string.extensions_reading_the_clipboard_needs_the_current))
                require((a.optJSONObject(0)?.optInt("offset") ?: 0) == 0) { "Clipboard.$method cannot read older items on Android. It has only the current one." }
            }
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            when (method) {
                "copy" -> { val text = requireNotNull(a.optJSONObject(0)?.takeIf { !it.isNull("text") }?.optString("text")) { "Clipboard.copy supports only text on Android" }
                    clipboard.setPrimaryClip(ClipData.newPlainText(extension.listing.title, text).apply {
                        if (a.optJSONObject(1)?.opt("concealed") == true) description.extras = PersistableBundle().apply { putBoolean(CLIP_IS_SENSITIVE, true) }
                    }); catalog.runtimeSaid = KeptText(R.string.copied_to_clipboard); null }
                "readText" -> clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.readText(context)
                "read" -> JSONObject().put("text", clipboard.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.readText(context).orEmpty())
                "clear" -> { clipboard.setPrimaryClip(ClipData.newPlainText("", "")); null }
                else -> error(unsupportedApi(api, method))
            }
        }
        "storage" -> withContext(saves) { synchronized(storage) {
            val values = JSONObject(storage.getString("local", "{}")!!)
            val result: Any? = when (method) {
                "get" -> values.opt(a.getString(0)); "all" -> values
                "set" -> { values.put(a.getString(0), a.opt(1)); null }
                "remove" -> { values.remove(a.getString(0)); null }
                "clear" -> { values.keys().asSequence().toList().forEach { values.remove(it) }; null }
                else -> error(unsupportedApi(api, method))
            }
            require(values.toString().length <= 4 * 1024 * 1024) { "Extension storage limit reached" }
            storage.edit().putString("local", values.toString()).apply(); result
        } }
        "cache" -> withContext(saves) { synchronized(storage) { val caches = JSONObject(storage.getString("caches", "{}")!!); val name = a.optString(0, "default")
            when (method) { "set" -> writeCache(caches, name, a.getString(1), if (a.isNull(2)) null else a.getString(2)); "clear" -> caches.remove(name); else -> error(unsupportedApi(api, method)) }
            storage.edit().putString("caches", caches.toString()).apply(); null
        } }
        "feedback" -> when(method) {
            "showHUD" -> { catalog.runtimeStatus = a.optString(0); lastFeedback = catalog.runtimeStatus; 1 }
            "showToast" -> nextToast++.also { showToast(ExtensionToast.parse(it, a.optJSONObject(0))) }
            // A newer toast has replaced it: changes to the old one stay invisible.
            "updateToast" -> { val id = a.getInt(0); if (catalog.runtimeToast?.id == id) showToast(ExtensionToast.parse(id, a.optJSONObject(1))); null }
            "hideToast" -> { catalog.runtimeToast?.takeIf { it.id == a.getInt(0) }?.let { toast ->
                catalog.runtimeToast = null
                if (catalog.runtimeStatus == toast.text) catalog.runtimeStatus = ""
                if (lastFeedback == toast.text) lastFeedback = null
            }; null }
            "confirmAlert" -> whilePersonAnswers { catalog.prompts.ask(ExtensionPrompt.alert(a.getJSONObject(0))) }
            else -> error(unsupportedApi(api, method))
        }
        "window" -> { when (method) {
            "close" -> { if (catalog.runtimeStatus.isBlank()) catalog.runtimeSaid = KeptText(R.string.extensions_command_completed)
                if (a.optJSONObject(0)?.opt("popToRootType") == "immediate") requestPopToRoot(a.getJSONObject(0).optBoolean("clearRootSearch")) }
            "popToRoot" -> requestPopToRoot(a.optJSONObject(0)?.optBoolean("clearSearchBar") == true)
            "clearSearchBar" -> screen?.clearSearch(activeRoot(catalog.runtimeTree))?.let { dispatch(it, JSONArray().put("")) }
            "openPreferences" -> checkNotNull(screen) { "This command screen is no longer current" }.openPreferences()
            else -> error(unsupportedApi(api, method))
        }; null }
        "oauth" -> when (method) {
            "authorize" -> {
                val request = ExtensionSignInRequest.parse(a.getString(0), a.getString(1))
                requireForeground(KeptText(R.string.extensions_sign_in_needs_the_current_command_screen_in))
                whilePersonAnswers { ExtensionSignIn.authorize(catalog.prompts, extension.listing.title, request) { ExtensionSignIn.openBrowser(context, it) } }
            }
            "getTokens" -> withContext(Dispatchers.IO) { tokens.get(a.getString(0)) }
            "setTokens" -> {
                // Closing the command after the save must still show that there is something to sign out of.
                withContext(NonCancellable) {
                    withContext(Dispatchers.IO) { tokens.set(a.getString(0), if (a.isNull(1)) null else a.getString(1), ::authorized) }
                    catalog.access.refreshSignIn(extension.listing.id)
                }; null
            }
            else -> error(unsupportedApi(api, method))
        }
        "system" -> when (method) {
            "selectedText" -> textContext.input?.read(textContext.owner,textContext.target)
                ?: throw TextInputRejected(TextInputProblem.UNAVAILABLE)
            "open" -> { val target = a.getString(0); val app = if (a.isNull(1)) null else a.getString(1)
                if (ExtensionApplications.needsAppList(target, app)) allowApps()
                opening { ExtensionApplications.open(context, extension, target, app) } }
            "openWith" -> opening { ExtensionApplications.openWith(context, extension, a.getString(0)) }
            "applications" -> { allowApps(); val target = if (a.isNull(0)) null else a.getString(0); withContext(Dispatchers.IO) { ExtensionApplications.list(context, extension, target) } }
            "defaultApplication" -> { allowApps(); withContext(Dispatchers.IO) { ExtensionApplications.default(context, extension, a.getString(0)) } }
            "updateCommandMetadata" -> { catalog.access.setSubtitle(extension.listing.id, command.name, commandSubtitle(a.optJSONObject(0))); null }
            else -> error(unsupportedApi(api, method))
        }
        "fetch" -> withContext(Dispatchers.IO) {
            ExtensionHttp.fetch(a.getJSONObject(0))
        }
        "websocket" -> webSockets.call(method, a)
        "ai" -> when (method) {
            "ask" -> { val request = ExtensionAiRequest.parse(a)
                whilePersonAnswers { ai.ask(request) { evaluate("__androidAi.data(${quote(request.id)},${quote(it)})") } }; null }
            "abort" -> { ai.abort(a.getString(0)); null }
            else -> error(unsupportedApi(api, method))
        }
        else -> error(unsupportedApi(api, method))
    }
    /** Extensions rarely wait for `open`, so say on screen why nothing opened. */
    private fun opening(open: () -> Unit): Any? {
        requireForeground(KeptText(R.string.extensions_opening_needs_the_current_command_screen_in))
        try { open() } catch (failure: Exception) { catalog.runtimeSaid = (failure as? Said)?.said ?: KeptText.raw(failure.message.orEmpty().take(300)); throw failure }
        return null
    }
    private fun safeFile(path: String, write: Boolean = false): File {
        val file = File(path).canonicalFile
        val dataRoot = support.canonicalFile
        val packageRoot = extension.directory.canonicalFile
        val isData = file == dataRoot || file.path.startsWith(dataRoot.path + File.separator)
        val isPackage = file == packageRoot || file.path.startsWith(packageRoot.path + File.separator)
        require(isData || (!write && isPackage)) { "Extensions can only access their own package and data folder" }; return file
    }
    private fun existing(file: File) = file.apply { if (!isFile) throw java.io.FileNotFoundException(name) }
    private fun syncCall(api: String, method: String, a: JSONArray): Any? = when(api) {
        "os" -> when (method) {
            "cpus" -> { require(a.length() == 0) { "os.cpus does not accept paths or options" }; NodeCpuInfo.read().json() }
            else -> error(unsupportedApi(api, method))
        }
        "ai" -> { check(method == "canAccess") { unsupportedApi(api, method) }; ai.available.also { if (!it) post { ai.offerSetup() } } }
        "crypto" -> ExtensionCrypto.call(method, a) { check(authorized()) { "This command session has ended" } }
        "zlib" -> Base64.encodeToString(ExtensionZlib.call(method, Base64.decode(a.getString(0), Base64.DEFAULT)), Base64.NO_WRAP)
        "fs" -> when (method) {
            "exists" -> safeFile(a.getString(0)).exists()
            "stat" -> { val f = safeFile(a.getString(0)); if (!f.exists()) throw java.io.FileNotFoundException(f.name)
                JSONObject().put("_isFile", f.isFile).put("_isDirectory", f.isDirectory).put("_isSymbolicLink", false).put("size", f.length()).put("mtimeMs", f.lastModified()).put("mode", if(f.isFile) 33188 else 16877) }
            "readFile" -> { val f = safeFile(a.getString(0)); require(f.length() <= 16 * 1024 * 1024); Base64.encodeToString(f.readBytes(), Base64.NO_WRAP) }
            "readdir" -> JSONArray(safeFile(a.getString(0)).listFiles().orEmpty().map { JSONObject().put("name", it.name).put("parentPath", it.parent).put("_isFile", it.isFile).put("_isDirectory", it.isDirectory) })
            "mkdir" -> safeFile(a.getString(0), true).mkdirs().let { null }
            "writeFile" -> { val f = safeFile(a.getString(0), true); val bytes = Base64.decode(a.getString(1), Base64.DEFAULT); require(bytes.size <= 4 * 1024 * 1024); f.parentFile!!.mkdirs(); if(a.optBoolean(2)) f.appendBytes(bytes) else f.writeBytes(bytes); null }
            "remove" -> safeFile(a.getString(0), true).deleteRecursively().let { null }
            "realpath" -> safeFile(a.getString(0)).canonicalPath
            "rename" -> { val from = safeFile(a.getString(0), true); if (!from.exists()) throw java.io.FileNotFoundException(from.name)
                check(from.renameTo(safeFile(a.getString(1), true))) { "fs.rename could not move this item" }; null }
            "copyFile" -> { val from = existing(safeFile(a.getString(0))); val to = safeFile(a.getString(1), true)
                // copyTo deletes its target first, which here would be the file itself.
                if (from != to) from.copyTo(to, overwrite = true); null }
            "open" -> { val flags = a.getInt(1); openFiles.open(safeFile(a.getString(0), ExtensionOpenFiles.writes(flags)), flags) }
            "close" -> { openFiles.close(a.getInt(0)); null }
            "read" -> Base64.encodeToString(openFiles.read(a.getInt(0), a.getInt(1), if (a.isNull(2)) null else a.getLong(2)), Base64.NO_WRAP)
            "write" -> openFiles.write(a.getInt(0), Base64.decode(a.getString(1), Base64.DEFAULT), if (a.isNull(2)) null else a.getLong(2))
            "mkdtemp" -> { val f = safeFile(a.getString(0) + UUID.randomUUID().toString().take(6), true); check(f.mkdirs()) { "fs.mkdtemp could not create a folder" }; f.path }
            "readRange" -> { val length = a.getInt(2); require(length in 0..1024 * 1024) { "fs reads are limited to 1 MB at a time" }
                java.io.RandomAccessFile(existing(safeFile(a.getString(0))), "r").use { f -> f.seek(a.getLong(1)); val bytes = ByteArray(length); val read = f.read(bytes).coerceAtLeast(0); Base64.encodeToString(bytes, 0, read, Base64.NO_WRAP) } }
            else -> error(unsupportedApi(api, method))
        }
        else -> error(unsupportedApi(api, method))
    }
}
