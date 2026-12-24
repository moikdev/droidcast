package dev.tinycast.android.extensions

import android.content.Context
import dev.tinycast.android.CommandTextInput
import dev.tinycast.android.KeptText
import dev.tinycast.android.R
import dev.tinycast.android.ReviewedTextInput
import dev.tinycast.android.Said
import dev.tinycast.android.TextInputPreview
import dev.tinycast.android.TextInputTarget
import dev.tinycast.android.said
import androidx.compose.runtime.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.UUID
import java.util.zip.ZipInputStream
import javax.net.ssl.SSLException

data class StoreExtension(val id: String, val name: String, val title: String, val description: String,
    val author: String, val handle: String, val downloadUrl: String, val sourceUrl: String, val sha: String, val commandCount: Int) {
    fun json() = JSONObject().put("id", id).put("name", name).put("title", title).put("description", description)
        .put("author", author).put("handle", handle).put("download_url", downloadUrl).put("source_url", sourceUrl).put("commit_sha", sha).put("command_count", commandCount)
    companion object {
        fun parse(o: JSONObject): StoreExtension {
            val author = o.optJSONObject("author")
            // The Store serves an organization's extension under the organization, not its author.
            val owner = o.optJSONObject("owner") ?: author
            return StoreExtension(o.getString("id"), o.getString("name"), o.optString("title", o.getString("name")), o.optString("description"),
                author?.optString("name") ?: o.optString("author"), owner?.optString("handle") ?: o.optString("handle"),
                o.getString("download_url"), o.optString("source_url"), o.optString("commit_sha"), o.optJSONArray("commands")?.length() ?: o.optInt("command_count"))
        }
    }
}
data class ExtensionCommand(val name: String, val title: String, val description: String, val mode: String, val definition: JSONObject)
data class InstalledExtension(val listing: StoreExtension, val directory: File, val manifest: JSONObject) {
    val commands: List<ExtensionCommand> get() = manifest.optJSONArray("commands").objects().map {
        ExtensionCommand(it.getString("name"), it.optString("title", it.getString("name")), it.optString("description"), it.optString("mode", "view"), it)
    }
    fun fields(command: ExtensionCommand) = (manifest.optJSONArray("preferences").objects() + command.definition.optJSONArray("preferences").objects()).distinctBy { it.optString("name") }
}
fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

/** Why the Store could not answer. Android's own words for a lost connection are English and name a server. */
internal fun storeProblem(failure: Throwable): KeptText? =
    if (failure !is Said && (failure is UnknownHostException || failure is SocketException || failure is SocketTimeoutException || failure is SSLException)) KeptText(R.string.extensions_could_not_reach_raycast_store)
    else failure.said()

object ExtensionArchive {
    private const val maxFile = 16 * 1024 * 1024
    fun extract(bytes: ByteArray, destination: File): File {
        destination.mkdirs()
        var count = 0; var total = 0L
        ZipInputStream(bytes.inputStream()).use { zip ->
            while (true) {
                val entry = zip.nextEntry ?: break
                requireSaid(++count <= 4000) { KeptText(R.string.extensions_extension_has_too_many_files) }
                val file = File(destination, entry.name).canonicalFile
                requireSaid(file.path.startsWith(destination.canonicalPath + File.separator)) { KeptText(R.string.extensions_archive_contains_an_unsafe_path) }
                if (!entry.isDirectory) {
                    file.parentFile!!.mkdirs()
                    // Droidcast never reads a source map, so one that is too large is left out instead of stopping the install.
                    val sourceMap = entry.name.endsWith(".js.map"); var oversized = false
                    file.outputStream().use { out ->
                        val buffer = ByteArray(8192); var fileSize = 0
                        while (true) { val n = zip.read(buffer); if (n < 0) break; total += n; fileSize += n
                            requireSaid(total <= 96L * 1024 * 1024 && (fileSize <= maxFile || sourceMap)) { KeptText(R.string.extensions_expanded_extension_exceeds_the_size_limit) }
                            if (fileSize <= maxFile) out.write(buffer, 0, n) }
                        oversized = fileSize > maxFile
                    }
                    if (oversized) file.delete()
                }
                zip.closeEntry()
            }
        }
        val manifests = destination.walkTopDown().maxDepth(3).filter { it.name == "package.json" && it.isFile }.toList()
        requireSaid(manifests.size == 1) { KeptText(R.string.extensions_download_is_not_a_prebuilt_raycast_extension) }
        val root = manifests.single().parentFile!!
        val manifest = JSONObject(File(root, "package.json").readText())
        requireSaid(manifest.optJSONArray("commands").objects().isNotEmpty()) { KeptText(R.string.extensions_extension_has_no_commands) }
        manifest.optJSONArray("commands").objects().forEach {
            val name = it.getString("name")
            requireSaid(Regex("[a-zA-Z0-9_-]+").matches(name)) { KeptText(R.string.extensions_unsafe_command_name) }
            requireSaid(File(root, "$name.js").isFile) { KeptText(R.string.extensions_the_store_did_not_provide_the_built_command, name) }
        }
        return root
    }
}

class ExtensionCatalog(private val context: Context) {
    private val root by lazy { File(context.filesDir, "extensions") }
    private val initialScan = Mutex()
    var inventoryReady by mutableStateOf(false); private set
    var installed by mutableStateOf(emptyList<InstalledExtension>()); private set
    var busy by mutableStateOf<String?>(null)
    internal var failure by mutableStateOf<KeptText?>(null)
    val error: String? get() = failure?.text
    var running by mutableStateOf<Pair<InstalledExtension, ExtensionCommand>?>(null)
    var runtimeTree by mutableStateOf<JSONObject?>(null)
    private var runtimeErrorState by mutableStateOf<KeptText?>(null)
    internal var runtimeEngineProblem by mutableStateOf<ExtensionEngineProblem?>(null); private set
    var runtimeError: String?
        get() = runtimeErrorState?.text
        set(value) { runtimeFailure = value?.let(KeptText::raw) }
    internal var runtimeFailure: KeptText?
        get() = runtimeErrorState
        set(value) {
            runtimeEngineProblem = null
            if (value != null) revokeReviewedText(preservePasteCopy = true)
            runtimeErrorState = value
        }
    internal var runtimeSaid by mutableStateOf(KeptText.raw(""))
    var runtimeStatus: String
        get() = runtimeSaid.text
        set(value) { runtimeSaid = KeptText.raw(value) }
    /** The running command wanted AI, and no provider is set up. */
    internal var needsAi by mutableStateOf(false)
    /** Extensions whose paste the person refused since they last started a command or chose an action. They must not repeat the question. */
    @Volatile internal var pasteRefused = emptySet<String>()
    /** Extensions refused AI since the person last started a command. One that starts itself again must not ask again. */
    @Volatile internal var aiRefused = emptySet<String>()
    var runtimeReady by mutableStateOf(false)
    var navigationDepth by mutableIntStateOf(1)
    var launchEpoch by mutableIntStateOf(0)
    var arguments by mutableStateOf<Map<String, String>>(emptyMap())
    var preferencesEpoch by mutableIntStateOf(0)
    internal val reviewedText = ReviewedTextInput()
    internal val prompts = ExtensionPrompts()
    internal val access = ExtensionAccess(context)
    @Volatile private var invocationOwner: Any = Any()
    internal var runtimeToast by mutableStateOf<ExtensionToast?>(null)
    private var runtimeStop: Pair<Any, () -> Unit>? = null
    private var commandText: CommandTextInput? = null
    private var invocationLaunchProperties = ordinaryLaunchProperties(emptyMap())
    private var commandHandoffDepth = 0
    private var preparedCommandLaunch: PreparedCommandLaunch? = null
    internal enum class PasteCopyStatus { READY, COPIED, FAILED }
    internal class PasteCopyOffer(
        val producer: Any, val epoch: Int, val extension: InstalledExtension, val command: ExtensionCommand,
        val output: ExtensionPasteCopy?, val status: PasteCopyStatus = PasteCopyStatus.READY,
    )
    internal var pasteCopyOffer by mutableStateOf<PasteCopyOffer?>(null); private set
    private class PreparedText(val preview: TextInputPreview, val target: TextInputTarget, val epoch: Int)
    private var preparedText: PreparedText? = null
    internal class RuntimeText(val owner: Any, val target: TextInputTarget, val input: CommandTextInput?, val launchProperties: String)
    internal class PreparedCommandLaunch internal constructor(
        val owner: Any, val extension: InstalledExtension, val source: ExtensionCommand,
        val targetExtension: InstalledExtension, val target: ExtensionCommand,
        val epoch: Int, val preferenceEpoch: Int, val sourceDefinition: String, val targetDefinition: String,
        val launchProperties: String, val depth: Int,
    )

    internal suspend fun loadInstalled() {
        initialScan.withLock {
            if (!inventoryReady) {
                val found = withContext(Dispatchers.IO) { readInstalled() }
                access.load(found.map { it.listing.id })
                installed = found
                inventoryReady = true
            }
        }
    }

    suspend fun search(query: String, page: Int = 1): List<StoreExtension> = withContext(Dispatchers.IO) {
        val q = URLEncoder.encode(query, "UTF-8")
        val json = JSONObject(String(ExtensionHttp.download("https://www.raycast.com/frontend_api/extensions/search?q=$q&page=$page&platform=macOS&_=${System.currentTimeMillis()}"), Charsets.UTF_8))
        json.optJSONArray("data").objects().filter { it.optString("status", "active") == "active" && it.optString("download_url").startsWith("https://") }.map(StoreExtension::parse)
    }
    suspend fun install(listing: StoreExtension) {
        loadInstalled()
        checkSaid(busy == null) { KeptText(R.string.extensions_another_installation_is_in_progress) }
        busy = listing.id; failure = null
        try {
            withContext(Dispatchers.IO) {
                val handle = URLEncoder.encode(listing.handle, "UTF-8")
                val name = URLEncoder.encode(listing.name, "UTF-8")
                val fresh = StoreExtension.parse(JSONObject(String(ExtensionHttp.download("https://www.raycast.com/api/v1/extensions/$handle/$name?_=${System.currentTimeMillis()}"), Charsets.UTF_8)))
                requireSaid(fresh.id == listing.id) { KeptText(R.string.extensions_store_identity_changed_search_again_before) }
                requireSaid(URI(fresh.downloadUrl).host == "extensions.raycast-releases.com") { KeptText(R.string.extensions_unexpected_store_download_host) }
                val bytes = ExtensionHttp.download(fresh.downloadUrl)
                val stage = File(context.cacheDir, "extension-${UUID.randomUUID()}")
                try {
                    val prepared = ExtensionArchive.extract(bytes, stage)
                    requireSaid(JSONObject(File(prepared, "package.json").readText()).getString("name") == fresh.name) { KeptText(R.string.extensions_downloaded_package_does_not_match_the_store) }
                    File(prepared, ".tinycast-store.json").writeText(fresh.json().toString())
                    checkSaid(root.isDirectory || root.mkdirs() || root.isDirectory) { KeptText(R.string.extensions_could_not_create_extension_storage) }
                    val destination = directory(fresh.id)
                    val backup = File(root, ".backup-${fresh.id}")
                    backup.deleteRecursively()
                    if (destination.exists()) checkSaid(destination.renameTo(backup)) { KeptText(R.string.extensions_could_not_prepare_the_update) }
                    if (!prepared.renameTo(destination)) { backup.renameTo(destination); throw HostFailure(KeptText(R.string.extensions_could_not_finish_installation)) }
                    backup.deleteRecursively()
                } finally { stage.deleteRecursively() }
            }
            installed = withContext(Dispatchers.IO) { readInstalled() }
            access.load(installed.map { it.listing.id })
        } finally { busy = null }
    }
    suspend fun uninstall(extension: InstalledExtension) {
        loadInstalled()
        checkSaid(busy == null) { KeptText(R.string.extensions_wait_for_the_installation_to_finish) }
        busy = "uninstall:${extension.listing.id}"
        try {
            if (running?.first?.listing?.id == extension.listing.id) close()
            withContext(Dispatchers.IO) {
                directory(extension.listing.id).deleteRecursively()
                File(context.filesDir, "extension-data/${extension.listing.id}").deleteRecursively()
                context.getSharedPreferences("extension-${extension.listing.id}", Context.MODE_PRIVATE).edit().clear().apply()
                // The ciphertext is already gone, so a Keystore fault cannot leave a readable sign-in behind.
                runCatching { ExtensionTokens(context, extension.listing.id).clear() }
            }
            installed = withContext(Dispatchers.IO) { readInstalled() }
            access.load(installed.map { it.listing.id })
        } finally { busy = null }
    }
    private fun directory(id: String): File { require(Regex("[a-zA-Z0-9_-]+").matches(id)); return File(root, id) }
    private fun readInstalled(): List<InstalledExtension> = root.listFiles().orEmpty().filter { it.isDirectory && !it.name.startsWith('.') }.mapNotNull { dir ->
        runCatching { InstalledExtension(StoreExtension.parse(JSONObject(File(dir, ".tinycast-store.json").readText())), dir, JSONObject(File(dir, "package.json").readText())) }.getOrNull()
    }.sortedBy { it.listing.title.lowercase() }
    fun preferences(extension: InstalledExtension, command: ExtensionCommand): JSONObject {
        preferencesEpoch
        val saved = JSONObject(context.getSharedPreferences("extension-${extension.listing.id}", Context.MODE_PRIVATE).getString("preferences", "{}")!!)
        return JSONObject().apply { extension.fields(command).forEach { f -> val name = f.getString("name"); if (saved.has(name)) put(name, saved.get(name)) else if (f.has("default")) put(name, f.get("default")) } }
    }
    fun savePreferences(extension: InstalledExtension, values: JSONObject) {
        val prefs = context.getSharedPreferences("extension-${extension.listing.id}", Context.MODE_PRIVATE)
        val merged = JSONObject(prefs.getString("preferences", "{}")!!)
        values.keys().forEach { merged.put(it, values.get(it)) }
        prefs.edit().putString("preferences", merged.toString()).apply(); preferencesEpoch++
    }
    fun launch(extension: InstalledExtension, command: ExtensionCommand, args: Map<String, String> = emptyMap(), draft: Boolean = false) {
        stopRuntime(Any())
        reviewedText.invalidate(); preparedText = null
        begin(extension,command,args,Any(),null,ordinaryLaunchProperties(args, if (draft) access.draftValues(extension.listing.id, command.name) else null))
    }
    private fun ordinaryLaunchProperties(args: Map<String, String>, draft: JSONObject? = null) =
        JSONObject().put("arguments", JSONObject(args)).put("launchType", "userInitiated").put("draftValues", draft).toString()
    private fun begin(extension: InstalledExtension, command: ExtensionCommand, args: Map<String,String>, owner: Any, input: CommandTextInput?,
                      launchProperties: String = ordinaryLaunchProperties(args), handoffDepth: Int = 0) {
        clearPasteCopy()
        stopRuntime(owner)
        preparedCommandLaunch = null
        commandText?.let(reviewedText::release)
        commandText = input
        invocationLaunchProperties = launchProperties; commandHandoffDepth = handoffDepth
        if (handoffDepth == 0) pasteRefused = emptySet()
        if (handoffDepth == 0) aiRefused = emptySet()
        running = extension to command; arguments = args.toMap(); runtimeTree = null; runtimeError = null; runtimeToast = null; needsAi = false; runtimeSaid = STARTING; runtimeReady = false; navigationDepth = 1; launchEpoch++
    }
    internal fun launchReviewed(extension: InstalledExtension, command: ExtensionCommand, preview: TextInputPreview, needsSetup: Boolean) {
        val target = TextInputTarget(extension.listing.id,command.name)
        reviewedText.checkApproval(preview,target)
        val owner = Any()
        if (needsSetup) {
            begin(extension,command,emptyMap(),owner,null)
            preparedText = PreparedText(preview,target,launchEpoch)
        } else {
            val input = reviewedText.approve(preview,target,owner)
            preparedText = null
            begin(extension,command,emptyMap(),owner,input)
        }
    }
    internal fun launchConfigured(extension: InstalledExtension, command: ExtensionCommand, preferences: JSONObject,
                                  args: Map<String,String>, expectedEpoch: Int): Boolean {
        if (launchEpoch != expectedEpoch || running?.first !== extension || running?.second !== command) return false
        val pending = preparedText
        if (pending != null) {
            if (pending.epoch != expectedEpoch) return false
            try {
                val owner = Any()
                val input = reviewedText.approve(pending.preview,pending.target,owner)
                savePreferences(extension,preferences)
                preparedText = null
                begin(extension,command,args,owner,input)
            } catch (failure: Throwable) {
                // Keep setup visible, with no text authority. Its consumed
                // preview cannot be reused if saving configuration failed.
                reviewedText.invalidate()
                throw failure
            }
        } else {
            savePreferences(extension,preferences)
            launch(extension,command,args,draft = JSONObject(invocationLaunchProperties).has("draftValues"))
        }
        return true
    }
    internal fun captureText(extension: InstalledExtension, command: ExtensionCommand): RuntimeText {
        val current = running?.first === extension && running?.second === command
        return RuntimeText(invocationOwner,TextInputTarget(extension.listing.id,command.name),if (current) commandText else null,
            if (current) invocationLaunchProperties else ordinaryLaunchProperties(emptyMap()))
    }
    private fun requireLaunchFile(extension: InstalledExtension, command: ExtensionCommand) {
        val directory = extension.directory.canonicalFile
        requireSaid(directory.parentFile == root.canonicalFile && directory.name == extension.listing.id) { KeptText(R.string.extensions_the_target_extension_is_no_longer_installed) }
        val script = File(directory, "${command.name}.js")
        requireSaid(script.canonicalFile == script.absoluteFile && script.isFile && script.canRead() && script.length() <= 16L * 1024 * 1024) {
            KeptText(R.string.extensions_the_target_command_is_unavailable_reinstall)
        }
    }
    internal fun prepareCommandLaunch(owner: Any, extension: InstalledExtension, source: ExtensionCommand,
                                      request: ExtensionCommandLaunch): PreparedCommandLaunch {
        check(ownsRuntime(owner, extension, source) && runtimeError == null) { "This command session has ended" }
        preparedCommandLaunch = null
        checkSaid(busy == null && installed.any { it === extension }) { KeptText(R.string.extensions_wait_for_extension_installation_to_finish) }
        check(extension.commands.any { it.name == source.name && it.definition === source.definition }) { "The source command has changed" }
        val targetExtension = request.target(extension, installed, { it.listing.name }) {
            listOf(it.listing.handle, it.manifest.optString("owner"), it.manifest.optString("author"))
        }
        val target = targetExtension.commands.filter { it.name == request.name }.singleOrNull()
            ?: throw HostFailure(KeptText(R.string.extensions_the_requested_command_is_unavailable_in_this))
        requireSaid(target.mode in listOf("view", "no-view")) { KeptText(R.string.extensions_the_target_command_requires_an_unsupported) }
        requireSaid(!target.definition.optBoolean("disabled") && target.definition.opt("enabled") != false) { KeptText(R.string.extensions_the_target_command_is_disabled) }
        require(commandHandoffDepth < 16) { "The command launch chain reached its Android limit" }
        requireLaunchFile(targetExtension, target)
        ExtensionCommandLaunch.requireConfigured(targetExtension.fields(target), preferences(targetExtension, target))
        val prepared = PreparedCommandLaunch(owner, extension, source, targetExtension, target, launchEpoch, preferencesEpoch,
            source.definition.toString(), target.definition.toString(), request.launchProperties(target.definition), commandHandoffDepth + 1)
        preparedCommandLaunch = prepared
        return prepared
    }
    internal fun commitCommandLaunch(prepared: PreparedCommandLaunch): Boolean {
        if (preparedCommandLaunch !== prepared) return false
        preparedCommandLaunch = null // Every commit attempt consumes its reservation.
        if (!ownsRuntime(prepared.owner, prepared.extension, prepared.source) || runtimeError != null || busy != null ||
            launchEpoch != prepared.epoch || preferencesEpoch != prepared.preferenceEpoch || commandHandoffDepth + 1 != prepared.depth ||
            installed.none { it === prepared.extension } || installed.none { it === prepared.targetExtension }) return false
        if (prepared.extension.commands.none { it.name == prepared.source.name && it.definition === prepared.source.definition &&
                it.definition.toString() == prepared.sourceDefinition }) return false
        val target = prepared.targetExtension.commands.filter { it.name == prepared.target.name }.singleOrNull() ?: return false
        if (target.definition !== prepared.target.definition || target.definition.toString() != prepared.targetDefinition) return false
        requireLaunchFile(prepared.targetExtension, target)
        ExtensionCommandLaunch.requireConfigured(prepared.targetExtension.fields(target), preferences(prepared.targetExtension, target))
        // Context is explicit output of the approved parent. Its raw input lease
        // and pending approval are never inherited by the new invocation.
        val arguments = JSONObject(prepared.launchProperties).getJSONObject("arguments")
        val values = arguments.keys().asSequence().associateWith { arguments.getString(it) }
        reviewedText.invalidate(); preparedText = null
        begin(prepared.targetExtension, prepared.target, values, Any(), null, prepared.launchProperties, prepared.depth)
        return true
    }
    internal fun ownsRuntime(owner: Any, extension: InstalledExtension, command: ExtensionCommand): Boolean =
        invocationOwner === owner && running?.first === extension && running?.second === command
    internal fun attachRuntime(owner: Any, extension: InstalledExtension, command: ExtensionCommand, stop: () -> Unit): Any? {
        if (!ownsRuntime(owner, extension, command)) return null
        clearPasteCopy()
        runtimeStop?.second?.invoke()
        runtimeToast = null // Its buttons belong to the engine that just stopped, as after rotation.
        val registration = Any()
        runtimeStop = registration to stop
        return registration
    }
    internal fun detachRuntime(registration: Any?) {
        if (registration == null) return
        clearPasteCopy(producer = registration)
        if (runtimeStop?.first === registration) runtimeStop = null
    }
    internal fun clearPasteCopy(expected: PasteCopyOffer? = null, producer: Any? = null) {
        val current = pasteCopyOffer ?: return
        if (expected != null && current !== expected || producer != null && current.producer !== producer) return
        current.output?.clear(); pasteCopyOffer = null
    }
    internal fun offerPasteCopy(registration: Any, owner: Any, extension: InstalledExtension,
                                command: ExtensionCommand, output: ExtensionPasteCopy): Boolean {
        if (runtimeStop?.first !== registration || !ownsRuntime(owner, extension, command) || runtimeError != null) {
            output.clear(); return false
        }
        clearPasteCopy()
        pasteCopyOffer = PasteCopyOffer(registration, launchEpoch, extension, command, output)
        return true
    }
    internal fun isCurrentPasteCopy(offer: PasteCopyOffer): Boolean = pasteCopyOffer === offer &&
        launchEpoch == offer.epoch && running?.first === offer.extension && running?.second === offer.command
    internal fun copyPasteResult(offer: PasteCopyOffer, copy: (String) -> Unit): Boolean {
        if (!isCurrentPasteCopy(offer) || offer.status != PasteCopyStatus.READY) return false
        val text = offer.output?.take() ?: return false
        val status = try { copy(text); PasteCopyStatus.COPIED } catch (_: RuntimeException) { PasteCopyStatus.FAILED }
        if (isCurrentPasteCopy(offer)) {
            pasteCopyOffer = PasteCopyOffer(offer.producer, offer.epoch, offer.extension, offer.command, null, status)
        }
        return status == PasteCopyStatus.COPIED
    }
    private fun stopRuntime(nextOwner: Any) {
        invocationOwner = nextOwner
        val stop = runtimeStop?.second
        runtimeStop = null
        stop?.invoke()
    }
    internal fun releaseText(owner: Any) {
        if (invocationOwner === owner) { commandText?.let(reviewedText::release); commandText = null }
    }
    private fun revokeReviewedText(preservePasteCopy: Boolean = false) {
        if (!preservePasteCopy) clearPasteCopy()
        stopRuntime(Any())
        reviewedText.invalidate(); commandText = null; preparedText = null
        preparedCommandLaunch = null; invocationLaunchProperties = ordinaryLaunchProperties(emptyMap()); commandHandoffDepth = 0
    }
    internal fun reportEngineProblem(owner: Any, extension: InstalledExtension, command: ExtensionCommand,
                                     problem: ExtensionEngineProblem): Boolean {
        if (!ownsRuntime(owner, extension, command) || runtimeError != null) return false
        val epoch = launchEpoch
        // Setting the error revokes input and stops the runtime. The native
        // recovery belongs to this failed screen, not to the revoked JS owner.
        runtimeFailure = KeptText(R.string.extensions_the_javascript_engine_could_not_pass_the)
        if (launchEpoch != epoch || running?.first !== extension || running?.second !== command) return false
        runtimeTree = null
        runtimeEngineProblem = problem
        return true
    }
    fun close() { revokeReviewedText(); running = null; runtimeTree = null; runtimeError = null; runtimeToast = null; needsAi = false; runtimeStatus = ""; runtimeReady = false }

    internal companion object { val STARTING = KeptText(R.string.extensions_starting_extension) }
}
