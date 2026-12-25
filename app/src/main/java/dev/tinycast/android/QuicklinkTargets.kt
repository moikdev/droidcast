package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.net.URLDecoder

/**
 * A quicklink's chosen app is part of its link, as the restricted `intent:` form that [LinkTarget] already checks.
 * Backups carry it without a new format, and an older Droidcast opens it the same way.
 */
internal object QuicklinkApps {
    private const val MARK = "#Intent;scheme="
    private const val PACKAGE = ";package="
    private const val END = ";end"

    class App(val id: String, val label: String)

    /** The link as people write it, and the app it opens with. Any other `intent:` link is left as it is. */
    fun split(body: String): Pair<String, String?> {
        val whole = body to null
        if (!body.startsWith("intent:", ignoreCase = true) || !body.endsWith(END)) return whole
        val mark = body.lastIndexOf(MARK)
        if (mark < 0) return whole
        val fields = body.substring(mark + MARK.length, body.length - END.length)
        val scheme = fields.substringBefore(PACKAGE)
        val app = fields.substringAfter(PACKAGE, "")
        if (scheme.any { it == ';' || it == '=' } || !LinkTarget.isPackage(app)) return whole
        return "$scheme:${body.substring("intent:".length, mark)}" to app
    }

    fun join(link: String, app: String): String {
        val target = LinkTarget.parse(link)
        return "intent:${target.uri.substringAfter(':')}$MARK${target.scheme}$PACKAGE$app$END"
    }

    /** Null when the app is not installed. */
    fun label(context: Context, app: String): String? = try {
        context.packageManager.run { getApplicationLabel(getApplicationInfo(app, 0)).toString() }
    } catch (_: PackageManager.NameNotFoundException) { null }

    /** Every installed app that takes [intent], including browsers that are not the default. */
    @Suppress("DEPRECATION")
    fun accepting(context: Context, intent: Intent): List<App> = context.packageManager
        .queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY or PackageManager.MATCH_ALL)
        .filter { it.activityInfo.exported && it.activityInfo.packageName != context.packageName }
        .distinctBy { it.activityInfo.packageName }
        .map { App(it.activityInfo.packageName, it.activityInfo.applicationInfo.loadLabel(context.packageManager).toString()) }
        .sortedBy { it.label.lowercase() }
}

/**
 * What a file quicklink saves: a name, never the address or access Android gave this device. [QuicklinkFiles] keeps those.
 */
internal data class QuicklinkFile(val name: String, val folder: Boolean, val app: String? = null) {
    val body get() = (if (folder) FOLDER else FILE) + TemplateEngine.percentEncode(name) + app?.let { "#$it" }.orEmpty()

    companion object {
        private const val FILE = "droidcast-file:"
        private const val FOLDER = "droidcast-folder:"
        private const val MAX_NAME = 512
        /** One character is at most three bytes, written as `%xx` each. */
        private const val MAX_WRITTEN = (MAX_NAME + 1) * 9
        private val cutEscape = Regex("%.?$")

        fun parse(body: String): QuicklinkFile? {
            val folder = body.startsWith(FOLDER)
            if (!folder && !body.startsWith(FILE)) return null
            // Every search reads each name again, and a backup can hold megabytes of them.
            val written = body.substringAfter(':').substringBefore('#').let { if (it.length <= MAX_WRITTEN) it else it.take(MAX_WRITTEN).replace(cutEscape, "") }
            val name = try { URLDecoder.decode(written, "UTF-8") } catch (_: IllegalArgumentException) { written }
            return QuicklinkFile(name.replace(Regex("\\p{Cntrl}"), " ").take(MAX_NAME).ifBlank { if (folder) "Folder" else "Document" },
                folder, body.substringAfter('#', "").takeIf { !folder && LinkTarget.isPackage(it) })
        }
    }
}

/** The part of the link editor's draft that the plain text field cannot hold. */
internal class QuicklinkDraft(body: String, icon: String = "", hidden: Boolean = false) {
    private val parts = QuicklinkApps.split(body)
    var file by mutableStateOf(QuicklinkFile.parse(body))
    var app by mutableStateOf(if (file != null) file?.app else parts.second)
    /** Set when a file is chosen in this editor; an untouched one keeps its saved address. */
    var chosen by mutableStateOf<String?>(null)
    var icon by mutableStateOf(icon)
    var hidden by mutableStateOf(hidden)
    val link = if (file != null) "" else parts.first

    fun body(link: String): String {
        file?.let { return it.copy(app = app.takeUnless { _ -> it.folder }).body }
        val written = if (isBareHost(link.trim())) "https://${link.trim()}" else link
        return app?.let { QuicklinkApps.join(written, it) } ?: written
    }

    companion object {
        /**
         * `github.com/a` is how people write a website down. Ported from Tinycast's QuicklinkDestination
         * (AGPL-3.0-or-later, Copyright (C) 2026 Abue Ammar).
         */
        fun isBareHost(value: String): Boolean {
            // Spaces after the host are fine: a placeholder can contain them.
            var host = value.takeWhile { it !in "/?#" }
            // An email address: the message about mailto: helps more than a website that opens.
            if ('@' in host) return false
            if (':' in host) {
                val port = host.substringAfter(':')
                if (port.isEmpty() || !port.all(Char::isDigit)) return false
                host = host.substringBefore(':')
            }
            val labels = host.split('.')
            // A letter-only ending keeps version numbers and decimals out.
            return labels.size >= 2 && labels.none(String::isEmpty) && labels.last().let { it.length >= 2 && it.all(Char::isLetter) }
        }
    }
}

/** The launcher row for a saved quicklink. */
internal fun quicklinkCommand(item: SavedItem): Command {
    val file = QuicklinkFile.parse(item.body)
    val shown = quicklinkText(item.body)
    return Command(item.id, item.title, if (file == null) shown else "${if (file.folder) tr(R.string.folder) else tr(R.string.file)} · $shown", Kind.LINK,
        item.icon.ifEmpty { quicklinkGlyph(file) }, shown, item.body, item.alias)
}

internal fun quicklinkGlyph(file: QuicklinkFile?) = if (file == null) "link" else if (file.folder) "folder" else "note"

/** A link without its app, or a file's name. */
internal fun quicklinkText(body: String): String = QuicklinkFile.parse(body)?.name ?: QuicklinkApps.split(body).first

internal data class QuicklinkAction(val label: String, val key: String, val perform: () -> Unit)

internal fun quicklinkActions(store: PaletteStore, command: Command, run: (Command) -> Unit): List<QuicklinkAction> {
    if (command.kind != Kind.LINK) return emptyList()
    val app = QuicklinkFile.parse(command.payload).let { if (it != null) it.app else QuicklinkApps.split(command.payload).second }
    val hidden = store.links.firstOrNull { it.id == command.id }?.hidden == true
    return listOfNotNull(
        if (app == null) null else QuicklinkAction(tr(R.string.launcher_open_with_default_app), "Ctrl Enter") {
            run(Command("link-default-app", command.title, "", payload = command.id, argument = command.argument))
        },
        QuicklinkAction(tr(R.string.launcher_duplicate_quicklink), "") { store.duplicateQuicklink(command.id) },
        QuicklinkAction(tr(if (hidden) R.string.itemfiles_show_in_main_search else R.string.itemfiles_hide_from_main_search), "") { store.setQuicklinkHidden(command.id, !hidden) })
}
