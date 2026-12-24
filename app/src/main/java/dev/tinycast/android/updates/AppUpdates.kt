package dev.tinycast.android.updates

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.tinycast.android.R
import dev.tinycast.android.tr
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.UUID

internal enum class UpdatePhase { IDLE, CHECKING, CURRENT, AVAILABLE, DOWNLOADING, VERIFYING, READY, APPROVAL, INSTALLING, CONFIRM, CANCELLING, COMPLETE, ERROR }
private fun whenReady() = tr(R.string.custom_check_for_a_new_nightly_when_youre_ready)
internal data class UpdateState(val phase: UpdatePhase = UpdatePhase.IDLE, val candidate: UpdateCandidate? = null,
    val bytes: Long = 0, val verified: Boolean = false,
    /** Reads its text again when the language changes. */
    val text: () -> String = ::whenReady) {
    val message get() = text()
    val busy get() = phase in setOf(UpdatePhase.CHECKING, UpdatePhase.DOWNLOADING, UpdatePhase.VERIFYING, UpdatePhase.INSTALLING, UpdatePhase.CONFIRM, UpdatePhase.CANCELLING)
}

private class InstallerStateLost : IllegalStateException() { override val message get() = tr(R.string.custom_could_not_save_installer_state) }

/** One process-wide owner across palette/settings/activity replacement. No automatic network checks. */
internal object Updates {
    private var instance: AppUpdates? = null
    @Synchronized fun get(context: Context): AppUpdates = instance ?: AppUpdates(context.applicationContext).also { instance = it }
}

internal class AppUpdates(
    private val context: Context,
    private val source: UpdateSource = GithubUpdates(),
    private val directory: File = File(context.filesDir, "app-updates")
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val mutex = Mutex()
    private var operation: Job? = null
    private var epoch = 0L
    private var recovered = false
    private var working by mutableStateOf(false)
    val busy get() = working || state.busy
    private val prefs = context.getSharedPreferences(directory.name, Context.MODE_PRIVATE)
    private val apk get() = File(directory, "verified.apk")
    private val partial get() = File(directory, "download.part")
    private val record get() = File(directory, "staged.json")
    private val installer get() = context.packageManager.packageInstaller
    var state by mutableStateOf(UpdateState()); private set
    var installed by mutableStateOf(installedIdentity()); private set
    var approvalGranted by mutableStateOf(context.packageManager.canRequestPackageInstalls()); private set
    private var confirmation: Intent? = null
    var confirmEveryUpdate by mutableStateOf(prefs.getBoolean("confirm-every-update", true)); private set
    fun chooseConfirmation(value: Boolean) {
        if (state.busy || operation?.isActive == true) return
        if (prefs.edit().putBoolean("confirm-every-update", value).commit()) confirmEveryUpdate = value
        else state = state.copy(text = { tr(R.string.custom_could_not_save_update_preferences) })
    }

    @Suppress("DEPRECATION")
    private fun identity(info: PackageInfo): ArchiveIdentity {
        val certificates = if (Build.VERSION.SDK_INT >= 28) info.signingInfo?.apkContentsSigners.orEmpty() else info.signatures.orEmpty()
        return ArchiveIdentity(info.packageName, if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong(),
            info.versionName.orEmpty(), certificates.map { digest(it.toByteArray()) }.toSet(), info.applicationInfo?.minSdkVersion ?: Int.MAX_VALUE)
    }
    @Suppress("DEPRECATION")
    private fun signingFlags() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES
    private fun installedIdentity() = identity(context.packageManager.getPackageInfo(context.packageName, signingFlags()))
    private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it.toInt() and 255) }
    private suspend fun fileHash(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) { currentCoroutineContext().ensureActive(); val n = input.read(buffer); if (n < 0) break; hash.update(buffer, 0, n) }
        }
        return hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
    private suspend fun verify(candidate: UpdateCandidate, file: File) = withContext(Dispatchers.IO) {
        must(file.length() == candidate.manifest.bytes, R.string.custom_downloaded_apk_is_incomplete)
        must(fileHash(file) == candidate.manifest.sha256, R.string.custom_apk_checksum_verification_failed)
        val archive = context.packageManager.getPackageArchiveInfo(file.path, signingFlags()) ?: throw UpdateProblem(R.string.custom_downloaded_file_is_not_a_valid_apk)
        UpdatePolicy.verifyArchive(candidate.manifest, identity(archive), installedIdentity(), Build.VERSION.SDK_INT)
    }
    private fun operate(phase: UpdatePhase, work: suspend () -> Unit) {
        if (operation?.isActive == true || busy) return
        epoch++; working = true
        operation = scope.launch {
            try {
                mutex.withLock {
                    val before = state.text
                    state = state.copy(phase = phase, text = { when (phase) {
                        UpdatePhase.CHECKING -> tr(R.string.custom_looking_for_a_newer_official_nightly)
                        UpdatePhase.DOWNLOADING -> tr(R.string.custom_downloading_the_apk_you_can_cancel_at_any)
                        UpdatePhase.VERIFYING -> tr(R.string.custom_checking_the_saved_apk_before_offering)
                        UpdatePhase.INSTALLING -> tr(R.string.custom_preparing_the_verified_apk_for_android)
                        else -> before()
                    } })
                    try { work() }
                    catch (_: TimeoutCancellationException) {
                        state = state.copy(phase = if (state.verified) UpdatePhase.READY else UpdatePhase.ERROR, text = { tr(R.string.custom_the_update_request_timed_out_please_try) })
                    }
                    catch (_: CancellationException) {
                        if (state.phase != UpdatePhase.CANCELLING && !hasSession())
                            state = state.copy(phase = if (state.verified) UpdatePhase.READY else UpdatePhase.AVAILABLE, text = { tr(R.string.custom_operation_cancelled) })
                    }
                    catch (error: Exception) {
                        state = state.copy(phase = if (state.verified) UpdatePhase.READY else UpdatePhase.ERROR,
                            text = { error.message?.take(300) ?: tr(R.string.custom_update_failed_please_try_again) })
                    }
                    finally { withContext(NonCancellable + Dispatchers.IO) { partial.delete() } }
                }
            } finally { working = false }
        }
    }
    fun check() = operate(UpdatePhase.CHECKING) {
        if (!recovered) {
            val saved = recoverState()
            recovered = true
            if (saved.phase in setOf(UpdatePhase.READY, UpdatePhase.COMPLETE)) { state = saved; return@operate }
        }
        val candidate = withTimeout(60_000) { source.newest() }
        installed = installedIdentity()
        if (candidate == null || candidate.manifest.versionCode <= installed.versionCode) {
            withContext(Dispatchers.IO) { clearStage() }
            state = UpdateState(UpdatePhase.CURRENT, text = { tr(R.string.custom_no_newer_updater_ready_nightly_is_published) })
        } else if (state.verified && state.candidate?.manifest == candidate.manifest) {
            verifyForInstall(candidate)
            state = UpdateState(UpdatePhase.READY, candidate, candidate.manifest.bytes, true, { tr(R.string.custom_the_downloaded_update_is_still_current_and) })
        } else {
            withContext(Dispatchers.IO) { clearStage() }
            state = UpdateState(UpdatePhase.AVAILABLE, candidate, text = { tr(R.string.custom_a_newer_nightly_is_available) })
        }
    }
    fun download() {
        val candidate = state.candidate ?: return
        if (state.verified) return
        operate(UpdatePhase.DOWNLOADING) {
            must(candidate.manifest.versionCode > installedIdentity().versionCode, R.string.custom_this_build_is_already_installed_or_older)
            val request = epoch
            withContext(Dispatchers.IO) { directory.mkdirs(); clearStage() }
            must(source.checksum(candidate) == candidate.manifest.sha256, R.string.custom_release_checksum_does_not_match_the_update)
            var last = 0L
            source.download(candidate, partial) { bytes ->
                val now = System.nanoTime()
                if (now - last >= 100_000_000 || bytes == candidate.manifest.bytes) {
                    last = now
                    scope.launch { if (request == epoch && state.phase == UpdatePhase.DOWNLOADING) state = state.copy(bytes = bytes) }
                }
            }
            state = state.copy(phase = UpdatePhase.VERIFYING, bytes = candidate.manifest.bytes, text = { tr(R.string.custom_checking_the_checksum_package_version_and) })
            verify(candidate, partial)
            withContext(Dispatchers.IO) {
                currentCoroutineContext().ensureActive()
                Files.move(partial.toPath(), apk.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                val json = candidate.manifest.json().put("tag", candidate.release.tag).put("title", candidate.release.title)
                    .put("notes", candidate.release.notes).put("published", candidate.release.published)
                val temp = File(directory, "staged.tmp")
                FileOutputStream(temp).use { it.write(json.toString().toByteArray(Charsets.UTF_8)); it.fd.sync() }
                Files.move(temp.toPath(), record.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
            }
            state = state.copy(phase = UpdatePhase.READY, verified = true, text = { tr(R.string.custom_verified_and_ready_to_install) })
        }
    }
    private fun clearStage() { partial.delete(); apk.delete(); record.delete(); File(directory, "staged.tmp").delete() }
    private fun hasSession() = prefs.getInt("session", -1) >= 0
    private fun clearSession() { check(prefs.edit().remove("session").remove("token").commit()) { throw InstallerStateLost() }; confirmation = null }
    private fun abandon() {
        val id = prefs.getInt("session", -1)
        if (id >= 0 && installer.getSessionInfo(id) != null) installer.abandonSession(id)
        clearSession()
    }
    fun refresh() {
        approvalGranted = context.packageManager.canRequestPackageInstalls()
        installed = installedIdentity()
        if (state.phase == UpdatePhase.APPROVAL && approvalGranted) state = state.copy(phase = UpdatePhase.READY, text = { tr(R.string.custom_android_approval_enabled_choose_install) })
        if (state.phase != UpdatePhase.IDLE || operation?.isActive == true) return
        operate(UpdatePhase.VERIFYING) { state = recoverState(); recovered = true }
    }
    private suspend fun recoverState(): UpdateState {
        try {
            val candidate = withContext(Dispatchers.IO) {
                partial.delete(); File(directory, "staged.tmp").delete()
                if (!record.isFile) { apk.delete(); null } else {
                    must(record.length() <= 64 * 1024, R.string.custom_saved_update_metadata_is_invalid)
                    val json = JSONObject(record.readText())
                    val manifest = decodeManifest(json)
                    val release = NightlyRelease(json.getString("tag"), json.getString("title"), json.getString("notes"), json.getString("published"),
                        listOf(UpdateAsset(manifest.apk, UpdatePolicy.assetUrl(json.getString("tag"), manifest.apk), manifest.bytes),
                            UpdateAsset(UpdatePolicy.CHECKSUMS, UpdatePolicy.assetUrl(json.getString("tag"), UpdatePolicy.CHECKSUMS), 1)))
                    UpdatePolicy.candidate(release, manifest)
                }
            }
            return if (candidate == null) {
                withContext(Dispatchers.IO) { if (hasSession()) abandon() }
                UpdateState()
            } else if (installedIdentity().versionCode >= candidate.manifest.versionCode) {
                withContext(Dispatchers.IO) { clearStage(); clearSession() }
                UpdateState(UpdatePhase.COMPLETE, text = { tr(R.string.custom_droidcast_was_updated_your_data_stays_on) })
            } else {
                withContext(Dispatchers.IO) { if (hasSession()) abandon() }
                verify(candidate, apk)
                UpdateState(UpdatePhase.READY, candidate, candidate.manifest.bytes, true, { tr(R.string.custom_verified_download_recovered_choose_install) })
            }
        } catch (error: Exception) {
            if (error !is CancellationException) withContext(NonCancellable + Dispatchers.IO) { clearStage() }
            throw error
        }
    }
    fun approvalIntent(): Intent? {
        if (busy || !state.verified) return null
        state = state.copy(phase = UpdatePhase.APPROVAL, text = { tr(R.string.custom_allow_updates_from_droidcast_in_android_then) })
        return Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
    }
    private suspend fun verifyForInstall(candidate: UpdateCandidate) {
        try { verify(candidate, apk) }
        catch (error: Exception) {
            if (error !is CancellationException) {
                withContext(NonCancellable + Dispatchers.IO) { clearStage() }
                state = state.copy(verified = false)
            }
            throw error
        }
    }
    fun install() {
        val candidate = state.candidate ?: return
        if (!state.verified) return
        approvalGranted = context.packageManager.canRequestPackageInstalls()
        if (!approvalGranted) { state = state.copy(phase = UpdatePhase.APPROVAL, text = { tr(R.string.custom_allow_app_updates_from_droidcast_in_android) }); return }
        operate(UpdatePhase.INSTALLING) {
            verifyForInstall(candidate)
            var sessionId = -1
            var committed = false
            try {
                withContext(Dispatchers.IO) {
                    val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
                        setAppPackageName(UpdatePolicy.PACKAGE); setSize(candidate.manifest.bytes)
                        setInstallReason(PackageManager.INSTALL_REASON_USER)
                        if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(if (confirmEveryUpdate) PackageInstaller.SessionParams.USER_ACTION_REQUIRED else PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
                        if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
                    }
                    sessionId = installer.createSession(params)
                    installer.openSession(sessionId).use { session ->
                        session.openWrite("base.apk", 0, candidate.manifest.bytes).use { out ->
                            val hash = MessageDigest.getInstance("SHA-256"); var bytes = 0L
                            apk.inputStream().use { input ->
                                val buffer = ByteArray(64 * 1024)
                                while (true) {
                                    currentCoroutineContext().ensureActive()
                                    val n = input.read(buffer); if (n < 0) break
                                    bytes += n; must(bytes <= candidate.manifest.bytes, R.string.custom_staged_apk_changed)
                                    hash.update(buffer, 0, n); out.write(buffer, 0, n)
                                }
                            }
                            must(bytes == candidate.manifest.bytes && hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == candidate.manifest.sha256, R.string.custom_staged_apk_changed)
                            session.fsync(out)
                        }
                        currentCoroutineContext().ensureActive()
                        withContext(NonCancellable) {
                            val token = UUID.randomUUID().toString()
                            check(prefs.edit().putInt("session", sessionId).putString("token", token).commit()) { throw InstallerStateLost() }
                            val intent = Intent(context, UpdateInstallReceiver::class.java)
                                .setAction("dev.droidcast.UPDATE_STATUS").setData(Uri.parse("droidcast-update://result/$token"))
                            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                            val result = PendingIntent.getBroadcast(context, sessionId, intent, flags)
                            session.commit(result.intentSender)
                            committed = true
                        }
                    }
                }
                if (state.phase != UpdatePhase.CANCELLING) state = state.copy(phase = UpdatePhase.INSTALLING, text = { tr(R.string.custom_waiting_for_androids_installer) })
            } catch (error: IllegalArgumentException) {
                if (!committed) {
                    withContext(NonCancellable + Dispatchers.IO) { clearStage() }
                    state = state.copy(verified = false)
                }
                throw error
            } finally {
                if (!committed && sessionId >= 0) withContext(NonCancellable + Dispatchers.IO) {
                    runCatching { installer.abandonSession(sessionId) }; clearSession()
                }
            }
        }
    }
    fun cancel() {
        if (state.phase == UpdatePhase.CANCELLING) return
        val previous = operation
        epoch++; state = state.copy(phase = UpdatePhase.CANCELLING, text = { tr(R.string.custom_cancelling) })
        previous?.cancel()
        operation = scope.launch {
            previous?.join()
            mutex.withLock {
                try {
                    withContext(Dispatchers.IO) { abandon(); partial.delete() }
                    installed = installedIdentity()
                    state = if (state.candidate?.manifest?.versionCode?.let { installed.versionCode >= it } == true)
                        UpdateState(UpdatePhase.COMPLETE, text = { tr(R.string.custom_android_completed_the_update) })
                    else state.copy(phase = if (state.verified) UpdatePhase.READY else if (state.candidate != null) UpdatePhase.AVAILABLE else UpdatePhase.IDLE, text = { tr(R.string.custom_cancelled_you_can_try_again) })
                } catch (_: Exception) { state = state.copy(phase = UpdatePhase.ERROR, text = { tr(R.string.custom_android_is_still_handling_this_installation) }) }
            }
        }
    }
    fun confirm(context: Context) {
        if (state.phase != UpdatePhase.CONFIRM) return
        val intent = confirmation ?: run { state = state.copy(text = { tr(R.string.custom_installer_confirmation_expired_cancel_and) }); return }
        try { context.startActivity(Intent(intent)) }
        catch (_: Exception) { state = state.copy(text = { tr(R.string.custom_androids_installer_could_not_be_opened) }) }
    }
    private fun matchesResult(intent: Intent): Boolean {
        val token = prefs.getString("token", null) ?: return false
        return intent.action == "dev.droidcast.UPDATE_STATUS" && intent.data?.toString() == "droidcast-update://result/$token" &&
            intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2) == prefs.getInt("session", -1)
    }
    fun receive(intent: Intent): Job = scope.launch {
        if (!matchesResult(intent) || state.phase == UpdatePhase.CANCELLING) return@launch
        try { mutex.withLock {
            val token = prefs.getString("token", null) ?: return@withLock
            val id = prefs.getInt("session", -1)
            if (intent.action != "dev.droidcast.UPDATE_STATUS" || intent.data?.toString() != "droidcast-update://result/$token" ||
                intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -2) != id || state.phase == UpdatePhase.CANCELLING) return@withLock
            when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, Int.MIN_VALUE)) {
                PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                    @Suppress("DEPRECATION") val next = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                    if (next != null) { confirmation = next; state = state.copy(phase = UpdatePhase.CONFIRM, text = { tr(R.string.custom_android_needs_your_confirmation_continue) }) }
                    else state = state.copy(phase = UpdatePhase.ERROR, text = { tr(R.string.custom_android_did_not_provide_an_installation) })
                }
                PackageInstaller.STATUS_SUCCESS -> {
                    withContext(Dispatchers.IO) { clearSession(); clearStage() }
                    installed = installedIdentity(); state = UpdateState(UpdatePhase.COMPLETE, text = { tr(R.string.custom_update_installed) })
                }
                else -> {
                    withContext(Dispatchers.IO) { clearSession() }
                    state = state.copy(phase = if (state.verified) UpdatePhase.READY else UpdatePhase.ERROR,
                        text = if (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -99) == PackageInstaller.STATUS_FAILURE_ABORTED)
                            ({ tr(R.string.custom_installation_cancelled_verified_download) }) else ({ tr(R.string.custom_android_could_not_install_this_update_you) }))
                }
            }
        } } catch (error: Exception) {
            if (error is CancellationException) throw error
            state = state.copy(phase = UpdatePhase.ERROR, text = { tr(R.string.custom_could_not_save_androids_installation_result) })
        }
    }
    fun report(text: () -> String) { state = state.copy(text = text) }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val pending = goAsync()
        // The non-exported receiver accepts only the explicit mutable PendingIntent
        // created for the persisted session/token. No external action is registered.
        val updates = Updates.get(context)
        updates.receive(intent).invokeOnCompletion { pending.finish() }
    }
}
