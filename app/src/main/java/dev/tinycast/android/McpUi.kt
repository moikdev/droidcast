@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.view.WindowManager
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch

@Composable
internal fun McpSettingsSection(mcp: McpManager, aiEnabled: Boolean) {
    var editing by remember { mutableStateOf<McpServerConfig?>(null) }
    var adding by remember { mutableStateOf(false) }
    var removing by remember { mutableStateOf<McpServerConfig?>(null) }

    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 20.dp))
    Text("MCP servers", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    Text("Connect remote HTTPS Model Context Protocol servers so AI chat can call their tools. Off by default. Local-process (stdio) servers and desktop CLIs are not supported on Android.",
        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("mcp-scope-note"))

    Row(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)
        .toggleable(mcp.enabled, role = Role.Switch) { mcp.updateEnabled(it) }.testTag("mcp-enabled-toggle"),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Enable MCP tools in AI chat", fontSize = 14.sp)
            Text(when {
                !mcp.enabled -> "Off. No server is contacted and no tools are offered."
                !aiEnabled -> "On, waiting for an AI provider above."
                else -> "On. Type @handle to limit a message to one server."
            }, fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("mcp-enabled-state"))
        }
        Switch(mcp.enabled, null)
    }

    Text("Tool call rounds per reply", fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        McpRounds.entries.forEach { option ->
            AiChip(option.label, mcp.rounds == option, "mcp-rounds-${option.id}") { mcp.updateRounds(option) }
        }
    }

    Text("Servers and credentials stay out of backups.", fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))

    Spacer(Modifier.height(12.dp))
    if (mcp.servers.isEmpty()) {
        Text("No MCP servers added.", fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(vertical = 8.dp).testTag("mcp-empty"))
    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        mcp.servers.forEach { server ->
            McpServerRow(mcp, server, edit = { editing = server }, confirmRemove = { removing = server })
        }
    }

    OutlinedButton(onClick = { adding = true }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).testTag("mcp-add-server")) {
        Text("Add MCP server…")
    }

    if (adding || editing != null) {
        McpServerEditorDialog(mcp, editing) { adding = false; editing = null }
    }

    removing?.let { target ->
        PaletteChoiceMenu(true, { removing = null }, listOf(
            PaletteChoice("mcp-confirm-remove", "Remove @${target.slug}", icon = "trash") {
                mcp.removeServer(target.id); removing = null
            },
            PaletteChoice("mcp-keep-server", "Keep server", icon = "close") { removing = null }
        ), title = "Remove ${target.name} and its saved credential?")
    }
}

@Composable
private fun McpServerRow(mcp: McpManager, server: McpServerConfig, edit: () -> Unit, confirmRemove: () -> Unit) {
    val status = mcp.statuses[server.id] ?: McpStatus.Stopped
    val scope = rememberCoroutineScope()
    var testing by remember(server.id) { mutableStateOf(false) }
    var testNote by remember(server.id) { mutableStateOf<String?>(null) }
    var trustMenu by remember(server.id) { mutableStateOf(false) }

    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator),
        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-server-${server.slug}")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("@${server.slug} · ${server.name}", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("HTTP · ${status.label}", fontSize = 12.sp, color = if (status is McpStatus.Error) MaterialTheme.colorScheme.error else PaletteTheme.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("mcp-status-${server.slug}"))
                    Text(server.url, fontSize = 11.sp, color = PaletteTheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Switch(server.enabled, { mcp.setServerEnabled(server.id, it) }, modifier = Modifier.testTag("mcp-toggle-${server.slug}"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { trustMenu = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-${server.slug}")) {
                    Text(server.trust.label, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    if (testing) return@TextButton
                    testing = true; testNote = null
                    scope.launch {
                        try {
                            val count = mcp.testConnection(server.id, server.url, server.localHttp, server.headerName, "", false)
                            testNote = if (count == 1) "Connected · 1 tool" else "Connected · $count tools"
                        } catch (failure: Exception) {
                            testNote = aiProblem(failure)
                        } finally { testing = false }
                    }
                }, enabled = !testing, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-test-${server.slug}")) {
                    Text(if (testing) "Testing…" else "Test", fontSize = 12.sp)
                }
                TextButton(onClick = edit, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-edit-${server.slug}")) { Text("Edit", fontSize = 12.sp) }
                if (server.hasSecret) TextButton(onClick = { mcp.signOutServer(server.id); testNote = "Credential removed." },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signout-${server.slug}")) { Text("Clear key", fontSize = 12.sp) }
                TextButton(onClick = confirmRemove, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-remove-${server.slug}")) { Text("Remove", fontSize = 12.sp) }
            }
            testNote?.let { AiNote(it, !it.startsWith("Connected"), "mcp-test-note-${server.slug}") }
        }
    }

    PaletteChoiceMenu(trustMenu, { trustMenu = false }, McpTrust.entries.map { choice ->
        PaletteChoice("mcp-trust-option-${choice.id}", choice.label, checked = server.trust == choice) {
            mcp.setServerTrust(server.id, choice); trustMenu = false
        }
    }, title = "Permission for @${server.slug}")
}

@Composable
private fun McpServerEditorDialog(mcp: McpManager, existing: McpServerConfig?, close: () -> Unit) {
    var name by remember(existing) { mutableStateOf(existing?.name.orEmpty()) }
    var url by remember(existing) { mutableStateOf(existing?.url.orEmpty()) }
    var localHttp by remember(existing) { mutableStateOf(existing?.localHttp == true) }
    var headerName by remember(existing) { mutableStateOf(existing?.headerName ?: "Authorization") }
    var secret by remember(existing) { mutableStateOf("") }
    var clearSecret by remember(existing) { mutableStateOf(false) }
    var serverEnabled by remember(existing) { mutableStateOf(existing?.enabled ?: true) }
    var trust by remember(existing) { mutableStateOf(existing?.trust ?: McpTrust.ASK) }
    var busy by remember { mutableStateOf(false) }
    var note by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    val scope = rememberCoroutineScope()
    val keyboard = LocalSoftwareKeyboardController.current
    val window = LocalActivity.current?.window
    val secure = secret.isNotEmpty()
    DisposableEffect(window, secure) {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    val urlChanged = existing != null && runCatching { McpEndpoint.parse(url, true).url != existing.url }.getOrDefault(false)
    val keepsSecret = existing?.hasSecret == true && !clearSecret && !urlChanged
    val previewSlug = remember(name, mcp.servers) {
        if (existing != null && existing.name == name.trim()) existing.slug
        else McpSlug.make(name, mcp.servers.filter { it.id != existing?.id }.map { it.slug }.toSet())
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Surface(Modifier.padding(16.dp).widthIn(max = 520.dp).fillMaxWidth()
            .testTag("mcp-editor"), shape = RoundedCornerShape(14.dp), color = PaletteTheme.surface) {
            Column(Modifier.padding(20.dp)) {
                Text(if (existing == null) "Add MCP server" else "Edit @${existing.slug}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(name, { name = it; note = null }, label = { Text("Name") }, singleLine = true,
                        supportingText = { Text("Handle: @$previewSlug") }, shape = RoundedCornerShape(10.dp),
                        modifier = Modifier.fillMaxWidth().testTag("mcp-field-name"))
                    OutlinedTextField(url, { url = it; note = null }, label = { Text("HTTPS endpoint") }, singleLine = true,
                        placeholder = { Text("https://example.com/mcp") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-url"))
                    if (AiEndpoint.isLocalHttp(url)) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(localHttp, role = Role.Checkbox) { localHttp = it; note = null }.testTag("mcp-local-http"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(localHttp, null, Modifier.padding(end = 8.dp))
                        Text("Allow unencrypted loopback HTTP on this device.", fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    OutlinedTextField(headerName, { headerName = it; note = null }, label = { Text("Header name") }, singleLine = true,
                        placeholder = { Text("Authorization") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-header"))
                    OutlinedTextField(secret, { secret = it; clearSecret = false; note = null }, label = { Text("Header value") }, singleLine = true,
                        placeholder = { Text(if (keepsSecret) "Saved" else "Bearer …") },
                        supportingText = { Text(when {
                            urlChanged && existing?.hasSecret == true -> "Address changed: saved credential will not be sent. Enter a credential for the new address."
                            keepsSecret -> "Saved encrypted for this address only. Leave empty to keep."
                            else -> "Encrypted on this device and bound to this exact address."
                        }) },
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-secret"))
                    if (keepsSecret) TextButton(onClick = { clearSecret = true; secret = "" }, modifier = Modifier.heightIn(min = 48.dp)) {
                        Text("Clear saved credential")
                    }
                    Text("Permission", fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        McpTrust.entries.forEach { option ->
                            AiChip(option.label, trust == option, "mcp-editor-trust-${option.id}") { trust = option }
                        }
                    }
                    note?.let { (text, isError) -> AiNote(text, isError, "mcp-editor-note") }
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-cancel")) { Text("Cancel") }
                    OutlinedButton(onClick = {
                        if (busy) return@OutlinedButton
                        keyboard?.hide()
                        busy = true; note = null
                        scope.launch {
                            try {
                                val count = mcp.testConnection(existing?.id, url, localHttp, headerName, secret, clearSecret)
                                note = (if (count == 1) "Connected · 1 tool" else "Connected · $count tools") to false
                            } catch (failure: Exception) {
                                note = aiProblem(failure) to true
                            } finally { busy = false }
                        }
                    }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-test")) { Text(if (busy) "Testing…" else "Test connection") }
                    Button(onClick = {
                        try {
                            mcp.saveServer(existing?.id, name, url, localHttp, headerName, secret, clearSecret, serverEnabled, trust)
                            close()
                        } catch (failure: Exception) {
                            note = aiProblem(failure) to true
                        }
                    }, enabled = !busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-save")) { Text("Save") }
                }
            }
        }
        }
    }
}

@Composable
internal fun McpTrustDialog(request: McpApprovalRequest) {
    // Escape / dismiss always refuses just this one call and never persists a decision.
    Dialog(onDismissRequest = { request.answer.complete(McpApprovalChoice.DENY) },
        properties = DialogProperties(dismissOnClickOutside = false, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Surface(Modifier.padding(16.dp).widthIn(max = 480.dp).fillMaxWidth()
            .testTag("mcp-trust-dialog"), shape = MaterialTheme.shapes.extraLarge, color = PaletteTheme.surface) {
            Column(Modifier.padding(20.dp)) {
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Allow @${request.serverSlug} to run ${request.toolName}?", fontSize = 18.sp, lineHeight = 25.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
                    Text("${request.serverName} (${request.serverUrl})", fontSize = 12.sp, color = PaletteTheme.secondary)
                    Surface(color = PaletteTheme.control, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(request.argumentsPreview, fontSize = 12.sp, lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp).testTag("mcp-trust-args"))
                    }
                    Text("Don’t allow refuses only this call. Change standing access anytime in AI settings.",
                        fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = { request.answer.complete(McpApprovalChoice.DENY) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-deny")) { Text("Don’t allow") }
                    OutlinedButton(onClick = { request.answer.complete(McpApprovalChoice.ALLOW_ONCE_CHAT) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-chat")) { Text("Allow this chat") }
                    Button(onClick = { request.answer.complete(McpApprovalChoice.ALWAYS_ALLOW) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-always")) { Text("Always allow") }
                }
            }
        }
        }
    }
}

@Composable
internal fun McpToolUseRow(use: McpToolUse) {
    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator),
        shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-tool-use")) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (use.running) CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
            else Glyph(if (use.failed) "close" else "terminal", if (use.failed) MaterialTheme.colorScheme.error else PaletteTheme.secondary, 16)
            Column(Modifier.weight(1f)) {
                Text("${use.serverName} · ${use.toolName}", fontSize = 12.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(use.status, fontSize = 11.sp, color = if (use.failed) MaterialTheme.colorScheme.error else PaletteTheme.secondary,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}
