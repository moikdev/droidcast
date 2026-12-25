package dev.tinycast.android.extensions

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.ResolveInfo
import dev.tinycast.android.KeptText
import dev.tinycast.android.PasteResult
import dev.tinycast.android.PasteTarget
import dev.tinycast.android.R
import org.json.JSONArray
import org.json.JSONObject

/** Every call Droidcast does not answer fails with the name an extension author knows it by. */
internal fun unsupportedApi(api: String, method: String): String {
    val (name, reason) = when (api) {
        "proc" -> "child_process" to "Android does not run other programs for an extension"
        "websocket" -> "WebSocket" to null
        "dns" -> "dns.$method" to null
        "zlib", "fs", "os", "crypto" -> "$api.$method" to null
        "system" -> when (method) {
            "selectedFinderItems" -> "getSelectedFinderItems" to "Android does not share the files selected in another app"
            "frontmostApplication" -> "getFrontmostApplication" to "Android does not tell an app what is open behind it"
            "showInFinder" -> "showInFinder" to "extension files are private to Droidcast"
            "trash" -> "trash" to "Android has no shared Trash"
            else -> method to null
        }
        "feedback", "window", "clipboard", "storage", "cache" -> method to null
        else -> "$api.$method" to null
    }
    return "$name is not supported on Android" + (reason?.let { ": $it" } ?: "") + "."
}

/** The screen that shows a running command. Calls arrive on the main thread from the current command only. */
internal interface ExtensionScreen {
    fun openPreferences()
    /** Empties the visible search field and returns its change handler, if a search field is visible. */
    fun clearSearch(root: JSONObject?): String?
    fun popToRoot(clearSearch: Boolean, message: String?)
    /** The app behind the palette, or null when this command may only offer a copy. */
    suspend fun pasteTarget(): PasteTarget?
    /** Moves the palette out of the way, pastes, and closes the palette once [finished] returns. */
    suspend fun paste(target: PasteTarget, label: String, text: String, finished: suspend () -> Unit): PasteResult
    /** Says something in the launcher, where the person is after leaving the command. */
    fun tell(message: String)
}

/** Launchable apps as Raycast `Application` values. A package name stands in for the bundle ID and path. */
internal object ExtensionApplications {
    private fun json(context: Context, found: List<ResolveInfo>): List<JSONObject> = found.map { it.activityInfo }
        .filter { it.packageName != context.packageName }.distinctBy { it.packageName }.map {
            val name = it.applicationInfo.loadLabel(context.packageManager).toString()
            JSONObject().put("name", name).put("localizedName", name).put("path", it.packageName).put("bundleId", it.packageName)
        }.sortedBy { it.getString("name").lowercase() }

    @Suppress("DEPRECATION")
    fun list(context: Context, extension: InstalledExtension, target: String?): JSONArray = JSONArray(json(context, if (target == null)
        context.packageManager.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        else context.packageManager.queryIntentActivities(view(context, extension, target), android.content.pm.PackageManager.MATCH_ALL)))

    @Suppress("DEPRECATION")
    fun default(context: Context, extension: InstalledExtension, target: String): JSONObject {
        val found = context.packageManager.resolveActivity(view(context, extension, target), android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        // "android" is the system's own chooser, which means nothing is the default.
        return json(context, listOfNotNull(found?.takeIf { it.activityInfo.packageName != "android" })).firstOrNull() ?: throw HostFailure(KeptText(R.string.extensions_no_default_app_opens_this))
    }

    private fun view(context: Context, extension: InstalledExtension, target: String) =
        if (ExtensionFiles.isPath(target)) ExtensionFiles.view(context, extension, target)
        else Intent(Intent.ACTION_VIEW, extensionLinkUri(target)).addCategory(Intent.CATEGORY_BROWSABLE)

    /** Naming an app, or asking for one by package name, reveals whether it is installed. */
    fun needsAppList(target: String, app: String?) = app != null || ':' !in target && !ExtensionFiles.isPath(target)

    fun open(context: Context, extension: InstalledExtension, target: String, app: String?) {
        val packages = context.packageManager
        if (app == null) {
            if (ExtensionFiles.isPath(target)) return start(context, view(context, extension, target))
            if (!target.contains(':')) packages.getLaunchIntentForPackage(target)?.let { return start(context, it) }
            // Extensions fall back to such a link when another extension is missing.
            if (target.startsWith("raycast://", true)) {
                val named = Regex("raycast://extensions/[\\w.-]+/([\\w.-]+).*", RegexOption.IGNORE_CASE).matchEntire(target)?.groupValues?.get(1)
                throw HostFailure(if (named == null) KeptText(R.string.extensions_droidcast_cannot_open_raycast_links) else KeptText(R.string.extensions_droidcast_cannot_open_raycast_links_look_for, named))
            }
            return openExtensionLink(context, target)
        }
        // Extensions name an app by bundle ID, path or title. Only a package name exists here.
        if (packages.getLaunchIntentForPackage(app) == null) throw HostFailure(KeptText(R.string.extensions_the_app_is_not_installed_on_this_device, app.take(100)))
        start(context, view(context, extension, target).setPackage(app))
    }

    fun openWith(context: Context, extension: InstalledExtension, target: String) = start(context, Intent.createChooser(view(context, extension, target), null))

    private fun start(context: Context, intent: Intent) {
        try { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        catch (_: ActivityNotFoundException) { throw HostFailure(if (intent.type == null) KeptText(R.string.extensions_no_app_can_open_this_link) else KeptText(R.string.extensions_no_app_on_this_device_can_open_this_kind_of)) }
        catch (_: SecurityException) { throw HostFailure(KeptText(R.string.extensions_android_could_not_open_this)) }
    }
}

/** `updateCommandMetadata` text for a launcher row, or null to restore the default. */
internal fun commandSubtitle(metadata: JSONObject?): String? {
    val value = metadata?.opt("subtitle") ?: return null
    if (value == JSONObject.NULL) return null
    require(value is String) { "updateCommandMetadata needs a text subtitle" }
    return value.map { if (it.isISOControl()) ' ' else it }.joinToString("").trim().take(200).ifEmpty { null }
}

/** Stores one Cache write, dropping the least recently written entries once the extension's caches are full. */
internal fun writeCache(caches: JSONObject, namespace: String, key: String, value: String?, limit: Int = 4 * 1024 * 1024) {
    require(value == null || namespace.length.toLong() + key.length + value.length <= limit) { "This Cache entry exceeds the Android limit" }
    val values = caches.optJSONObject(namespace) ?: JSONObject()
    values.remove(key)
    if (value == null) { if (values.length() == 0) caches.remove(namespace); return }
    values.put(key, value); caches.put(namespace, values)
    fun size() = caches.keys().asSequence().sumOf { name -> caches.getJSONObject(name).let { entries -> name.length + entries.keys().asSequence().sumOf { it.length + entries.getString(it).length } } }
    var used = size()
    for (name in caches.keys().asSequence().toList().sortedBy { it == namespace }) {
        val entries = caches.getJSONObject(name)
        for (old in entries.keys().asSequence().toList()) {
            if (used <= limit) return
            if (name == namespace && old == key) continue
            used -= old.length + entries.getString(old).length
            entries.remove(old)
        }
        if (entries.length() == 0) { used -= name.length; caches.remove(name) }
    }
}
