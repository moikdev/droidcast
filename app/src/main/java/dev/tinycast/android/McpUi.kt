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
    var note by mutableStateOf<Pair<KeptText, Boolean>?>(null)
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
    Text(tr(R.string.mcp_mcp_servers), fontSize = 16.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
    Text(tr(R.string.mcp_connect_remote_https_model_context_protocol),
        fontSize = 12.sp, lineHeight = 18.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 6.dp).testTag("mcp-scope-note"))

    Row(Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp)
        .toggleable(mcp.enabled, role = Role.Switch) { mcp.updateEnabled(it) }.testTag("mcp-enabled-toggle"),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr(R.string.mcp_enable_mcp_tools_in_ai_chat), fontSize = 14.sp)
            Text(when {
                !mcp.enabled -> tr(R.string.mcp_off_ai_chat_doesnt_contact_any_server_or)
                !aiEnabled -> tr(R.string.mcp_on_waiting_for_an_ai_provider_above)
                else -> tr(R.string.mcp_on_type_handle_to_limit_a_message_to_one)
            }, fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("mcp-enabled-state"))
        }
        Switch(mcp.enabled, null)
    }

    Text(tr(R.string.mcp_tool_call_rounds_per_reply), fontSize = 13.sp, modifier = Modifier.padding(top = 12.dp))
    FlowRow(Modifier.padding(top = 6.dp), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
        McpRounds.entries.forEach { option ->
            AiChip(option.label, mcp.rounds == option, "mcp-rounds-${option.id}") { mcp.updateRounds(option) }
        }
    }

    Text(tr(R.string.mcp_servers_and_credentials_stay_out_of_backups), fontSize = 12.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 10.dp))

    Spacer(Modifier.height(12.dp))
    if (mcp.servers.isEmpty()) {
        Text(tr(R.string.mcp_no_mcp_servers_added), fontSize = 13.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(vertical = 8.dp).testTag("mcp-empty"))
    } else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        mcp.servers.forEach { server ->
            McpServerRow(mcp, server, signIn = ::signIn, edit = { editor.form = McpForm(server) }, confirmRemove = { removing = server })
        }
    }

    OutlinedButton(onClick = { editor.form = McpForm(null) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp).heightIn(min = 48.dp).testTag("mcp-add-server")) {
        Text(tr(R.string.mcp_add_mcp_server))
    }

    editor.form?.let { McpServerEditorDialog(mcp, it, ::signIn) { editor.form = null } }
    mcp.prompts.current?.let { prompt -> ExtensionPromptDialog(prompt, mcp.servers.firstOrNull { it.id == mcp.signingIn }?.name.orEmpty()) }

    removing?.let { target ->
        PaletteChoiceMenu(true, { removing = null }, listOf(
            PaletteChoice("mcp-confirm-remove", tr(R.string.mcp_remove, target.slug), icon = "trash") {
                mcp.removeServer(target.id); removing = null
            },
            PaletteChoice("mcp-keep-server", tr(R.string.mcp_keep_server), icon = "close") { removing = null }
        ), title = tr(R.string.mcp_remove_and_its_saved_credential, target.name))
    }
}

@Composable
private fun McpServerRow(mcp: McpManager, server: McpServerConfig, signIn: (McpServerConfig) -> Unit, edit: () -> Unit, confirmRemove: () -> Unit) {
    val status = mcp.statuses[server.id] ?: McpStatus.Stopped
    val scope = rememberCoroutineScope()
    var testing by remember(server.id) { mutableStateOf(false) }
    var testNote by remember(server.id) { mutableStateOf<Pair<KeptText, Boolean>?>(null) }
    var trustMenu by remember(server.id) { mutableStateOf(false) }

    Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator),
        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-server-${server.slug}")) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("@${server.slug} · ${server.name}", fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("HTTP · ${if (mcp.signingIn == server.id) tr(R.string.mcp_signing_in) else if (server.oauth && !server.hasSecret) tr(R.string.mcp_not_signed_in) else if (server.oauth && status == McpStatus.Stopped) tr(R.string.mcp_signed_in) else status.label}", fontSize = 12.sp, color = if (status is McpStatus.Error) MaterialTheme.colorScheme.error else PaletteTheme.secondary,
                        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("mcp-status-${server.slug}"))
                    Text(server.url, fontSize = 11.sp, color = PaletteTheme.tertiary, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                Switch(server.enabled, { mcp.setServerEnabled(server.id, it) }, modifier = Modifier.semantics { contentDescription = tr(R.string.mcp_use, server.name) }.testTag("mcp-toggle-${server.slug}"))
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
                            testNote = connected(count)
                        } catch (failure: Exception) {
                            testNote = aiProblem(failure) to true
                        } finally { testing = false }
                    }
                }, enabled = !testing, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-test-${server.slug}")) {
                    Text(if (testing) tr(R.string.mcp_testing) else tr(R.string.mcp_test), fontSize = 12.sp)
                }
                TextButton(onClick = edit, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-edit-${server.slug}")) { Text(tr(R.string.edit), fontSize = 12.sp) }
                if (server.oauth) when {
                    mcp.signingIn == server.id -> TextButton(onClick = { mcp.cancelSignIn(server.id) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signin-cancel-${server.slug}")) { Text(tr(R.string.mcp_cancel_sign_in), fontSize = 12.sp) }
                    server.hasSecret -> TextButton(onClick = { mcp.signOutServer(server.id); testNote = null; mcp.signInNotes[server.id] = KeptText(R.string.mcp_signed_out_to_end_the_access_itself_remove) to false },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signout-${server.slug}")) { Text(tr(R.string.mcp_sign_out), fontSize = 12.sp) }
                    else -> TextButton(onClick = { testNote = null; signIn(server) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signin-${server.slug}")) { Text(tr(R.string.mcp_sign_in), fontSize = 12.sp) }
                } else if (server.hasSecret) TextButton(onClick = { mcp.signOutServer(server.id); testNote = KeptText(R.string.mcp_credential_removed) to true },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-signout-${server.slug}")) { Text(tr(R.string.mcp_clear_key), fontSize = 12.sp) }
                TextButton(onClick = confirmRemove, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-remove-${server.slug}")) { Text(tr(R.string.remove), fontSize = 12.sp) }
            }
            testNote?.let { (note, isError) -> AiNote(note.text, isError, "mcp-test-note-${server.slug}") }
            mcp.signInNotes[server.id]?.let { (note, isError) -> AiNote(note.text, isError, "mcp-signin-note-${server.slug}") }
        }
    }

    PaletteChoiceMenu(trustMenu, { trustMenu = false }, McpTrust.entries.map { choice ->
        PaletteChoice("mcp-trust-option-${choice.id}", choice.label, checked = server.trust == choice) {
            mcp.setServerTrust(server.id, choice); trustMenu = false
        }
    }, title = tr(R.string.mcp_permission_for, server.slug))
}

/** What a working test says, and that it is not a failure. */
private fun connected(count: Int) = KeptText.count(R.plurals.mcp_connected_tools, count) to false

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
                Text(if (existing == null) tr(R.string.mcp_add_mcp_server_2) else tr(R.string.mcp_edit, existing.slug), fontSize = 18.sp, fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { heading() })
                Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()).padding(top = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(form.name, { form.name = it; form.note = null }, label = { Text(tr(R.string.name)) }, singleLine = true,
                        supportingText = { Text(tr(R.string.mcp_handle, previewSlug)) }, shape = RoundedCornerShape(10.dp), keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth().testTag("mcp-field-name"))
                    OutlinedTextField(form.url, { form.url = it; form.note = null }, label = { Text(tr(R.string.mcp_https_endpoint)) }, singleLine = true,
                        placeholder = { Text("https://example.com/mcp") },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-url"))
                    if (AiEndpoint.isLocalHttp(form.url)) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
                        .toggleable(form.localHttp, role = Role.Checkbox) { form.localHttp = it; form.note = null }.testTag("mcp-local-http"),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(form.localHttp, null, Modifier.padding(end = 8.dp))
                        Text(tr(R.string.mcp_allow_unencrypted_loopback_http_on_this), fontSize = 12.sp, lineHeight = 17.sp)
                    }
                    Text(tr(R.string.mcp_authentication), fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        AiChip(tr(R.string.mcp_header), !form.oauth, "mcp-auth-header") { form.oauth = false; form.note = null }
                        AiChip(tr(R.string.mcp_browser_sign_in), form.oauth, "mcp-auth-browser") { form.oauth = true; form.note = null }
                    }
                    if (form.oauth) {
                        Text(tr(R.string.mcp_the_server_names_the_site_you_sign_in_to_and), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
                        OutlinedTextField(form.clientId, { form.clientId = it; form.note = null }, label = { Text(tr(R.string.mcp_client_id_optional)) }, singleLine = true,
                            supportingText = { Text(tr(R.string.mcp_only_if_the_service_cant_register_droidcast, McpOAuth.REDIRECT)) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-client-id"))
                        OutlinedTextField(form.clientSecret, { form.clientSecret = it; form.clearClientSecret = false; form.note = null }, label = { Text(tr(R.string.mcp_client_secret_optional)) }, singleLine = true,
                            placeholder = { Text(if (keepsClientSecret) tr(R.string.mcp_saved) else "") },
                            supportingText = { Text(if (keepsClientSecret) tr(R.string.mcp_saved_encrypted_leave_empty_to_keep) else tr(R.string.mcp_encrypted_on_this_device)) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-client-secret"))
                        if (keepsClientSecret) TextButton(onClick = { form.clearClientSecret = true; form.clientSecret = "" }, modifier = Modifier.heightIn(min = 48.dp)) { Text(tr(R.string.mcp_clear_saved_client_secret)) }
                    } else {
                        OutlinedTextField(form.headerName, { form.headerName = it; form.note = null }, label = { Text(tr(R.string.mcp_header_name)) }, singleLine = true,
                            placeholder = { Text("Authorization") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-header"))
                        OutlinedTextField(form.secret, { form.secret = it; form.clearSecret = false; form.note = null }, label = { Text(tr(R.string.mcp_header_value)) }, singleLine = true,
                            placeholder = { Text(if (keepsSecret) tr(R.string.mcp_saved) else "Bearer …") },
                            supportingText = { Text(when {
                                urlChanged && existing?.hasSecret == true -> tr(R.string.mcp_address_changed_saved_credential_will_not_be)
                                keepsSecret -> tr(R.string.mcp_saved_encrypted_for_this_address_only_leave)
                                else -> tr(R.string.mcp_encrypted_on_this_device_and_bound_to_this)
                            }) },
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                            shape = RoundedCornerShape(10.dp), modifier = Modifier.fillMaxWidth().testTag("mcp-field-secret"))
                        if (keepsSecret) TextButton(onClick = { form.clearSecret = true; form.secret = "" }, modifier = Modifier.heightIn(min = 48.dp)) {
                            Text(tr(R.string.mcp_clear_saved_credential))
                        }
                    }
                    if (existing?.hasSecret == true) when {
                        existing.oauth && (!form.oauth || urlChanged || form.clientId.trim() != existing.clientId || form.clientSecret.isNotEmpty() || form.clearClientSecret) -> tr(R.string.mcp_saving_this_change_signs_you_out)
                        !existing.oauth && form.oauth -> tr(R.string.mcp_saving_this_change_deletes_the_saved)
                        else -> null
                    }?.let { Text(it, fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.testTag("mcp-signs-out")) }
                    Text(tr(R.string.mcp_permission), fontSize = 13.sp)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        McpTrust.entries.forEach { option ->
                            AiChip(option.label, form.trust == option, "mcp-editor-trust-${option.id}") { form.trust = option }
                        }
                    }
                    form.note?.let { (note, isError) -> AiNote(note.text, isError, "mcp-editor-note") }
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = close, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-cancel")) { Text(tr(R.string.cancel)) }
                    if (form.oauth) {
                        OutlinedButton(onClick = { saveThen {} }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-save")) { Text(tr(R.string.save)) }
                        Button(onClick = { keyboard?.hide(); saveThen(signIn) }, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-signin")) { Text(tr(R.string.mcp_save_and_sign_in)) }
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
                                    if (values() == tested) form.note = connected(count)
                                } catch (failure: Exception) {
                                    aiProblem(failure).let { if (values() == tested) form.note = it to true }
                                } finally { form.busy = false }
                            }
                        }, enabled = !form.busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-test")) { Text(if (form.busy) tr(R.string.mcp_testing) else tr(R.string.mcp_test_connection)) }
                        Button(onClick = { saveThen {} }, enabled = !form.busy, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-editor-save")) { Text(tr(R.string.save)) }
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
                    Text(tr(R.string.mcp_allow_to_run, request.serverSlug, request.toolName), fontSize = 18.sp, lineHeight = 25.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.semantics { heading() })
                    Text("${request.serverName} (${request.serverUrl})", fontSize = 12.sp, color = PaletteTheme.secondary)
                    Surface(color = PaletteTheme.control, shape = RoundedCornerShape(8.dp), modifier = Modifier.fillMaxWidth()) {
                        Text(request.arguments, fontSize = 12.sp, lineHeight = 17.sp,
                            modifier = Modifier.padding(10.dp).testTag("mcp-trust-args"))
                    }
                    Text(tr(R.string.mcp_allow_this_chat_and_always_allow_cover_every, request.serverSlug),
                        fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary)
                }
                FlowRow(Modifier.fillMaxWidth().padding(top = 14.dp), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End)) {
                    TextButton(onClick = stop, modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-stop")) { Text(tr(R.string.mcp_stop_reply)) }
                    TextButton(onClick = { request.answer.complete(McpApprovalChoice.DENY) },
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-deny")) { Text(tr(R.string.mcp_dont_allow)) }
                    OutlinedButton(onClick = { request.answer.complete(McpApprovalChoice.ALLOW_ONCE_CHAT) }, enabled = ready,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-chat")) { Text(tr(R.string.mcp_allow_this_chat)) }
                    Button(onClick = { request.answer.complete(McpApprovalChoice.ALWAYS_ALLOW) }, enabled = ready,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("mcp-trust-always")) { Text(tr(R.string.always_allow)) }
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
                Text(use.status, fontSize = 11.sp, color = if (use.failed) MaterialTheme.colorScheme.error else PaletteTheme.secondary, maxLines = 4, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            }
        }
    }
}
