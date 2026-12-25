package dev.tinycast.android

import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal const val IMPORT_FORMATS = "You can also choose a Tinycast backup (.tinycast) or a Raycast 2 export (.rayconfig)."

@Composable
internal fun ImportPasswordDialog(store: PaletteStore, file: Uri, embedded: Boolean) {
    // Deliberately not saveable: Android writes saved state outside the app's process.
    var password by remember(file) { mutableStateOf("") }
    val busy = store.backupBusy
    val focus = remember { FocusRequester() }
    // Only on opening: after a wrong password the keyboard could cover the explanation.
    LaunchedEffect(file) { focus.requestFocus() }
    fun open() { if (password.isNotEmpty() && !busy) { val entered = password; password = ""; store.readBackup(file, entered) } }
    fun close() { if (busy) store.cancelImport() else store.discardImport() }
    Shell("Enter the export password", "Raycast encrypts every export with the password you chose there.", ::close, embedded = embedded) {
        OutlinedTextField(password, { password = it }, label = { Text("Password") }, singleLine = true, enabled = !busy,
            visualTransformation = PasswordVisualTransformation(), shape = RoundedCornerShape(10.dp), isError = store.backupError != null,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { open() }), modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("import-password"))
        store.backupError?.let {
            Text(it, color = MaterialTheme.colorScheme.error, fontSize = 13.sp, lineHeight = 19.sp,
                modifier = Modifier.padding(top = 10.dp).testTag("backup-error").semantics { liveRegion = LiveRegionMode.Polite })
        }
        Text("The file is opened on this device. Droidcast doesn't save the password.", color = PaletteTheme.secondary, fontSize = 12.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 10.dp))
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 14.dp))
        Row(Modifier.fillMaxWidth().padding(top = 20.dp), horizontalArrangement = Arrangement.End) {
            TextButton(onClick = ::close, modifier = Modifier.testTag("import-cancel")) { Text("Cancel") }
            Button(onClick = ::open, enabled = password.isNotEmpty() && !busy, modifier = Modifier.testTag("import-unlock")) { Text("Open export") }
        }
    }
}

/** Says where an import came from and lists everything in the file that will not be applied. */
@Composable
internal fun ForeignImportSummary(document: BackupDocument, saved: List<SavedItem>, chosen: Set<BackupCategory>, policy: RestorePolicy) {
    val source = document.source ?: return
    val full = if (BackupCategory.CLIPS !in chosen) 0 else document.data.clips.size - document.fitting(saved, policy).data.clips.size
    val skipped = document.skipped + if (full == 0) emptyList() else
        listOf(ImportSkip("Saved clips", "Droidcast keeps up to ${ForeignImport.MAX_CLIPS}, and yours are kept when merging.", full, emptyList()))
    var open by remember(document) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(top = 14.dp)) {
        Text(if (document.categories.isEmpty()) "Nothing in this $source file can be imported." else "Read from a $source file. Nothing is saved until you apply it.",
            fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.testTag("import-source"))
        if (skipped.isEmpty()) return@Column
        TextButton(onClick = { open = !open }, modifier = Modifier.testTag("import-skipped")) {
            Text(if (open) "Hide what is not imported" else "Show what is not imported (${skipped.sumOf { it.count }})")
        }
        if (open) skipped.forEach { skip ->
            Column(Modifier.fillMaxWidth().padding(vertical = 7.dp)) {
                Text("${skip.what} · ${skip.count}", fontSize = 13.sp, modifier = Modifier.semantics { heading() })
                // Apart from the heading, or TalkBack reads all of this as one.
                Column(Modifier.semantics(mergeDescendants = true) {}) {
                    Text(skip.reason, fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary)
                    if (skip.names.isNotEmpty()) Text(skip.names.joinToString(", ") + if (skip.names.size < skip.count) ", and more" else "",
                        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.ink)
                }
            }
        }
    }
}
