package dev.tinycast.android

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.net.Uri
import android.provider.Settings
import android.util.Size
import android.view.Surface
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.compose.CameraXViewfinder
import androidx.camera.core.AspectRatio
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.Preview
import androidx.camera.core.SurfaceRequest
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.camera.viewfinder.core.ImplementationMode
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.*
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Observer
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** CameraX itself waits about six seconds for a camera the device lists but does not have. */
private const val START_LIMIT_MS = 20_000L

/**
 * Waits for [work] and continues on the main thread. The app's own effects do that already, but in a Compose UI test
 * they continue wherever the work ended, and Compose can lose a state change that comes from another thread.
 */
private suspend fun <T> backOnMain(work: suspend () -> T): T = withContext(Dispatchers.Main.immediate) { work() }

/** The live preview, or the photo just taken. The camera belongs to the preview and closes when it leaves the screen. */
@Composable
internal fun CameraScreen(model: CameraModel, notify: (String) -> Unit, close: () -> Unit) {
    val photo = model.photo
    if (photo == null) LiveCamera(model, close) else TakenPhoto(model, photo, notify, close)
}

@Composable
private fun LiveCamera(model: CameraModel, close: () -> Unit) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    var issue by remember { mutableStateOf(CameraModel.issueBeforeOpening(context, model.blocked)) }
    var attempt by remember { mutableIntStateOf(0) }
    var lenses by remember { mutableStateOf(emptyList<Int>()) }
    var request by remember { mutableStateOf<SurfaceRequest?>(null) }
    var capture by remember { mutableStateOf<ImageCapture?>(null) }
    var live by remember { mutableStateOf(false) }

    fun retry() { issue = CameraModel.issueBeforeOpening(context, model.blocked); attempt++ }
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        model.answered(granted, activity?.shouldShowRequestPermissionRationale(Manifest.permission.CAMERA) == true)
        retry()
    }
    LaunchedEffect(Unit) {
        if (issue == CameraIssue.DENIED && !model.asked) { model.asked = true; permission.launch(Manifest.permission.CAMERA) }
    }
    // Access can be granted in Android settings while this screen waits.
    LifecycleResumeEffect(Unit) {
        if (issue in setOf(CameraIssue.DENIED, CameraIssue.BLOCKED) && CameraModel.granted(context)) retry()
        onPauseOrDispose { }
    }
    // Two landscape directions share one configuration, and a window can move to a display that is turned differently.
    val rotation by produceState(view.display?.rotation ?: Surface.ROTATION_0, view, LocalConfiguration.current) {
        view.display?.let { value = it.rotation }
        val displays = context.getSystemService(DisplayManager::class.java)
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(id: Int) = Unit
            override fun onDisplayRemoved(id: Int) = Unit
            override fun onDisplayChanged(id: Int) { view.display?.let { value = it.rotation } }
        }
        displays.registerDisplayListener(listener, null)
        awaitDispose { displays.unregisterDisplayListener(listener) }
    }

    val ready = CameraModel.granted(context)
    LaunchedEffect(ready, model.facing, attempt, rotation) {
        if (!ready || CameraModel.issueBeforeOpening(context, model.blocked) != null) return@LaunchedEffect
        try {
            val provider = backOnMain { ProcessCameraProvider.awaitInstance(context) }
            lenses = CameraRules.lenses(provider.availableCameraInfos.map { it.lensFacing })
            val facing = model.facing?.takeIf { it in lenses } ?: lenses.firstOrNull()
            if (facing == null) { issue = CameraIssue.NO_CAMERA; return@LaunchedEffect }
            if (model.facing != facing) { model.facing = facing; return@LaunchedEffect }
            // One shape for both streams, so the preview shows the whole photo. The size limit keeps a very large sensor within memory.
            val shape = AspectRatioStrategy(AspectRatio.RATIO_4_3, AspectRatioStrategy.FALLBACK_RULE_AUTO)
            val preview = Preview.Builder().setTargetRotation(rotation)
                .setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(shape).build()).build()
            val still = ImageCapture.Builder().setTargetRotation(rotation).setResolutionSelector(ResolutionSelector.Builder().setAspectRatioStrategy(shape)
                .setResolutionStrategy(ResolutionStrategy(Size(4096, 3072), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
            preview.setSurfaceProvider { request = it }
            val camera = provider.bindToLifecycle(owner, CameraSelector.Builder().requireLensFacing(facing).build(), preview, still)
            val watcher = Observer<CameraState> { state ->
                live = state.type == CameraState.Type.OPEN
                issue = CameraRules.whileOpen(state.type, state.error?.code)
                // Access can be withdrawn while the camera runs; the camera itself reports only a general error.
                if (state.error != null) CameraModel.issueBeforeOpening(context, model.blocked)?.let { issue = it }
            }
            camera.cameraInfo.cameraState.observe(owner, watcher)
            capture = still
            try { awaitCancellation() } finally {
                camera.cameraInfo.cameraState.removeObserver(watcher)
                provider.unbind(preview, still)
                live = false; capture = null; request = null
            }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { issue = CameraIssue.FAILED }
    }

    LaunchedEffect(ready, live, issue) {
        if (ready && !live && issue == null) { delay(START_LIMIT_MS); issue = CameraIssue.FAILED }
    }

    val mirror = CameraRules.mirrors(model.facing, model.mirrored)
    val canTake = live && issue == null && !model.saving
    fun take() { capture?.takeIf { canTake }?.let { model.take(it, mirror) } }
    CameraFrame(tr(R.string.widgets_camera), close, ::take, stage = {
        request?.let {
            CameraXViewfinder(it, Modifier.fillMaxSize()
                // The front preview already arrives mirrored, so only the unmirrored choice needs a flip.
                .graphicsLayer { scaleX = if (model.facing == CameraSelector.LENS_FACING_FRONT && !mirror) -1f else 1f }
                .semantics { contentDescription = if (mirror) tr(R.string.widgets_live_camera_preview_mirrored) else tr(R.string.widgets_live_camera_preview) }.testTag("camera-preview"),
                ImplementationMode.EMBEDDED, contentScale = ContentScale.Fit)
        }
        val waiting = issue
        if (waiting != null) StageMessage(waiting.message) {
            when (waiting.fix) {
                CameraFix.ALLOW -> StageButton(tr(R.string.widgets_allow_camera)) { permission.launch(Manifest.permission.CAMERA) }
                CameraFix.SETTINGS -> StageButton(tr(R.string.widgets_open_android_settings)) { openAppSettings(context) }
                CameraFix.RETRY -> StageButton(tr(R.string.try_again), ::retry)
                null -> Unit
            }
        } else if (!live) StageMessage(tr(R.string.widgets_starting_the_camera))
    }) {
        if (model.facing == CameraSelector.LENS_FACING_FRONT && issue == null) {
            CameraToggle(tr(R.string.widgets_mirror), "mirror", model.mirrored, "camera-mirror") { model.mirrored = it }
            Spacer(Modifier.width(8.dp))
        }
        if (lenses.size > 1) CameraButton(tr(R.string.widgets_switch_camera), "switch-camera", "camera-switch", enabled = !model.saving) {
            model.facing = CameraRules.next(lenses, model.facing)
        }
        Spacer(Modifier.weight(1f))
        if (issue == null) Button(::take, enabled = canTake, modifier = Modifier.heightIn(min = 48.dp).testTag("camera-take")) {
            Text(if (model.saving) tr(R.string.widgets_saving) else tr(R.string.widgets_take_photo))
        }
    }
}

@Composable
private fun TakenPhoto(model: CameraModel, photo: Photo, notify: (String) -> Unit, close: () -> Unit) {
    val context = LocalContext.current
    var confirming by remember(photo) { mutableStateOf(false) }
    var loaded by remember(photo) { mutableStateOf(false) }
    val image by produceState<android.graphics.Bitmap?>(null, photo) {
        value = backOnMain { withContext(Dispatchers.IO) { PhotoFiles.thumbnail(context, photo, 1600) } }
        loaded = true
    }
    fun copy() {
        context.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newUri(context.contentResolver, "Photo", photo.uri))
        notify(tr(R.string.widgets_photo_copied))
    }
    CameraFrame(tr(R.string.widgets_photo), close, { if (!confirming && image != null) copy() }, stage = {
        val shown = image
        if (shown != null) Image(shown.asImageBitmap(), tr(R.string.widgets_the_photo_you_took_by_pixels, photo.width, photo.height),
            Modifier.fillMaxSize().testTag("camera-photo"), contentScale = ContentScale.Fit)
        else StageMessage(if (loaded) tr(R.string.widgets_this_photo_cant_be_opened_it_may_have_been) else tr(R.string.widgets_opening_the_photo))
    }) {
        if (confirming) {
            Text(tr(R.string.widgets_delete_this_photo), fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(start = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
            TextButton({ confirming = false }, Modifier.heightIn(min = 48.dp).testTag("camera-keep")) { Text(tr(R.string.widgets_keep)) }
            Spacer(Modifier.width(8.dp))
            Button({ model.delete(photo); close() }, Modifier.heightIn(min = 48.dp).testTag("camera-confirm-delete"),
                colors = ButtonDefaults.buttonColors(containerColor = PaletteTheme.destructive)) { Text(tr(R.string.delete)) }
        } else {
            CameraButton(tr(R.string.delete), "trash", "camera-delete") { confirming = true }
            CameraButton(tr(R.string.share), "share", "camera-share", enabled = image != null) { sharePhoto(context, photo.uri, notify) }
            CameraButton(tr(R.string.widgets_take_another), "camera", "camera-again") { model.photo = null }
            Spacer(Modifier.weight(1f))
            Button(::copy, enabled = image != null, modifier = Modifier.heightIn(min = 48.dp).testTag("camera-copy")) { Text(tr(R.string.widgets_copy_photo)) }
        }
    }
}

private fun sharePhoto(context: Context, uri: Uri, notify: (String) -> Unit) {
    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).apply { clipData = ClipData.newRawUri("Photo", uri) }
    runCatching { context.startActivity(Intent.createChooser(send, tr(R.string.widgets_share_photo))) }.onFailure { notify(tr(R.string.widgets_no_available_app_can_share_this_photo)) }
}

private fun openAppSettings(context: Context) {
    context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)))
}

/** Icons replace words when the footer is narrow or the font is large. */
@Composable
private fun footerHasWords() = LocalPaletteWide.current && LocalDensity.current.fontScale <= 1.3f

@Composable
private fun CameraFrame(title: String, close: () -> Unit, primary: () -> Unit, stage: @Composable BoxScope.() -> Unit, footer: @Composable RowScope.() -> Unit) {
    val focus = remember { FocusRequester() }
    var placed by remember { mutableStateOf(false) }
    LaunchedEffect(placed) { if (placed) focus.requestFocus() }
    PaletteFrame(close, Modifier.focusRequester(focus).onGloballyPositioned { placed = true }
        .onPreviewKeyEvent { if (it.type == KeyEventType.KeyDown && it.key == Key.Escape) { close(); true } else false }
        // Not a preview handler: Enter on a focused button presses that button.
        .onKeyEvent {
            if (it.key != Key.Enter && it.key != Key.NumPadEnter) return@onKeyEvent false
            if (it.type == KeyEventType.KeyDown && it.nativeKeyEvent.repeatCount == 0) primary()
            true
        }.focusable(), tag = "camera-screen") {
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.header).paletteHeaderSurface().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(close, Modifier.size(48.dp).semantics { contentDescription = tr(R.string.back_to_commands) }.testTag("inline-back")) { Glyph("back", PaletteTheme.ink, 24) }
            Spacer(Modifier.width(2.dp))
            Text(title, fontSize = 20.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.weight(1f).fillMaxWidth().background(Color.Black), contentAlignment = Alignment.Center, content = stage)
        Row(Modifier.fillMaxWidth().heightIn(min = PaletteTheme.footer).paletteFooterSurface().testTag("palette-footer").padding(horizontal = 12.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically, content = footer)
    }
}

@Composable
private fun StageMessage(message: String, action: @Composable () -> Unit = {}) {
    Column(Modifier.fillMaxSize().background(PaletteTheme.background).verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(message, fontSize = 14.sp, lineHeight = 21.sp, textAlign = TextAlign.Center, color = PaletteTheme.ink,
            modifier = Modifier.widthIn(max = 420.dp).semantics { liveRegion = LiveRegionMode.Polite }.testTag("camera-status"))
        action()
    }
}

@Composable
private fun StageButton(label: String, click: () -> Unit) {
    Spacer(Modifier.height(16.dp))
    Button(click, Modifier.heightIn(min = 48.dp).testTag("camera-fix")) { Text(label) }
}

@Composable
private fun CameraButton(label: String, icon: String, tag: String, enabled: Boolean = true, click: () -> Unit) {
    if (footerHasWords()) TextButton(click, Modifier.heightIn(min = 48.dp).testTag(tag), enabled) { Text(label) }
    else IconButton(click, Modifier.size(48.dp).semantics { contentDescription = label }.testTag(tag), enabled) { Glyph(icon, PaletteTheme.ink, 22) }
}

@Composable
private fun CameraToggle(label: String, icon: String, checked: Boolean, tag: String, change: (Boolean) -> Unit) {
    if (footerHasWords()) FilterChip(checked, { change(!checked) }, { Text(label) }, Modifier.heightIn(min = 48.dp).testTag(tag),
        colors = FilterChipDefaults.filterChipColors(labelColor = PaletteTheme.secondary, selectedContainerColor = PaletteTheme.selection, selectedLabelColor = PaletteTheme.ink))
    else IconToggleButton(checked, change, Modifier.size(48.dp).semantics { contentDescription = label }.testTag(tag),
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = PaletteTheme.selection)) { Glyph(icon, if (checked) PaletteTheme.ink else PaletteTheme.secondary, 22) }
}
