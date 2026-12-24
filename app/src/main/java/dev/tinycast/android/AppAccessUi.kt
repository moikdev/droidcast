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
        "Android can tell Droidcast when you last used each app. Turn on usage access for Droidcast to see that list here.",
        "Droidcast reads it only when you open that list, and when you choose an app to open beside another, to put recent apps first. It is not saved or sent anywhere. You can turn access off in Android settings at any time.",
        "The list shows recent use. Android does not tell apps what is running now.",
        "If the switch is blocked, open Droidcast app info, choose the menu at the top, then Allow restricted settings."
    ) else listOf(
        "Android shares an app’s shortcuts only with the Home app and the selected digital assistant.",
        "Choose Droidcast as the digital assistant to see them here. This also makes the assistant gesture open Droidcast, and replaces your current assistant.")
    Shell(if (usage) "Usage access is off" else "Shortcuts need assistant access", if (usage) "Recently used apps" else "App shortcuts", close) {
        text.forEach { Text(it, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(bottom = 12.dp)) }
        Button(onClick = { run(Command("$dialog-settings", "Open Android settings", "")) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("$dialog-settings")) { Text(if (usage) "Open usage access settings" else "Choose digital assistant") }
    }
}
