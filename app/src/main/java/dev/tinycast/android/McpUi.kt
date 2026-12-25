@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package dev.tinycast.android

import android.os.Build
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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.viewmodel.compose.viewModel
import dev.tinycast.android.extensions.ExtensionPromptDialog
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The open server form. Kept in memory only, so it survives rotation but a typed credential never reaches saved instance state. */
internal class McpEditor : ViewModel() { var form by mutableStateOf<McpForm?>(null) }
internal class McpForm(val existing: McpServerConfig?) {
    var name by mutableStateOf(existing?.name.orEmpty())
    var url by mutableStateOf(existing?.url.orEmpty())
    var localHttp by mutableStateOf(existing?.localHttp == true)
    var headerName by mutableStateOf(existing?.headerName?.takeUnless { existing.oauth } ?: "Authorization")
    var secret by mutableStateOf("")
    var clearSecret by mutableStateOf(false)
    var oauth by mutableStateOf(existing?.oauth == true)
    var clientId by mutableStateOf(existing?.clientId.orEmpty())
    var clientSecret by mutableStateOf("")
    var clearClientSecret by mutableStateOf(false)
    var trust by mutableStateOf(existing?.trust ?: McpTrust.ASK)
    var busy by mutableStateOf(false)
    var note by mutableStateOf<Pair<String, Boolean>?>(null)
}

@Composable
internal fun McpSettingsSection(mcp: McpManager, aiEnabled: Boolean) {
    val editor = viewModel<McpEditor>()
    val activity = LocalActivity.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(editor) { onDispose {
        if (activity?.isChangingConfigurations != true) {
            editor.form = null
            // Android may close this window to save memory while the browser is in front. That must not end the sign-in.
            if (activity?.isFinishing == true || lifecycle.currentState != Lifecycle.State.DESTROYED) mcp.cancelSignIn()
        }
    } }
    var removing by remember { mutableStateOf<McpServerConfig?>(null) }
    fun signIn(server: McpServerConfig) { activity?.let { mcp.signIn(server.id, it::class.java) } }

    HorizontalDivider(color = PaletteTheme.separator, modifier = Modifier.padding(vertical = 20.dp))
    Text("MCP servers", fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    Text("Connect remote HTTPS Model Context Protocol servers so AI chat can call their tools. Off by default. The AI model decides what to send to a tool, and what the tool returns is sent to your AI provider. Local-process (stdio) servers and desktop CLIs are not supported on Android.",
        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("mcp-scope-note"))

    Row(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)
        .toggleable(mcp.enabled, role = Role.Switch) { mcp.updateEnabled(it) }.testTag("mcp-enabled-toggle"),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text("Enable MCP tools in AI chat", fontSize = 14.sp)
            Text(when {
                !mcp.enabled -> "Off. AI chat doesn't contact any server or offer any tools."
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
            McpServerRow(mcp, server, signIn = ::signIn, edit = { editor.form = McpForm(server) }, confirmRemove = { removing = server })
        }
    }

    OutlinedButton(onClick = { editor.form = McpForm(null) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).testTag("mcp-add-server")) {
        Text("Add MCP server…")
    }

    editor.form?.let { McpServerEditorDialog(mcp, it, ::signIn) { editor.form = null } }
    mcp.prompts.current?.let { prompt -> ExtensionPromptDialog(prompt, mcp.servers.firstOrNull { it.id == mcp.signingIn }?.name.orEmpty()) }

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
private fun McpServerRow(mcp: McpManager, server: McpServerConfig, signIn: (McpServerConfig) -> Unit, edit: () -> Unit, confirmRemove: () -> Unit) {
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
                    Text("HTTP · ${if (mcp.signingIn == server.id) "Signing in…" else if (server.oauth && !server.hasSecret) "Not signed in" else if (server.oauth && status == McpStatus.Stopped) "Signed in" else status.label}", fontSize = 12.sp, color = if (status is McpStatus.Error) MaterialTheme.colorScheme.error else PaletteTheme.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("mcp-status-${server.slug}"))
                    Text(server.url, fontSize = 11.sp, color = PaletteTheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Switch(server.enabled, { mcp.setServerEnabled(server.id, it) }, modifier = Modifier.semantics { contentDescription = "Use ${server.name}" }.testTag("mcp-toggle-${server.slug}"))
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = { trustMenu = true }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-${server.slug}")) {
                    Text(server.trust.label, fontSize = 12.sp)
                }
                TextButton(onClick = {
                    if (testing) return@TextButton
                    testing = true; testNote = null
                    mcp.signInNotes.remove(server.id)
                    scope.launch {
                        try {
                            val count = mcp.testConnection(server.id, server.url, server.localHttp, server.headerName, "", false, server.oauth)
                            testNote = if (count == 1) "Connected · 1 tool" else "Connected · $count tools"
                        } catch (failure: Exception) {
                            testNote = aiProblem(failure)
                        } finally { testing = false }
                    }
                }, enabled = !testing, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-test-${server.slug}")) {
                    Text(if (testing) "Testing…" else "Test", fontSize = 12.sp)
                }
                TextButton(onClick = edit, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-edit-${server.slug}")) { Text("Edit", fontSize = 12.sp) }
                if (server.oauth) when {
                    mcp.signingIn == server.id -> TextButton(onClick = { mcp.cancelSignIn(server.id) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signin-cancel-${server.slug}")) { Text("Cancel sign-in", fontSize = 12.sp) }
                    server.hasSecret -> TextButton(onClick = { mcp.signOutServer(server.id); testNote = null; mcp.signInNotes[server.id] = "Signed out. To end the access itself, remove Droidcast at the service." to false },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signout-${server.slug}")) { Text("Sign out", fontSize = 12.sp) }
                    else -> TextButton(onClick = { testNote = null; signIn(server) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signin-${server.slug}")) { Text("Sign in", fontSize = 12.sp) }
                } else if (server.hasSecret) TextButton(onClick = { mcp.signOutServer(server.id); testNote = "Credential removed." },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signout-${server.slug}")) { Text("Clear key", fontSize = 12.sp) }
                TextButton(onClick = confirmRemove, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-remove-${server.slug}")) { Text("Remove", fontSize = 12.sp) }
            }
            testNote?.let { AiNote(it, !it.startsWith("Connected"), "mcp-test-note-${server.slug}") }
            mcp.signInNotes[server.id]?.let { (text, isError) -> AiNote(text, isError, "mcp-signin-note-${server.slug}") }
        }
    }

    PaletteChoiceMenu(trustMenu, { trustMenu = false }, McpTrust.entries.map { choice ->
        PaletteChoice("mcp-trust-option-${choice.id}", choice.label, checked = server.trust == choice) {
            mcp.setServerTrust(server.id, choice); trustMenu = false
        }
    }, title = "Permission for @${server.slug}")
}

@Composable
private fun McpServerEditorDialog(mcp: McpManager, form: McpForm, signIn: (McpServerConfig) -> Unit, close: () -> Unit) {
    val existing = form.existing
    val scope = rememberCoroutineScope()
    val window = LocalActivity.current?.window
    val secure = form.secret.isNotEmpty() || form.clientSecret.isNotEmpty()
    DisposableEffect(window, secure) {
        if (secure) window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { if (secure) window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    val urlChanged = existing != null && runCatching { McpEndpoint.parse(form.url, true).url != existing.url }.getOrDefault(false)
    val keepsSecret = existing?.hasSecret == true && !existing.oauth && !form.clearSecret && !urlChanged
    val keepsClientSecret = remember(existing) { existing?.oauth == true && mcp.hasClientSecret(existing.id) } && !form.clearClientSecret && !urlChanged
    fun save() = mcp.saveServer(existing?.id, form.name, form.url, form.localHttp, form.headerName, form.secret, form.clearSecret, existing?.enabled ?: true, form.trust,
        form.oauth, form.clientId, form.clientSecret, form.clearClientSecret)
    fun saveThen(next: (McpServerConfig) -> Unit) {
        val saved = try { save() } catch (failure: Exception) { form.note = aiProblem(failure) to true; return }
        close(); next(saved)
    }
    val previewSlug = remember(form.name, mcp.servers) {
        if (existing != null && existing.name == form.name.trim()) existing.slug
        else McpSlug.make(form.name, mcp.servers.filter { it.id != existing?.id }.map { it.slug }.toSet())
    }

    // The dialog has its own window, which doesn't follow the flag set above.
    ScaledDialog(onDismissRequest = close, properties = DialogProperties(securePolicy = if (secure) SecureFlagPolicy.SecureOn else SecureFlagPolicy.Inherit, usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val keyboard = LocalSoftwareKeyboardController.current // This window's, not the one behind it.
        val view = LocalView.current
        // Android would move this full-height window below the status bar, and its buttons behind the keyboard.
        if (Build.VERSION.SDK_INT >= 30) SideEffect { (view.parent as? DialogWindowProvider)?.window?.run { attributes = attributes.apply { fitInsetsTypes = 0 } } }
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.55f)).safeDrawingPadding().imePadding(), contentAlignment = Alignment.Center) {
        Surface(Modifier.padding(16.dp).widthIn(max = 520.dp).fillMaxWidth()
            .testTag("mcp-editor"), shape = RoundedCornerShape(14.dp), color = PaletteTheme.surface) {
            Column(Modifier.padding(20.dp)) {
                Text(if (existing == null) "Add MCP server" else "Edit @${existing.slug}", fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(form.name, { form.name = it; form.note = null }, label = { Text("Name") }, singleLine = true,
                        supportingText = { Text("Handle: @$previewSlug") }, shape = RoundedCornerShape(10.dp), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().testTag("mcp-field-name"))
                    OutlinedTextField(form.url, { form.url = it; form.note = null }, label = { Text("HTTPS endpoint") }, singleLine = true,
                        placeholder = { Text("https://example.com/mcp") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-url"))
                    if (AiEndpoint.isLocalHttp(form.url)) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(form.localHttp, role = Role.Checkbox) { form.localHttp = it; form.note = null }.testTag("mcp-local-http"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(form.localHttp, null, Modifier.padding(end = 8.dp))
                        Text("Allow unencrypted loopback HTTP on this device.", fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    Text("Authentication", fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AiChip("Header", !form.oauth, "mcp-auth-header") { form.oauth = false; form.note = null }
                        AiChip("Browser sign-in", form.oauth, "mcp-auth-browser") { form.oauth = true; form.note = null }
                    }
                    if (form.oauth) {
                        Text("The server names the site you sign in to, and Droidcast shows it to you before your browser opens.", fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
                        OutlinedTextField(form.clientId, { form.clientId = it; form.note = null }, label = { Text("Client ID (optional)") }, singleLine = true,
                            supportingText = { Text("Only if the service can't register Droidcast itself. There, use the redirect address ${McpOAuth.REDIRECT}") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-client-id"))
                        OutlinedTextField(form.clientSecret, { form.clientSecret = it; form.clearClientSecret = false; form.note = null }, label = { Text("Client secret (optional)") }, singleLine = true,
                            placeholder = { Text(if (keepsClientSecret) "Saved" else "") },
                            supportingText = { Text(if (keepsClientSecret) "Saved encrypted. Leave empty to keep." else "Encrypted on this device.") },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-client-secret"))
                        if (keepsClientSecret) TextButton(onClick = { form.clearClientSecret = true; form.clientSecret = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clear saved client secret") }
                    } else {
                        OutlinedTextField(form.headerName, { form.headerName = it; form.note = null }, label = { Text("Header name") }, singleLine = true,
                            placeholder = { Text("Authorization") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-header"))
                        OutlinedTextField(form.secret, { form.secret = it; form.clearSecret = false; form.note = null }, label = { Text("Header value") }, singleLine = true,
                            placeholder = { Text(if (keepsSecret) "Saved" else "Bearer …") },
                            supportingText = { Text(when {
                                urlChanged && existing?.hasSecret == true -> "Address changed: saved credential will not be sent. Enter a credential for the new address."
                                keepsSecret -> "Saved encrypted for this address only. Leave empty to keep."
                                else -> "Encrypted on this device and bound to this exact address."
                            }) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-secret"))
                        if (keepsSecret) TextButton(onClick = { form.clearSecret = true; form.secret = "" }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text("Clear saved credential")
                        }
                    }
                    if (existing?.hasSecret == true) when {
                        existing.oauth && (!form.oauth || urlChanged || form.clientId.trim() != existing.clientId || form.clientSecret.isNotEmpty() || form.clearClientSecret) -> "Saving this change signs you out."
                        !existing.oauth && form.oauth -> "Saving this change deletes the saved header value."
                        else -> null
                    }?.let { Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("mcp-signs-out")) }
                    Text("Permission", fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        McpTrust.entries.forEach { option ->
                            AiChip(option.label, form.trust == option, "mcp-editor-trust-${option.id}") { form.trust = option }
                        }
                    }
                    form.note?.let { (text, isError) -> AiNote(text, isError, "mcp-editor-note") }
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-cancel")) { Text("Cancel") }
                    if (form.oauth) {
                        OutlinedButton(onClick = { saveThen {} }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-save")) { Text("Save") }
                        Button(onClick = { keyboard?.hide(); saveThen(signIn) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-signin")) { Text("Save and sign in") }
                    } else {
                        OutlinedButton(onClick = {
                            if (form.busy) return@OutlinedButton
                            keyboard?.hide()
                            form.busy = true; form.note = null
                            fun values() = listOf(form.url, form.localHttp, form.headerName, form.secret, form.clearSecret)
                            val tested = values()
                            scope.launch {
                                try {
                                    val count = mcp.testConnection(existing?.id, form.url, form.localHttp, form.headerName, form.secret, form.clearSecret)
                                    if (values() == tested) form.note = (if (count == 1) "Connected · 1 tool" else "Connected · $count tools") to false
                                } catch (failure: Exception) {
                                    aiProblem(failure).let { if (values() == tested) form.note = it to true }
                                } finally { form.busy = false }
                            }
                        }, enabled = !form.busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-test")) { Text(if (form.busy) "Testing…" else "Test connection") }
                        Button(onClick = { saveThen {} }, enabled = !form.busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-save")) { Text("Save") }
                    }
                }
            }
        }
        }
    }
}

@Composable
internal fun McpTrustDialog(request: McpApprovalRequest, stop: () -> Unit) {
    // A tap meant for what was here a moment ago, such as Stop or the previous question, must not grant anything.
    var ready by remember(request) { mutableStateOf(false) }
    LaunchedEffect(request) { delay(700); ready = true }
    // Escape / dismiss always refuses just this one call and never persists a decision.
    ScaledDialog(onDismissRequest = { request.answer.complete(McpApprovalChoice.DENY) },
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
                        Text(request.arguments, fontSize = 12.sp, lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp).testTag("mcp-trust-args"))
                    }
                    Text("“Allow this chat” and “Always allow” cover every tool on @${request.serverSlug}, not only this one. “Don’t allow” refuses only this call. Change this anytime in AI settings.",
                        fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = stop, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-stop")) { Text("Stop reply") }
                    TextButton(onClick = { request.answer.complete(McpApprovalChoice.DENY) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-deny")) { Text("Don’t allow") }
                    OutlinedButton(onClick = { request.answer.complete(McpApprovalChoice.ALLOW_ONCE_CHAT) }, enabled = ready,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-chat")) { Text("Allow this chat") }
                    Button(onClick = { request.answer.complete(McpApprovalChoice.ALWAYS_ALLOW) }, enabled = ready,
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
