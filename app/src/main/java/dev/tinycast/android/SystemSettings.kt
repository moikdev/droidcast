package dev.tinycast.android

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.StringRes

enum class SettingsPackageArgument { NONE, DATA, EXTRA }

data class SettingsDestination(
    val id: String,
    @StringRes private val titleId: Int,
    @StringRes private val descriptionId: Int,
    val action: String,
    val keywords: String,
    val packageArgument: SettingsPackageArgument = SettingsPackageArgument.NONE
) {
    val title get() = tr(titleId)
    fun command() = builtIn(id, titleId, descriptionId, icon = "settings", keywords = keywords)

    fun intent(packageName: String) = Intent(action).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP).apply {
        when (packageArgument) {
            SettingsPackageArgument.DATA -> data = Uri.fromParts("package", packageName, null)
            SettingsPackageArgument.EXTRA -> putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            SettingsPackageArgument.NONE -> Unit
        }
    }
}

object SystemSettings {
    // The caller supplies SDK_INT. Tests also exercise the API 32/33 boundary.
    @android.annotation.SuppressLint("InlinedApi")
    internal fun securityAction(sdk: Int): String =
        if (sdk >= Build.VERSION_CODES.TIRAMISU) Intent.ACTION_SAFETY_CENTER else Settings.ACTION_SECURITY_SETTINGS

    val destinations = listOf(
        SettingsDestination("system:wifi", R.string.commands_wi_fi_settings, R.string.commands_open_android_wi_fi_controls, Settings.ACTION_WIFI_SETTINGS, "wifi wi fi wireless internet network"),
        SettingsDestination("system:bluetooth", R.string.commands_bluetooth_settings, R.string.commands_open_android_bluetooth_controls, Settings.ACTION_BLUETOOTH_SETTINGS, "bluetooth bt pairing connected devices toggle bluetooth on off"),
        SettingsDestination("system:display", R.string.commands_display_settings, R.string.commands_open_brightness_and_display_controls, Settings.ACTION_DISPLAY_SETTINGS, "display screen brightness dark theme mode toggle system appearance light"),
        SettingsDestination("system:screen-saver", R.string.commands_screen_saver_settings, R.string.commands_choose_or_start_androids_screen_saver, Settings.ACTION_DREAM_SETTINGS, "show screen saver screensaver dream daydream"),
        SettingsDestination("system:sound", R.string.commands_sound_settings, R.string.commands_open_sound_and_volume_controls, Settings.ACTION_SOUND_SETTINGS, "sound volume audio ringtone vibration"),
        SettingsDestination("system:notifications", R.string.commands_droidcast_notifications, R.string.commands_manage_notifications_for_droidcast, Settings.ACTION_APP_NOTIFICATION_SETTINGS, "notifications alerts permissions", SettingsPackageArgument.EXTRA),
        SettingsDestination("system:apps", R.string.commands_apps_settings, R.string.commands_manage_installed_android_apps, Settings.ACTION_APPLICATION_SETTINGS, "apps applications installed manage"),
        SettingsDestination("system:app-info", R.string.commands_droidcast_app_info, R.string.commands_open_permissions_and_storage_for_droidcast, Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "app info permissions storage defaults droidcast", SettingsPackageArgument.DATA),
        SettingsDestination("system:storage", R.string.commands_storage_settings, R.string.commands_open_device_storage_management, Settings.ACTION_INTERNAL_STORAGE_SETTINGS, "storage disk space memory files eject all disks sd card usb drive"),
        SettingsDestination("system:accessibility", R.string.commands_accessibility_settings, R.string.commands_open_android_accessibility_controls, Settings.ACTION_ACCESSIBILITY_SETTINGS, "accessibility keyboard service talkback"),
        SettingsDestination("system:date", R.string.commands_date_time_settings, R.string.commands_open_date_time_and_time_zone_controls, Settings.ACTION_DATE_SETTINGS, "date time clock timezone zone"),
        SettingsDestination("system:battery", R.string.commands_battery_settings, R.string.commands_view_battery_usage_and_power_controls, Intent.ACTION_POWER_USAGE_SUMMARY, "battery power charge usage saver"),
        SettingsDestination("system:security", R.string.commands_security_settings, R.string.commands_review_device_security_and_screen_lock, securityAction(Build.VERSION.SDK_INT), "security privacy device unlock screen lock safety center"),
        SettingsDestination("system:language", R.string.commands_language_settings, R.string.commands_open_device_language_controls, Settings.ACTION_LOCALE_SETTINGS, "language locale translation region")
    )

    fun commands() = destinations.map(SettingsDestination::command)
    fun find(id: String) = destinations.firstOrNull { it.id == id }
}
