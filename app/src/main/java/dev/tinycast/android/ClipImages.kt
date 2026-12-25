package dev.tinycast.android

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

internal data class ClipImage(val id: String, val title: String, val mime: String, val width: Int, val height: Int, val bytes: Long) {
    val format get() = ClipImageRules.formats.getValue(mime)
    val fileName get() = "${id.removePrefix(ClipImageRules.PREFIX)}.$format"
    val size get() = "$width × $height"
    fun command() = Command(id, title, "${tr(R.string.launcher_saved_image)} · $size · ${tr(R.string.commands_enter_to_copy)}", Kind.CLIP, "image", "image picture photo $format", id, mimeType = mime)
}

/** The image screen keeps it, so its text is read each time and follows the language. */
internal class ClipImageRejected(private val text: () -> String) : IOException() { override val message get() = text() }

internal object ClipImageRules {
    /** "files:" marks content that exists only on this device, which every backup path already leaves out. */
    const val PREFIX = "files:image:"
    private const val UUID_PATTERN = "[0-9a-f-]{36}"
    const val MAX_COUNT = 100
    const val MAX_BYTES = 20L * 1024 * 1024
    const val MAX_TOTAL = 500L * 1024 * 1024
    const val MIN_FREE = 50L * 1024 * 1024
    private const val MAX_EDGE = 32_768
    /** Above the 50-megapixel photos phones take, low enough that a hostile header cannot exhaust memory. */
    private const val MAX_PIXELS = 64_000_000L
    val formats = mapOf("image/png" to "png", "image/jpeg" to "jpg", "image/webp" to "webp", "image/gif" to "gif",
        "image/heif" to "heif", "image/avif" to "avif")

    val UNREADABLE get() = tr(R.string.files_this_image_could_not_be_read_the_app_that)
    val UNSUPPORTED get() = tr(R.string.files_this_file_cant_be_opened_as_an_image)
    val TOO_LARGE get() = tr(R.string.files_this_image_is_too_large_droidcast_keeps)
    val LOW_STORAGE get() = tr(R.string.files_not_enough_free_storage_to_save_this_image)

    fun checkSize(width: Int, height: Int) {
        if (width <= 0 || height <= 0) throw ClipImageRejected { UNSUPPORTED }
        if (width > MAX_EDGE || height > MAX_EDGE || width.toLong() * height > MAX_PIXELS) throw ClipImageRejected { TOO_LARGE }
    }

    /** The power of two that brings the longest side within [maxSide]. */
    fun sampleSize(width: Int, height: Int, maxSide: Int): Int {
        var sample = 1
        while (maxOf(width, height) / sample > maxSide) sample *= 2
        return sample
    }

    fun copy(input: InputStream, output: OutputStream, limit: Long = MAX_BYTES, checkActive: () -> Unit = {}): Long {
        val buffer = ByteArray(64 * 1024)
        var total = 0L
        while (true) {
            checkActive()
            // Providers can fail with any runtime exception, not only IOException.
            val count = try { input.read(buffer) } catch (_: Exception) { throw ClipImageRejected { UNREADABLE } }
            if (count < 0) return total
            total += count
            if (total > limit) throw ClipImageRejected { TOO_LARGE }
            try { output.write(buffer, 0, count) } catch (_: IOException) { throw ClipImageRejected { LOW_STORAGE } }
        }
    }

    fun validate(existing: List<ClipImage>, added: ClipImage) {
        require(existing.size < MAX_COUNT) { tr(R.string.files_delete_an_image_first_droidcast_keeps_up_to, MAX_COUNT) }
        require(existing.sumOf { it.bytes } + added.bytes <= MAX_TOTAL) { tr(R.string.files_delete_some_images_first_droidcast_keeps_up) }
    }

    fun title(value: String) = value.trim().also {
        require(it.isNotEmpty()) { tr(R.string.commands_give_it_a_name_first) }
        require(it.length <= 512) { tr(R.string.files_use_a_name_of_up_to_512_characters) }
    }

    fun encode(items: List<ClipImage>): String = JSONArray().also { array ->
        items.forEach { array.put(JSONObject().put("id", it.id).put("title", it.title).put("mime", it.mime)
            .put("width", it.width).put("height", it.height).put("bytes", it.bytes)) }
    }.toString()

    /** The entries that can be read. Not [whole] when any is damaged, which must not look like images that were deleted. */
    class Stored(val items: List<ClipImage>, val whole: Boolean)

    fun decode(text: String): Stored {
        val array = runCatching { JSONArray(text) }.getOrNull() ?: return Stored(emptyList(), whole = false)
        val items = (0 until array.length()).mapNotNull { index ->
            runCatching {
                val item = array.getJSONObject(index)
                ClipImage(item.getString("id"), item.getString("title"), item.getString("mime"),
                    item.getInt("width"), item.getInt("height"), item.getLong("bytes")).also {
                    require(Regex("$PREFIX$UUID_PATTERN").matches(it.id) && it.mime in formats)
                }
            }.getOrNull()
        }.distinctBy { it.id }
        return Stored(items, whole = items.size == array.length())
    }

    /** The id of a saved image from its file name. Null for a file that was still being received. */
    fun idOf(fileName: String): String? = fileName.substringBeforeLast('.', "").takeIf { Regex(UUID_PATTERN).matches(it) }?.let { PREFIX + it }
}

/** Read-only links to saved images, granted one at a time to the app that pastes or receives them. */
class ClipImageProvider : FileProvider()

/**
 * Saved images: the original files in private storage and a small list describing them.
 * One instance serves every window, so a file is never swept while another window is saving it.
 */
internal class ClipImages(private val context: Context, name: String = "clip-images") {
    private val directory = File(context.filesDir, name)
    private val prefs = context.getSharedPreferences(name, Context.MODE_PRIVATE)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val decoding = Dispatchers.IO.limitedParallelism(2)
    private val pictures = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    private val authority = "${context.packageName}.clips"
    var items by mutableStateOf<List<ClipImage>>(emptyList()); private set
    /** Until the damaged list is whole again it stays as it is on disk, so a stopped rebuild starts over and no file counts as a leftover. */
    private var rebuilding = false

    init {
        // A crash or a killed process can leave a file without an entry, or an entry without its file.
        val files = directory.list().orEmpty().toSet()
        // The first start stores an empty list, so a missing one is damaged too: Android could not read its file.
        val text = prefs.getString("items", null)
        val stored = ClipImageRules.decode(text ?: "[]")
        items = stored.items.filter { it.fileName in files }
        val others = files - items.map { it.fileName }.toSet()
        if (!stored.whole || text == null) rebuild(others)
        else if (others.isNotEmpty()) scope.launch { others.forEach { File(directory, it).delete() } }
    }

    /** Part of the list is damaged, so [files] may be images people saved. Only their names are lost. */
    private fun rebuild(files: Set<String>) {
        rebuilding = true
        scope.launch {
            val found = files.map { File(directory, it) }.sortedByDescending { it.lastModified() }.mapNotNull { file ->
                val id = ClipImageRules.idOf(file.name) ?: return@mapNotNull null
                runCatching { describe(file, id) }.getOrNull()?.takeIf { it.fileName == file.name }?.copy(title = tr(R.string.files_recovered_image))
            }.distinctBy { it.id }
            withContext(Dispatchers.Main) {
                rebuilding = false
                update(items + found.filter { find(it.id) == null })
            }
        }
    }

    fun find(id: String) = items.firstOrNull { it.id == id }
    fun file(image: ClipImage) = File(directory, image.fileName)
    fun uri(image: ClipImage): Uri = FileProvider.getUriForFile(context, authority, file(image))

    /** Copies and checks an image without adding it to the collection. Follow with [add] or [discard]. */
    suspend fun stage(uri: Uri, timeoutMillis: Long = 30_000): ClipImage {
        // Another app must not be able to point Droidcast at its own private files.
        if (uri.scheme != "content") throw ClipImageRejected { ClipImageRules.UNREADABLE }
        if (uri.authority?.substringAfterLast('@') == authority) throw ClipImageRejected { tr(R.string.files_this_image_is_already_saved_in_droidcast) }
        val id = UUID.randomUUID().toString()
        val source = AtomicReference<InputStream?>()
        val work = scope.async { receive(uri, id, source) }
        var delivered = false
        try {
            val image = withTimeoutOrNull(timeoutMillis) { work.await() }
                ?: throw ClipImageRejected { tr(R.string.files_the_other_app_took_too_long_to_send_this) }
            delivered = true
            return image
        } finally {
            if (!delivered) {
                work.cancel()
                // Closing the source releases a read that is stuck in the other app.
                scope.launch {
                    fun sweep() = directory.listFiles { file -> file.name.startsWith(id) }?.forEach { it.delete() }
                    // On Android 8 the read can stay stuck until the other app ends. What it wrote must not stay with it.
                    sweep()
                    runCatching { source.get()?.close() }
                    work.join()
                    sweep()
                }
            }
        }
    }

    private fun CoroutineScope.receive(uri: Uri, id: String, source: AtomicReference<InputStream?>): ClipImage {
        directory.mkdirs()
        if (directory.usableSpace < ClipImageRules.MIN_FREE) throw ClipImageRejected { ClipImageRules.LOW_STORAGE }
        val received = File(directory, id)
        val input = try { context.contentResolver.openInputStream(uri) } catch (_: Exception) { null }
            ?: throw ClipImageRejected { ClipImageRules.UNREADABLE }
        source.set(input)
        try {
            input.use {
                val output = try { FileOutputStream(received) } catch (_: IOException) { throw ClipImageRejected { ClipImageRules.LOW_STORAGE } }
                output.use { file ->
                    ClipImageRules.copy(input, file) { ensureActive() }
                    try { file.fd.sync() } catch (_: IOException) { throw ClipImageRejected { ClipImageRules.LOW_STORAGE } }
                }
            }
        } catch (rejected: ClipImageRejected) { throw rejected } catch (cancelled: CancellationException) { throw cancelled }
        // Closing the source can fail too, also after everything was read.
        catch (_: Exception) { throw ClipImageRejected { ClipImageRules.UNREADABLE } }
        val image = describe(received, ClipImageRules.PREFIX + id)
        decode(received, image.mime, 256) ?: throw ClipImageRejected { ClipImageRules.UNSUPPORTED }
        ensureActive()
        if (!received.renameTo(file(image))) throw ClipImageRejected { ClipImageRules.LOW_STORAGE }
        return image
    }

    private fun describe(file: File, id: String): ClipImage {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        // Trust what the file contains, not the type its sender claims.
        val mime = bounds.outMimeType?.takeIf { it in ClipImageRules.formats } ?: throw ClipImageRejected { ClipImageRules.UNSUPPORTED }
        ClipImageRules.checkSize(bounds.outWidth, bounds.outHeight)
        val turned = orientation(file, mime) in ExifInterface.ORIENTATION_TRANSPOSE..ExifInterface.ORIENTATION_ROTATE_270
        return ClipImage(id, "", mime, if (turned) bounds.outHeight else bounds.outWidth, if (turned) bounds.outWidth else bounds.outHeight, file.length())
    }

    fun add(staged: ClipImage, title: String): ClipImage {
        ClipImageRules.validate(items, staged)
        val image = staged.copy(title = ClipImageRules.title(title))
        update(listOf(image) + items)
        return image
    }
    fun rename(id: String, title: String) {
        val name = ClipImageRules.title(title)
        require(find(id) != null) { tr(R.string.files_this_image_was_removed) }
        update(items.map { if (it.id == id) it.copy(title = name) else it })
    }
    /** Drops a staged image that was not added. */
    fun discard(image: ClipImage) {
        if (find(image.id) == null) scope.launch { file(image).delete() }
    }
    fun delete(id: String) {
        val image = find(id) ?: return
        update(items - image)
        discard(image)
        pictures.snapshot().keys.filter { it.startsWith("$id/") }.forEach(pictures::remove)
    }
    private fun update(next: List<ClipImage>) {
        items = next
        if (!rebuilding) prefs.edit().putString("items", ClipImageRules.encode(next)).apply()
    }

    fun cachedPicture(image: ClipImage, maxSide: Int): Bitmap? = pictures.get("${image.id}/$maxSide")
    suspend fun picture(image: ClipImage, maxSide: Int): Bitmap? = cachedPicture(image, maxSide) ?: withContext(decoding) {
        decode(file(image), image.mime, maxSide)?.also { pictures.put("${image.id}/$maxSide", it) }
    }

    private fun decode(file: File, mime: String, maxSide: Int): Bitmap? = try {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, options)
        options.inSampleSize = ClipImageRules.sampleSize(options.outWidth, options.outHeight, maxSide)
        options.inJustDecodeBounds = false
        BitmapFactory.decodeFile(file.path, options)?.let { upright(it, orientation(file, mime)) }
    } catch (_: OutOfMemoryError) { null }

    // The platform reader covers the formats decoded here from API 26, so no AndroidX dependency is needed.
    @SuppressLint("ExifInterface")
    private fun orientation(file: File, mime: String): Int {
        // These decoders already apply the rotation stored in the container.
        if (mime == "image/heif" || mime == "image/avif") return ExifInterface.ORIENTATION_NORMAL
        return runCatching { ExifInterface(file.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    }

    private fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    companion object {
        @SuppressLint("StaticFieldLeak") private var instance: ClipImages? = null
        @Synchronized fun get(context: Context): ClipImages = instance ?: ClipImages(context.applicationContext).also { instance = it }
    }
}
