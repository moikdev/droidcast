package dev.tinycast.android

import android.Manifest
import android.app.AppOpsManager
import android.app.admin.DevicePolicyManager
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.hardware.camera2.CameraManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Process
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import androidx.annotation.StringRes
import androidx.camera.core.CameraSelector
import androidx.camera.core.CameraState
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class CameraFix { ALLOW, SETTINGS, RETRY }

/** Why there is no live preview, in words, and what the user can do about it. */
internal enum class CameraIssue(@StringRes private val text: Int, val fix: CameraFix?) {
    DENIED(R.string.widgets_droidcast_needs_camera_access_to_show_the, CameraFix.ALLOW),
    BLOCKED(R.string.widgets_camera_access_is_off_for_droidcast_turn_it, CameraFix.SETTINGS),
    NO_CAMERA(R.string.widgets_this_device_has_no_camera_that_droidcast_can, null),
    IN_USE(R.string.widgets_another_app_is_using_the_camera_close_that, CameraFix.RETRY),
    DISABLED(R.string.widgets_the_camera_is_turned_off_by_android_or_by, CameraFix.RETRY),
    DO_NOT_DISTURB(R.string.widgets_do_not_disturb_is_blocking_the_camera_turn, CameraFix.RETRY),
    FAILED(R.string.widgets_the_camera_stopped_working_try_again_if_it, CameraFix.RETRY);

    val message get() = tr(text)
}

internal object CameraRules {
    /** What must be true before a camera is touched. Null means it can be opened. */
    fun beforeOpening(granted: Boolean, blocked: Boolean, turnedOff: Boolean, cameras: Int): CameraIssue? = when {
        turnedOff -> CameraIssue.DISABLED
        cameras == 0 -> CameraIssue.NO_CAMERA
        granted -> null
        blocked -> CameraIssue.BLOCKED
        else -> CameraIssue.DENIED
    }

    /**
     * Android answers "no" both when it has stopped asking and when its dialog was closed without a choice.
     * Only an earlier refusal, or a second request without an answer, means that asking again does nothing.
     */
    fun stoppedAsking(granted: Boolean, rationale: Boolean, refusedBefore: Boolean, unanswered: Boolean) =
        !granted && !rationale && (refusedBefore || unanswered)

    fun whileOpen(type: CameraState.Type, error: Int?): CameraIssue? = when (error) {
        CameraState.ERROR_CAMERA_DISABLED -> CameraIssue.DISABLED
        CameraState.ERROR_DO_NOT_DISTURB_MODE_ENABLED -> CameraIssue.DO_NOT_DISTURB
        CameraState.ERROR_CAMERA_IN_USE, CameraState.ERROR_MAX_CAMERAS_IN_USE -> CameraIssue.IN_USE
        // CameraX waits in this state until whoever has the camera lets go of it.
        null -> if (type == CameraState.Type.PENDING_OPEN) CameraIssue.IN_USE else null
        // CameraX retries this one by itself, and stops at PENDING_OPEN or CLOSED if that did not help.
        CameraState.ERROR_OTHER_RECOVERABLE_ERROR ->
            if (type == CameraState.Type.PENDING_OPEN || type == CameraState.Type.CLOSED) CameraIssue.FAILED else null
        else -> CameraIssue.FAILED
    }

    /** Front first, as upstream opens on the camera facing the user. */
    fun lenses(facings: List<Int>): List<Int> = facings.filter { it >= 0 }.distinct().sorted()

    fun next(lenses: List<Int>, current: Int?): Int? = if (lenses.isEmpty()) null else lenses[(lenses.indexOf(current) + 1) % lenses.size]

    /** Upstream mirrors the preview and the photo together. Only a camera facing the user is mirrored here. */
    fun mirrors(facing: Int?, mirrored: Boolean) = mirrored && facing == CameraSelector.LENS_FACING_FRONT
}

/** A saved photo. Its pixels are already upright, so nothing that opens it has to read a rotation tag. */
internal data class Photo(val uri: Uri, val width: Int, val height: Int)

/** Choices and the last photo, held by the palette so they survive rotation. It never holds a camera. */
internal class CameraModel(private val context: Context, private val scope: CoroutineScope, private val notify: (String) -> Unit) {
    var mirrored by mirroredChoice
    var facing by facingChoice
    var photo by mutableStateOf<Photo?>(null)
    var saving by mutableStateOf(false); private set
    /** The system dialog is raised once per opening of the command. */
    var asked = false
    var blocked = false; private set
    private var unanswered = false

    fun open() { photo = null; asked = false; blocked = false; unanswered = false }

    /** [rationale] is Android's own hint after a request: true once access was refused and it will still ask again. */
    fun answered(granted: Boolean, rationale: Boolean) {
        val history = context.getSharedPreferences("camera", Context.MODE_PRIVATE)
        blocked = CameraRules.stoppedAsking(granted, rationale, history.getBoolean(REFUSED, false), unanswered)
        unanswered = !granted && !rationale
        if (granted || rationale) history.edit().putBoolean(REFUSED, rationale && !granted).apply()
    }

    fun take(capture: ImageCapture, mirror: Boolean) {
        if (saving) return
        saving = true
        capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                scope.launch {
                    // The user pressed the button, so finish the file even if the palette closes now.
                    val saved = withContext(NonCancellable + Dispatchers.IO) {
                        runCatching { PhotoFiles.save(context, image.use { PhotoFiles.upright(it.toBitmap(), it.imageInfo.rotationDegrees, mirror) }) }
                    }
                    saving = false
                    saved.onSuccess { photo = it; notify(tr(R.string.widgets_photo_saved)) }
                        .onFailure { notify(tr(R.string.widgets_couldnt_save_the_photo_check_that_the_device)) }
                }
            }
            override fun onError(exception: ImageCaptureException) { saving = false; notify(tr(R.string.widgets_couldnt_take_the_photo_try_again)) }
        })
    }

    fun delete(target: Photo) {
        scope.launch {
            val removed = withContext(Dispatchers.IO) { runCatching { context.contentResolver.delete(target.uri, null, null) } }
            if (removed.isSuccess && photo == target) photo = null
            notify(when (removed.getOrNull()) { null -> tr(R.string.widgets_couldnt_delete_the_photo); 0 -> tr(R.string.widgets_this_photo_was_already_removed); else -> tr(R.string.widgets_photo_deleted) })
        }
    }

    companion object {
        private const val REFUSED = "refused"
        /** Remembered until the app process ends, like upstream. Every opening of the palette has a model of its own. */
        private val mirroredChoice = mutableStateOf(true)
        private val facingChoice = mutableStateOf<Int?>(null)

        fun granted(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

        /** Android can withhold the camera from an app that still holds the permission. Opening it then retries without end. */
        private fun restricted(context: Context): Boolean {
            val ops = context.getSystemService(AppOpsManager::class.java)
            val mode = if (Build.VERSION.SDK_INT >= 29) ops.unsafeCheckOpRawNoThrow(AppOpsManager.OPSTR_CAMERA, Process.myUid(), context.packageName)
                else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_CAMERA, Process.myUid(), context.packageName)
            return mode == AppOpsManager.MODE_IGNORED || mode == AppOpsManager.MODE_ERRORED
        }

        fun issueBeforeOpening(context: Context, blocked: Boolean) = CameraRules.beforeOpening(granted(context), blocked,
            context.getSystemService(DevicePolicyManager::class.java)?.getCameraDisabled(null) == true || (granted(context) && restricted(context)),
            // An unreadable list is not proof of "no camera"; opening it will report the real reason.
            runCatching { context.getSystemService(CameraManager::class.java).cameraIdList.size }.getOrDefault(1))
    }
}

internal object PhotoFiles {
    private const val FOLDER = "Droidcast"
    private const val QUALITY = 95
    private val name = DateTimeFormatter.ofPattern("'Droidcast_'yyyyMMdd_HHmmss_SSS'.jpg'", Locale.ROOT)

    /** Turns the sensor's image the way the preview showed it. Writing pixels, not a tag, keeps a mirrored photo mirrored everywhere. */
    fun upright(source: Bitmap, rotation: Int, mirror: Boolean): Bitmap {
        if (rotation % 360 == 0 && !mirror) return source
        val matrix = Matrix().apply { postRotate(rotation.toFloat()); if (mirror) postScale(-1f, 1f) }
        return Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
    }

    fun save(context: Context, bitmap: Bitmap): Photo {
        val file = LocalDateTime.now().format(name)
        val write = { out: OutputStream -> if (!bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, out)) throw IOException("JPEG") }
        val uri = if (Build.VERSION.SDK_INT >= 29) saveToPictures(context, file, write) else saveToAppMedia(context, file, write)
        return Photo(uri, bitmap.width, bitmap.height)
    }

    /** An app may add and delete its own MediaStore images here without any storage permission. */
    @RequiresApi(29)
    private fun saveToPictures(context: Context, file: String, write: (OutputStream) -> Unit): Uri {
        val resolver = context.contentResolver
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, file)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$FOLDER")
            put(MediaStore.Images.Media.IS_PENDING, 1)
        }) ?: throw IOException("MediaStore")
        try {
            (resolver.openOutputStream(uri) ?: throw IOException("MediaStore")).use(write)
            resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (failure: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            throw failure
        }
    }

    /**
     * Before Android 10, adding to MediaStore needs the storage permission. The app's own media folder does not,
     * and gallery apps still see it. Android removes that folder when the app is uninstalled.
     */
    fun saveToAppMedia(context: Context, file: String, write: (OutputStream) -> Unit): Uri {
        @Suppress("DEPRECATION") val folder = context.externalMediaDirs.firstOrNull() ?: throw IOException("No storage")
        val target = File(folder, file)
        try { target.outputStream().use(write) } catch (failure: Throwable) { target.delete(); throw failure }
        MediaScannerConnection.scanFile(context, arrayOf(target.path), arrayOf("image/jpeg"), null)
        return FileProvider.getUriForFile(context, "${context.packageName}.photos", target)
    }

    /** Read back from storage, so what is shown is what was saved. */
    fun thumbnail(context: Context, photo: Photo, longestSide: Int): Bitmap? = runCatching {
        val options = BitmapFactory.Options().apply { inSampleSize = (maxOf(photo.width, photo.height) / longestSide).coerceAtLeast(1) }
        context.contentResolver.openInputStream(photo.uri)?.use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull()
}
