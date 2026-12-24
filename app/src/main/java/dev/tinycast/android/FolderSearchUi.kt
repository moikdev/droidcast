@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun FolderSearchDialog(store: PaletteStore, run: (Command) -> Unit, close: () -> Unit, embedded: Boolean = false) {
    val model = store.folderSearch
    var removing by remember { mutableStateOf<SearchFolder?>(null) }
    BackHandler(enabled = removing != null) { removing = null }
    if (removing != null) {
        val folder = removing!!
        Shell(tr(R.string.settings_remove_search_folder), folder.title, { removing = null }, embedded = embedded) {
            Text(tr(R.string.settings_this_removes_its_indexed_metadata_droidcast), fontSize = 13.sp)
            FlowRow(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.End) {
                TextButton(onClick = { removing = null }) { Text(tr(R.string.cancel)) }
                Button(onClick = { model.remove(folder); removing = null }, modifier = Modifier.testTag("folder-remove-confirm")) { Text(tr(R.string.settings_remove_folder)) }
            }
        }
        return
    }
    Shell(tr(R.string.search_folders), tr(R.string.settings_search_filenames_and_paths_in_folders_you), close, embedded = embedded) {
        Text(tr(R.string.settings_android_controls_access_through_its_folder), fontSize = 12.sp, color = PaletteTheme.secondary)
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.settings_enable_folder_search), Modifier.weight(1f), fontSize = 14.sp)
            Switch(model.enabled, onCheckedChange = { model.changeEnabled(it) }, enabled = !model.loading && !model.changing, modifier = Modifier.testTag("folder-enabled").semantics { contentDescription = tr(R.string.settings_enable_folder_search) })
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(tr(R.string.settings_include_in_main_search), Modifier.weight(1f), fontSize = 13.sp)
            Switch(model.includeInLauncher, onCheckedChange = { model.changeIncludeInLauncher(it) }, enabled = !model.loading && !model.changing, modifier = Modifier.testTag("folder-launcher").semantics { contentDescription = tr(R.string.settings_include_in_main_search) })
        }
        Text(tr(R.string.settings_the_files_filter_always_searches_enabled), fontSize = 11.sp, color = PaletteTheme.secondary)
        FileRulesSection(model)
        FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp)) {
            Button(onClick = { run(Command("folder-add", "Add search folder", "")) }, enabled = !model.changing && !model.loading && !model.selecting, modifier = Modifier.testTag("folder-add")) { Text(tr(R.string.settings_add_folder)) }
            TextButton(onClick = model::refresh, enabled = model.enabled && !model.changing && !model.busy, modifier = Modifier.testTag("folder-refresh")) { Text(tr(R.string.refresh)) }
            if (model.busy) TextButton(onClick = model::cancelRefresh, modifier = Modifier.testTag("folder-cancel")) { Text(tr(R.string.settings_cancel_scan)) }
        }
        if (model.busy || model.loading || model.changing) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top = 12.dp))
        Text(model.status, fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp).testTag("folder-status"))
        model.error?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 10.dp).testTag("folder-error")) }
        if (model.selecting) Text(tr(R.string.settings_complete_or_cancel_androids_folder_chooser), fontSize = 12.sp, modifier = Modifier.padding(top = 10.dp))
        if (model.folders.isEmpty()) Text(tr(R.string.settings_no_folders_selected), color = PaletteTheme.secondary, fontSize = 13.sp, modifier = Modifier.padding(top = 18.dp).testTag("folder-empty"))
        model.folders.forEach { folder ->
            HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(top = 16.dp, bottom = 10.dp))
            Text(folder.title, fontSize = 14.sp, fontWeight = FontWeight.Medium)
            Text(folder.uri, fontSize = 10.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp))
            model.errors[folder.uri]?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(top = 6.dp)) }
            FlowRow {
                TextButton(onClick = { run(Command("folder-reauthorize", "Reauthorize folder", "", payload = folder.uri)) }, enabled = !model.changing && !model.selecting) { Text(tr(R.string.settings_reauthorize)) }
                TextButton(onClick = { removing = folder }, enabled = !model.changing, modifier = Modifier.testTag("folder-remove-${folder.uri}")) { Text(tr(R.string.remove)) }
            }
        }
        Text(tr(R.string.settings_index_limits_items_levels_folders_cloud, FolderIndexRules.MAX_ENTRIES, FolderIndexRules.MAX_DEPTH, FolderIndexRules.MAX_FOLDERS), fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 18.dp))
        TextButton(onClick = { if (embedded) run(Command("open-file-search", "Search files", "")) else { close(); store.filter("Files") } }, enabled = !model.busy && !model.changing, modifier = Modifier.testTag("folder-search-now")) { Text(tr(R.string.search_files)) }
    }
}

@Composable
internal fun FileSearchToolbar(store: PaletteStore, run: (Command) -> Unit) {
    val model = store.folderSearch
    var filter by remember { mutableStateOf(false) }
    val height = if (LocalDensity.current.fontScale > 1.3f) Modifier.heightIn(min = 36.dp) else Modifier.height(36.dp)
    Row(Modifier.fillMaxWidth().then(height).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(if (model.busy) tr(R.string.settings_indexing) else if (model.searching) tr(R.string.searching) else if (!model.enabled) tr(R.string.settings_recent_documents) else model.countLabel, fontSize = 11.sp, color = PaletteTheme.secondary, modifier = Modifier.weight(1f).testTag("file-search-status"))
        Box {
            TextButton(onClick = { filter = true }, modifier = Modifier.testTag("file-type").paletteFocusBookmark()) { Text(model.type.label, fontSize = 11.sp) }
            PaletteChoiceMenu(filter, { filter = false }, FileSearchType.entries.map { type ->
                PaletteChoice("file-type-${type.name}", type.label, checked = model.type == type) { model.filterType(type); filter = false }
            }, title = tr(R.string.settings_file_type))
        }
        TextButton(onClick = { run(Command("search-folders", "Search folders", "")) }, modifier = Modifier.testTag("file-search-folders")) { Text(tr(R.string.folders), fontSize = 11.sp) }
    }
}
