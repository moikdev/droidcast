package dev.tinycast.android

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Explains an Android setting an app feature needs, before the user decides whether to turn it on. */
@Composable
internal fun AppAccessDialog(dialog: String, run: (Command) -> Unit, close: () -> Unit) {
    val usage = dialog == "usage-access"
    val text = if (usage) listOf(
        tr(R.string.launcher_android_can_tell_droidcast_when_you_last),
        tr(R.string.launcher_droidcast_reads_it_only_when_you_open_that),
        tr(R.string.launcher_the_list_shows_recent_use_android_does_not),
        tr(R.string.launcher_if_the_switch_is_blocked_open_droidcast_app)
    ) else listOf(
        tr(R.string.launcher_android_shares_an_apps_shortcuts_only_with),
        tr(R.string.launcher_choose_droidcast_as_the_digital_assistant_to))
    Shell(if (usage) tr(R.string.launcher_usage_access_is_off) else tr(R.string.launcher_shortcuts_need_assistant_access), if (usage) tr(R.string.launcher_recently_used_apps) else tr(R.string.launcher_app_shortcuts), close) {
        text.forEach { Text(it, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
        Button(onClick = { run(Command("$dialog-settings", "Open Android settings", "")) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("$dialog-settings")) { Text(if (usage) tr(R.string.launcher_open_usage_access_settings) else tr(R.string.launcher_choose_digital_assistant)) }
    }
}
