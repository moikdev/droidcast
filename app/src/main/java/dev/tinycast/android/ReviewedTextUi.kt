package dev.tinycast.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun ReviewedTextScreen(store: PaletteStore, close: () -> Unit, run: (Command) -> Unit) {
    val flow = store.textReview ?: return
    val preview = store.extensions.reviewedText.preview
    var choosing by remember(flow) { mutableStateOf(false) }
    val commands = store.extensions.installed.flatMap { extension ->
        extension.commands.filter { it.mode in listOf("view", "no-view") }.map { TextReviewChoice(extension, it) }
    }
    Shell(tr(R.string.ai_review_text), if (flow.origin == TextInputOrigin.SELECTION) tr(R.string.ai_selected_text_choose_where_it_goes) else tr(R.string.ai_shared_text_choose_where_it_goes), close) {
        if (preview != null) {
            Text(tr(R.string.ai_nothing_uses_this_text_until_you_choose),
                color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp)
            Text(tr(R.string.preview), fontSize = 12.sp,
                color = PaletteTheme.secondary, modifier = Modifier.padding(top = 16.dp, bottom = 8.dp))
            Box(Modifier.fillMaxWidth().heightIn(min = 64.dp, max = 180.dp)
                .background(PaletteTheme.control, RoundedCornerShape(8.dp))
                .verticalScroll(rememberScrollState()).padding(12.dp).testTag("text-input-preview")) {
                Text(preview.text.orEmpty(), fontFamily = FontFamily.Monospace, fontSize = 14.sp, lineHeight = 22.sp,
                    modifier = Modifier.testTag("text-input-content"))
            }
            Text(if (flow.readOnly && flow.origin == TextInputOrigin.SELECTION)
                tr(R.string.ai_your_source_is_read_only_use_the_commands)
                else tr(R.string.ai_use_the_commands_copy_action_then_back_to),
                color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 12.dp))
            OutlinedButton(onClick = { choosing = true }, enabled = commands.isNotEmpty() && store.extensions.busy == null,
                modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(top = 16.dp).testTag("text-input-choose")) {
                Text(flow.choice?.label ?: tr(R.string.ai_choose_extension_command), fontSize = 14.sp, lineHeight = 21.sp)
            }
            if (commands.isEmpty()) Text(if (!store.extensions.inventoryReady) tr(R.string.loading_installed_extensions) else tr(R.string.ai_no_supported_commands_are_installed_install),
                color = PaletteTheme.secondary, fontSize = 13.sp, lineHeight = 20.sp, modifier = Modifier.padding(top = 10.dp))
            flow.problem?.let { Text(it.text, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 20.sp,
                modifier = Modifier.padding(top = 12.dp).testTag("text-input-error")) }
            Button(onClick = { store.runTextCommand(flow, preview) }, enabled = flow.choice != null && store.extensions.busy == null && !store.backupBusy,
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(top = 12.dp).testTag("text-input-run")) {
                Text(tr(R.string.ai_run_with_this_text), fontSize = 14.sp, lineHeight = 21.sp)
            }
            QuicklinkTextButton(store, flow, preview, run)
            if (store.ai.config != null) TextButton(onClick = { store.actOnReviewedText(flow, preview) }, shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("text-input-ai")) {
                Text(tr(R.string.ai_fix_rewrite_translate_or_summarize), fontSize = 14.sp, lineHeight = 21.sp)
            }
            TextButton(onClick = { store.saveReviewedClip(flow, preview) },
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("text-input-save-clip")) {
                Text(tr(R.string.ai_save_as_a_clip), fontSize = 14.sp, lineHeight = 21.sp)
            }
        } else {
            Text((flow.problem ?: TextInputProblem.EXPIRED.kept).text, color = MaterialTheme.colorScheme.error,
                fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.testTag("text-input-error"))
        }
        TextButton(onClick = close, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("text-input-cancel")) {
            Text(tr(R.string.ai_return_to_source), fontSize = 14.sp, lineHeight = 21.sp)
        }
        PaletteChoiceMenu(choosing, { choosing = false }, commands.map { choice ->
            PaletteChoice("text-command-${choice.extension.listing.id}/${choice.command.name}", choice.label,
                checked = flow.choice?.target == choice.target, enabled = store.extensions.busy == null, icon = "extension") {
                if (preview != null) store.chooseTextCommand(flow, preview, choice)
                choosing = false
            }
        }, title = tr(R.string.ai_choose_extension_command), searchable = true)
    }
}
