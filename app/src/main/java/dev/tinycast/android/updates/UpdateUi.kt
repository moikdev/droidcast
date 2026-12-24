package dev.tinycast.android.updates

import android.content.Context
import android.view.KeyEvent
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.onPreviewKeyEvent
import dev.tinycast.android.Languages
import dev.tinycast.android.LocalPaletteWide
import dev.tinycast.android.PaletteActionCapsule
import dev.tinycast.android.R
import dev.tinycast.android.Shell
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.tinycast.android.BuildConfig
import dev.tinycast.android.PaletteTheme
import dev.tinycast.android.tr
import java.util.Locale

@Composable
internal fun ColumnScope.UpdateContent(updates: AppUpdates, inlineActions: Boolean = true) {
    val state = updates.state
    val candidate = state.candidate
    LaunchedEffect(updates) { updates.refresh() }
    Surface(color = PaletteTheme.selection, shape = RoundedCornerShape(10.dp), border = BorderStroke(1.dp, PaletteTheme.border)) {
        Column(Modifier.fillMaxWidth().padding(16.dp)) {
            Text("Droidcast ${updates.installed.versionName}", fontSize = 18.sp, fontWeight = FontWeight.Medium, modifier = Modifier.testTag("updates-installed"))
            Text(tr(R.string.custom_build, updates.installed.versionCode) + " · " + if (BuildConfig.BUILD_COMMIT == "local") tr(R.string.custom_local_build) else BuildConfig.BUILD_COMMIT.take(7),
                fontSize = 11.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 5.dp))
            Text(tr(R.string.custom_nightly_channel), fontSize = 12.sp, modifier = Modifier.padding(top = 14.dp))
            Text(tr(R.string.custom_includes_preview_releases_from_moikdev),
                fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 5.dp))
        }
    }
    Spacer(Modifier.height(18.dp))
    Text(when (state.phase) {
        UpdatePhase.CHECKING -> tr(R.string.custom_checking_for_updates)
        UpdatePhase.DOWNLOADING -> tr(R.string.custom_downloading_update)
        UpdatePhase.VERIFYING -> tr(R.string.custom_verifying_download)
        UpdatePhase.CURRENT -> tr(R.string.custom_youre_up_to_date)
        UpdatePhase.READY -> tr(R.string.custom_ready_to_install)
        UpdatePhase.APPROVAL -> tr(R.string.custom_android_approval_needed)
        UpdatePhase.INSTALLING -> tr(R.string.custom_installing_update)
        UpdatePhase.CONFIRM -> tr(R.string.custom_confirm_with_android)
        UpdatePhase.CANCELLING -> tr(R.string.custom_cancelling)
        UpdatePhase.COMPLETE -> tr(R.string.custom_update_complete)
        UpdatePhase.ERROR -> tr(R.string.custom_couldnt_finish_the_update)
        UpdatePhase.AVAILABLE -> tr(R.string.custom_a_new_nightly_is_available)
        else -> tr(R.string.custom_check_for_updates)
    }, fontWeight = FontWeight.Medium, fontSize = 17.sp, modifier = Modifier.testTag("updates-status"))
    Text(state.message, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp,
        modifier = Modifier.padding(top = 8.dp).testTag("updates-message"))
    if (candidate != null) {
        Text(tr(R.string.custom_build_2, candidate.manifest.versionName, candidate.manifest.versionCode), fontSize = 14.sp, modifier = Modifier.padding(top = 16.dp).testTag("updates-latest"))
        Text(candidate.release.title, color = PaletteTheme.secondary, fontSize = 12.sp, modifier = Modifier.padding(top = 4.dp))
    }
    if (state.phase == UpdatePhase.DOWNLOADING && candidate != null) {
        LinearProgressIndicator(progress = { (state.bytes.toFloat() / candidate.manifest.bytes).coerceIn(0f, 1f) },
            color = PaletteTheme.accent, trackColor = PaletteTheme.separator,
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp).testTag("updates-progress"))
        Text(tr(R.string.custom_mb, megabytes(state.bytes), megabytes(candidate.manifest.bytes)),
            color = PaletteTheme.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 6.dp))
    } else if (state.phase in setOf(UpdatePhase.CHECKING, UpdatePhase.VERIFYING, UpdatePhase.INSTALLING, UpdatePhase.CANCELLING)) {
        LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 16.dp))
    }
    if (state.verified) Text(tr(R.string.custom_checksum_package_version_and_signing), fontSize = 11.sp,
        color = PaletteTheme.secondary, modifier = Modifier.padding(top = 12.dp).testTag("updates-verified"))
    Spacer(Modifier.height(18.dp))
    if (inlineActions) UpdateInlineActions(updates)
    if (state.verified) Text(tr(R.string.custom_android_may_ask_you_to_confirm_installation),
        color = PaletteTheme.secondary, fontSize = 11.sp, modifier = Modifier.padding(top = 8.dp))
    Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(R.string.custom_confirm_each_update), fontSize = 12.sp, lineHeight = 18.sp)
            Text(tr(R.string.custom_turn_off_to_let_android_skip_a_second), color = PaletteTheme.secondary, fontSize = 11.sp, lineHeight = 16.sp)
        }
        Switch(checked = updates.confirmEveryUpdate, onCheckedChange = updates::chooseConfirmation, enabled = !updates.busy,
            modifier = Modifier.testTag("updates-confirm-every-time").semantics { contentDescription = tr(R.string.custom_confirm_each_update) })
    }
    if (candidate != null) {
        HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 16.dp))
        Text(tr(R.string.custom_release_notes), fontWeight = FontWeight.Medium, fontSize = 13.sp)
        Text(candidate.release.notes.ifBlank { tr(R.string.custom_no_release_notes_were_supplied) }, color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 19.sp,
            modifier = Modifier.padding(top = 8.dp).testTag("updates-notes"))
    }
}


private fun megabytes(bytes: Long) = String.format(Languages.locale, "%.1f", bytes / 1_000_000.0)

private data class UpdateAction(val title: String, val tag: String, val enabled: Boolean = true, val invoke: () -> Unit)
private fun primaryUpdateAction(updates: AppUpdates, context: Context): UpdateAction {
    val state = updates.state
    return when {
        state.phase == UpdatePhase.CONFIRM -> UpdateAction(tr(R.string.custom_continue_with_android), "updates-confirm") { updates.confirm(context) }
        updates.busy -> UpdateAction(if (state.phase == UpdatePhase.CANCELLING) tr(R.string.custom_cancelling) else tr(R.string.cancel), "updates-cancel", state.phase != UpdatePhase.CANCELLING, updates::cancel)
        state.verified && !updates.approvalGranted -> UpdateAction(tr(R.string.custom_allow_app_updates), "updates-permission") {
            try { updates.approvalIntent()?.let(context::startActivity) }
            catch (_: Exception) { updates.report { tr(R.string.custom_androids_install_approval_page_is) } }
        }
        state.verified -> UpdateAction(tr(R.string.custom_install_update), "updates-install", invoke = updates::install)
        state.candidate != null -> UpdateAction(tr(R.string.custom_download_and_verify), "updates-download", invoke = updates::download)
        else -> UpdateAction(if (state.phase == UpdatePhase.IDLE) tr(R.string.custom_check_now) else tr(R.string.custom_check_again), "updates-check", invoke = updates::check)
    }
}
@Composable
private fun UpdateInlineActions(updates: AppUpdates) {
    val action = primaryUpdateAction(updates, LocalContext.current)
    Button(onClick = action.invoke, enabled = action.enabled, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag(action.tag)) { Text(action.title) }
    if (updates.state.phase == UpdatePhase.CONFIRM) TextButton(onClick = updates::cancel, modifier = Modifier.heightIn(min = 48.dp).testTag("updates-cancel")) { Text(tr(R.string.custom_cancel_installation)) }
    else if (!updates.busy && action.tag != "updates-check") TextButton(onClick = updates::check, modifier = Modifier.heightIn(min = 48.dp).testTag("updates-check")) { Text(tr(R.string.custom_check_again)) }
}
@Composable
internal fun UpdatesPalette(updates: AppUpdates, close: () -> Unit) {
    val context = LocalContext.current
    var rootFocused by remember { mutableStateOf(false) }
    val claims = remember { mutableMapOf<Pair<Int, Int>, Long>() }
    Shell(tr(R.string.custom_updates), tr(R.string.custom_droidcast_nightlies), close, modifier = Modifier.onFocusChanged { rootFocused = it.isFocused }
        .onPreviewKeyEvent { event ->
            val key = event.nativeKeyEvent
            val id = key.deviceId to key.keyCode
            if (claims[id] == key.downTime) {
                if (key.action == KeyEvent.ACTION_UP) claims.remove(id)
                true
            } else if (rootFocused && key.action == KeyEvent.ACTION_DOWN &&
                !key.isCtrlPressed && !key.isAltPressed && !key.isMetaPressed && !key.isShiftPressed &&
                key.keyCode in listOf(KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_DPAD_CENTER)) {
                val action = primaryUpdateAction(updates, context)
                if (key.repeatCount == 0 && action.enabled) action.invoke()
                claims[id] = key.downTime
                true
            } else false
        }, footer = {
            val action = primaryUpdateAction(updates, context)
            if (updates.state.phase == UpdatePhase.CONFIRM) TextButton(onClick = updates::cancel, modifier = Modifier.testTag("updates-cancel")) { Text(tr(R.string.cancel)) }
            else if (!updates.busy && action.tag != "updates-check") TextButton(onClick = updates::check, modifier = Modifier.testTag("updates-check")) { Text(tr(R.string.custom_check_again)) }
            Spacer(Modifier.weight(1f))
            PaletteActionCapsule(action.title, action.invoke, {}, action.tag, "updates-no-actions", compact = !LocalPaletteWide.current,
                enabled = action.enabled, actionsEnabled = false, showActions = false)
        }) { UpdateContent(updates, inlineActions = false) }
}
