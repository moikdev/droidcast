package dev.tinycast.android

import android.app.ActivityManager
import android.app.AppOpsManager
import android.app.usage.UsageStatsManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ApplicationInfo
import android.content.pm.LauncherApps
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import android.provider.Settings
import android.text.format.DateUtils
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** An app command's payload: `package/class`, plus `:u<serial>` for an app in another profile. */
internal data class AppTarget(val component: String, val profile: Long?) {
    val packageName get() = component.substringBefore('/')
    companion object {
        fun parse(payload: String): AppTarget {
            val profile = payload.substringAfter(PROFILE, "")
            return AppTarget(payload.substringBefore(PROFILE), profile.toLongOrNull())
        }
        fun payload(component: String, profile: Long) = component + PROFILE + profile
        private const val PROFILE = ":u"
    }
}

/** Usage times, media sessions and saved commands mean the app of this profile, never a work profile's copy. */
internal fun List<Command>.ofThisProfile() = filter { AppTarget.parse(it.payload).profile == null }

/** A temporary list shown in place of the ordinary results until the category changes. */
internal class AppView(val title: String, val commands: List<Command>, val empty: String) {
    fun results(query: String) = if (query.isBlank()) commands else CommandSearch.find(commands, query, emptySet(), emptyMap())
}

/** The right-hand text of a row whose origin or age matters more than its kind. */
internal val Command.rowNote get() = if (id.startsWith(AppActions.SHORTCUT)) tr(R.string.commands_app_shortcut) else subtitle.takeIf { kind == Kind.APP && it != AppActions.OPEN }

/** Rows outside the catalog cannot be pinned, renamed or bound to a key. */
internal val Command.isTransient get() = id in setOf("result", "web") || id.startsWith(AppActions.SHORTCUT) || id.startsWith(AppActions.PAIR) ||
    dev.tinycast.android.extensions.ExtensionDrafts.isRow(id)

internal object AppActions {
    val OPEN get() = tr(R.string.commands_open_application)
    const val RECENT = "recent-apps"
    const val HOME = "home-screen"
    const val SHORTCUT = "app-shortcut:"
    const val PAIR = "app-pair:"

    fun commands() = listOf(
        builtIn(RECENT, R.string.commands_recently_used_apps, R.string.commands_apps_by_last_use_android_does_not_say_which, icon = "app", keywords = "switch recent last used usage history windows"),
        builtIn(HOME, R.string.commands_show_home_screen, R.string.commands_leave_every_open_app_where_it_is, icon = "app", keywords = "desktop show hide others minimize home")
    )

    /** One line of an app's Actions menu. [command] keeps the app's own title and payload. */
    data class Choice(val label: String, val icon: String, val command: Command)

    /** What Actions offers for an app, besides opening it. */
    fun forApp(context: Context, command: Command): List<Choice> {
        val target = AppTarget.parse(command.payload)
        fun action(id: String, label: String, icon: String) = Choice(label, icon, Command(id, command.title, "", payload = command.payload))
        return buildList {
            if (target.profile == null) {
                add(action("app-beside", tr(R.string.commands_open_beside_another_app), "split"))
                add(action("app-restart", tr(R.string.commands_restart_from_first_screen), "arrow"))
            }
            add(action("app-shortcuts", tr(R.string.commands_show_app_shortcuts), "app"))
            add(action("app-info", tr(R.string.commands_app_info), "settings"))
            // Android's app info page offers both of these for an app in another profile.
            if (target.profile == null) {
                add(action("app-notifications", tr(R.string.commands_notification_settings), "settings"))
                if (!isSystemApp(context, target.packageName)) add(action("app-uninstall", tr(R.string.commands_uninstall), "trash"))
            }
        }
    }
    private fun isSystemApp(context: Context, packageName: String) = runCatching {
        context.packageManager.getApplicationInfo(packageName, 0).flags and ApplicationInfo.FLAG_SYSTEM != 0
    }.getOrDefault(false)

    /** Before Android 12L an adjacent launch only works from a window that is already in split screen. */
    fun canPair(sdk: Int, lowRam: Boolean) = sdk >= 32 && !lowRam

    /** Every app [first] can open beside, recently used ones first. */
    fun pairs(first: Command, recent: List<Command>, apps: List<Command>): List<Command> = (recent + apps).ofThisProfile()
        .filter { it.payload != first.payload }.distinctBy { it.id }
        .map { it.copy(id = "$PAIR${first.payload}|${it.payload}") }
}

internal object ProfileApps {
    fun user(context: Context, target: AppTarget): UserHandle? = if (target.profile == null) Process.myUserHandle()
        else context.getSystemService(UserManager::class.java).getUserForSerialNumber(target.profile)

    /** Apps in this user's other profiles, such as a work profile. Android shows a private space only to the Home app. */
    fun load(context: Context): List<Command> {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val users = context.getSystemService(UserManager::class.java)
        return launcher.profiles.filter { it != Process.myUserHandle() }.flatMap { user ->
            val serial = users.getSerialNumberForUser(user)
            runCatching { launcher.getActivityList(null, user) }.getOrDefault(emptyList())
                // Android lists apps without a screen of their own as a link to their app info.
                .filter { it.name != "android.app.AppDetailsActivity" && it.componentName.packageName != context.packageName }
                .map {
                    val label = if (Build.VERSION.SDK_INT >= 31) Languages.appName(context, it.activityInfo) { it.label } else it.label.toString()
                    val badged = context.packageManager.getUserBadgedLabel(label, user).toString()
                    val payload = AppTarget.payload("${it.componentName.packageName}/${it.name}", serial)
                    Command("app:$payload", if (badged == label) tr(R.string.commands_other_profile, label) else badged, tr(R.string.commands_other_profile_2),
                        Kind.APP, "app", it.componentName.packageName, payload)
                }
        }
    }

    fun icon(context: Context, payload: String): Drawable? {
        val target = AppTarget.parse(payload)
        val component = ComponentName.unflattenFromString(target.component) ?: return null
        if (target.profile == null) return context.packageManager.getActivityIcon(component)
        val user = user(context, target) ?: return null
        return context.getSystemService(LauncherApps::class.java).getActivityList(component.packageName, user)
            .firstOrNull { it.componentName == component }?.getBadgedIcon(0)
    }

    /** Calls [changed] whenever an app is installed, removed, enabled or disabled. Returns the way to stop. */
    fun observe(context: Context, changed: () -> Unit): () -> Unit {
        val launcher = context.getSystemService(LauncherApps::class.java)
        val callback = object : LauncherApps.Callback() {
            override fun onPackageRemoved(packageName: String, user: UserHandle) = changed()
            override fun onPackageAdded(packageName: String, user: UserHandle) = changed()
            override fun onPackageChanged(packageName: String, user: UserHandle) = changed()
            override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed()
            override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) = changed()
        }
        launcher.registerCallback(callback, Handler(Looper.getMainLooper()))
        return { launcher.unregisterCallback(callback) }
    }
}

/** Reads when apps were last used, only while the user allows usage access. Nothing is stored. */
internal object RecentApps {
    private const val PERIOD = 7 * DateUtils.DAY_IN_MILLIS

    fun allowed(context: Context): Boolean {
        val ops = context.getSystemService(AppOpsManager::class.java)
        @Suppress("DEPRECATION")
        val mode = ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.packageName)
        return mode == AppOpsManager.MODE_ALLOWED
    }

    fun lastUsed(context: Context, now: Long): Map<String, Long> =
        context.getSystemService(UsageStatsManager::class.java).queryAndAggregateUsageStats(now - PERIOD, now).mapValues { it.value.lastTimeUsed }

    /** One entry per app, newest first. An app with several launcher entries uses its [main] one. */
    fun order(apps: List<Command>, lastUsed: Map<String, Long>, now: Long, main: (String) -> String?, age: (Long) -> String): List<Command> =
        apps.ofThisProfile().groupBy { AppTarget.parse(it.payload).packageName }
            .mapNotNull { (name, entries) ->
                val time = lastUsed[name]?.takeIf { it in now - PERIOD..now } ?: return@mapNotNull null
                val component = if (entries.size > 1) main(name) else null
                time to (entries.firstOrNull { it.payload == component } ?: entries.first()).copy(subtitle = age(time))
            }.sortedByDescending { it.first }.map { it.second }

    fun load(context: Context, apps: List<Command>): List<Command> {
        val now = System.currentTimeMillis()
        return order(apps, lastUsed(context, now), now,
            main = { name -> context.packageManager.getLaunchIntentForPackage(name)?.component?.let { "${it.packageName}/${it.className}" } },
            age = { if (now - it < DateUtils.MINUTE_IN_MILLIS) tr(R.string.commands_used_just_now) else tr(R.string.commands_used, Languages.ago(now - it)) })
    }

    /** Some devices only have the full usage access list, not one page per app. */
    fun settings(context: Context) = listOf(
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
        Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS))
}

private fun MainActivity.unavailable(title: String?) {
    store.refreshApps()
    store.message = if (title == null) tr(R.string.commands_this_app_is_no_longer_available) else tr(R.string.commands_is_no_longer_available, title)
}

/** Runs an app command, or returns false when [command] is not one. */
internal fun MainActivity.runAppCommand(command: Command): Boolean {
    if (command.id.startsWith(AppActions.SHORTCUT)) { openAppShortcut(command); return true }
    if (command.id.startsWith(AppActions.PAIR)) { openPair(command); return true }
    when (command.id) {
        AppActions.RECENT -> { store.used(command.id); showRecentApps() }
        AppActions.HOME -> { store.used(command.id); open(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)) }
        "usage-access-settings" -> openAccessSettings(RecentApps.settings(this))
        "shortcut-access-settings" -> openAccessSettings(listOf(AssistantActivation.selectionIntent()))
        "app-beside" -> choosePair(command)
        "app-restart" -> openApp(command, Intent.FLAG_ACTIVITY_CLEAR_TASK)
        "app-shortcuts" -> showAppShortcuts(command)
        "app-info" -> openAppInfo(command)
        "app-notifications" -> open(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(Settings.EXTRA_APP_PACKAGE, AppTarget.parse(command.payload).packageName), tr(R.string.commands_this_device_cant_open_these_notification))
        // Android asks for confirmation and does the removal.
        "app-uninstall" -> open(Intent(Intent.ACTION_DELETE, Uri.fromParts("package", AppTarget.parse(command.payload).packageName, null)), tr(R.string.commands_this_device_cant_uninstall_apps_from_here))
        else -> return false
    }
    return true
}

internal fun MainActivity.openApp(command: Command, flags: Int = 0) {
    val target = AppTarget.parse(command.payload)
    if (target.profile == null) {
        // NEW_TASK with the launcher's own intent brings an existing task forward as it was left.
        if (!open(Intent.makeMainActivity(ComponentName.unflattenFromString(target.component)).addFlags(flags))) unavailable(command.title)
    } else inProfile(command) { launcher, user -> launcher.startMainActivity(ComponentName.unflattenFromString(target.component), user, null, null) }
}

/** With the aliases the user gave them, so a list finds an app the way search does. */
private fun MainActivity.namedApps() = store.commands().filter { it.kind == Kind.APP }

private fun MainActivity.choosePair(command: Command) {
    val lowRam = getSystemService(ActivityManager::class.java).isLowRamDevice
    if (!AppActions.canPair(Build.VERSION.SDK_INT, lowRam)) { store.message = tr(R.string.commands_opening_two_apps_side_by_side_needs_android); return }
    showList {
        val apps = namedApps()
        val recent = if (RecentApps.allowed(this)) withContext(Dispatchers.IO) { RecentApps.load(applicationContext, apps) } else emptyList()
        AppView(tr(R.string.commands_open_beside, command.title), AppActions.pairs(command, recent, apps), tr(R.string.commands_no_other_apps_to_choose))
    }
}

/** Shows a list once it is loaded, unless the user typed, opened something else or left meanwhile. */
private fun MainActivity.showList(load: suspend () -> AppView) {
    fun place() = listOf(store.query, store.category, store.dialog)
    val asked = place()
    lifecycleScope.launch { val view = load(); if (place() == asked) store.showAppView(view) }
}

private fun MainActivity.openPair(command: Command) {
    val first = command.id.removePrefix(AppActions.PAIR).substringBefore('|')
    listOf(first, command.payload).forEach { payload ->
        val exists = runCatching { packageManager.getActivityInfo(ComponentName.unflattenFromString(payload)!!, 0) }.isSuccess
        if (!exists) return unavailable(store.apps.firstOrNull { it.payload == payload }?.title)
    }
    startActivity(AppPairActivity.intent(this, first, command.payload))
}

private fun MainActivity.openAppInfo(command: Command) {
    val target = AppTarget.parse(command.payload)
    if (target.profile == null) {
        if (!open(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", target.packageName, null)).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)))
            unavailable(command.title)
    } else inProfile(command) { launcher, user -> launcher.startAppDetailsActivity(ComponentName.unflattenFromString(target.component), user, null, null) }
}

private fun MainActivity.inProfile(command: Command, start: (LauncherApps, UserHandle) -> Unit) {
    val user = ProfileApps.user(this, AppTarget.parse(command.payload)) ?: return unavailable(command.title)
    try { start(getSystemService(LauncherApps::class.java), user); finish() }
    catch (_: ActivityNotFoundException) { unavailable(command.title) }
    catch (_: SecurityException) { unavailable(command.title) }
    catch (_: IllegalStateException) { store.message = tr(R.string.commands_turn_on_or_unlock_this_profile_first) }
}

/** Keeps the palette open, so Back returns to it. */
private fun MainActivity.openAccessSettings(intents: List<Intent>) {
    if (intents.none { runCatching { startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess })
        store.message = tr(R.string.this_device_cant_open_that_settings_page)
}

/** Continues to the list when the user comes back having given the access it needs. */
internal fun MainActivity.resumeAppAccess() {
    if (store.dialog == "usage-access" && RecentApps.allowed(this)) showRecentApps()
    if (store.dialog == "shortcut-access" && getSystemService(LauncherApps::class.java).hasShortcutHostPermission()) store.actionCommand?.let(::showAppShortcuts)
}

private fun MainActivity.showRecentApps() {
    if (!RecentApps.allowed(this)) { store.dialog = "usage-access"; return }
    showList {
        val apps = namedApps()
        val recent = withContext(Dispatchers.IO) { RecentApps.load(applicationContext, apps) }
        AppView(tr(R.string.commands_recently_used), recent, tr(R.string.commands_android_reports_no_app_use_in_the_last_7))
    }
}

private fun MainActivity.showAppShortcuts(command: Command) {
    val launcher = getSystemService(LauncherApps::class.java)
    if (!launcher.hasShortcutHostPermission()) { store.actionCommand = command; store.dialog = "shortcut-access"; return }
    val target = AppTarget.parse(command.payload)
    val user = ProfileApps.user(this, target) ?: return unavailable(command.title)
    // Android does not answer for a stopped profile, which is not the same as no shortcuts.
    if (!getSystemService(UserManager::class.java).isUserUnlocked(user)) { store.message = tr(R.string.commands_turn_on_or_unlock_this_profile_first); return }
    val query = LauncherApps.ShortcutQuery().setPackage(target.packageName).setQueryFlags(LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC)
    showList {
        val found = withContext(Dispatchers.IO) { runCatching { launcher.getShortcuts(query, user) }.getOrNull() }
        val rows = found.orEmpty().filter { it.isEnabled }.sortedWith(compareBy({ !it.isDeclaredInManifest }, { it.rank })).map {
            Command(AppActions.SHORTCUT + it.id, (it.longLabel ?: it.shortLabel ?: it.id).toString(), command.title, icon = "app", payload = command.payload)
        }
        AppView(tr(R.string.commands_shortcuts, command.title), rows,
            if (found == null) tr(R.string.commands_android_could_not_list_these_shortcuts) else tr(R.string.commands_publishes_no_shortcuts, command.title))
    }
}

private fun MainActivity.openAppShortcut(command: Command) = inProfile(command) { launcher, user ->
    launcher.startShortcut(AppTarget.parse(command.payload).packageName, command.id.removePrefix(AppActions.SHORTCUT), null, null, user)
}
