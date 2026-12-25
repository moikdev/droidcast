package dev.tinycast.android

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.content.ContentResolver
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.os.Process
import android.provider.DocumentsContract.Document
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import androidx.annotation.StringRes
import kotlinx.coroutines.CancellationException
import java.io.File
import java.io.FileNotFoundException
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Where a file comes from decides whether looking at it could download it. */
internal data class FileDetails(val name: String, val where: String?, val mime: String, val size: Long?, val modified: Long?, val onDevice: Boolean) {
    val directory get() = mime == Document.MIME_TYPE_DIR
}

internal sealed interface FileContent {
    /** [page] and [pages] are set for a PDF. */
    class Picture(val bitmap: Bitmap, val page: Int = 0, val pages: Int = 0) : FileContent
    class Text(val lines: List<String>, val truncated: Boolean) : FileContent
    /** [ratio] is width to height as shown, for a video without a [poster]. */
    class Media(val video: Boolean, val poster: Bitmap?, val duration: Int, val ratio: Float) : FileContent
    /** Folders and types with no viewer show their icon. */
    data object Icon : FileContent
}

/** [pages] is set when only one page of a PDF failed, so the others can still be reached. */
internal class FilePreviewFailure(@StringRes private val id: Int, val retry: Boolean = false, val pages: Int = 0) : IOException() { override val message: String get() = tr(id) }

internal enum class FilePreviewKind {
    ICON, PICTURE, PDF, MEDIA, TEXT;
    companion object {
        fun of(name: String, mime: String): FilePreviewKind {
            val extension = name.substringAfterLast('.', "").lowercase()
            return when {
                mime == Document.MIME_TYPE_DIR -> ICON
                // Android calls TypeScript files MPEG video, and an SVG is a drawing written as text.
                extension in setOf("ts", "mts") || mime == "image/svg+xml" -> TEXT
                mime.startsWith("image/") -> PICTURE
                mime == "application/pdf" || extension == "pdf" -> PDF
                mime.startsWith("audio/") || mime.startsWith("video/") -> MEDIA
                else -> TEXT
            }
        }
    }
}

/** Reads one file at a time for its preview. Every read is bounded, off the main thread and cancelled with its caller. */
internal class FilePreviews(private val context: Context, private val resolver: ContentResolver = context.contentResolver, timeout: Long = 10_000,
                            private val memoryLeft: () -> Long = {
                                ActivityManager.MemoryInfo().also(context.getSystemService(ActivityManager::class.java)::getMemoryInfo).let { it.availMem - it.threshold }
                            },
                            private val canRead: (Uri) -> Boolean = {
                                context.checkUriPermission(it, Process.myPid(), Process.myUid(), android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) == PackageManager.PERMISSION_GRANTED
                            }) {
    companion object {
        const val TEXT_BYTES = 256 * 1024
        const val MAX_SIDE = 1600
        const val LINE = 1000
        private const val MAX_PIXELS = 200_000_000L
        private const val MAX_COPY = 64L * 1024 * 1024
        private val workers = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, ArrayBlockingQueue(4), { task -> Thread(task, "Droidcast-file-preview").apply { isDaemon = true } })

        fun sampleSize(width: Int, height: Int, maxSide: Int = MAX_SIDE): Int {
            var sample = 1
            while (maxOf(width, height) / sample > maxSide) sample *= 2
            return sample
        }
        /** Very long lines are cut into rows, because one endless line would freeze the text layout. */
        fun lines(text: String): List<String> = text.split('\n').flatMap { line -> line.removeSuffix("\r").let { if (it.length <= LINE) listOf(it) else it.chunked(LINE) } }
    }
    private val queries = DocumentProviderQueries(resolver, timeout, workers)

    suspend fun details(command: Command): FileDetails = read(command) { uri, signal ->
        resolver.query(uri, arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED), null, null, null, signal)?.use { row ->
            if (!row.moveToFirst()) return@use null
            fun <T> value(column: String, get: (Int) -> T): T? = row.getColumnIndex(column).takeIf { it >= 0 && !row.isNull(it) }?.let(get)
            val mime = value(Document.COLUMN_MIME_TYPE, row::getString) ?: resolver.getType(uri) ?: "application/octet-stream"
            FileDetails(value(Document.COLUMN_DISPLAY_NAME, row::getString)?.replace(Regex("[\\p{Cntrl}]"), " ")?.take(512) ?: command.title,
                fileFolder(command) ?: filePath(command)?.substringBeforeLast('/'), mime.lowercase(),
                value(Document.COLUMN_SIZE, row::getLong)?.takeIf { it >= 0 }, value(Document.COLUMN_LAST_MODIFIED, row::getLong)?.takeIf { it > 0 },
                uri.authority in FileTextIndex.DEVICE_STORAGE)
        } ?: throw FileNotFoundException()
    }

    suspend fun content(command: Command, details: FileDetails, page: Int = 0): FileContent = read(command) { uri, signal ->
        when (FilePreviewKind.of(details.name, details.mime)) {
            FilePreviewKind.ICON -> FileContent.Icon
            FilePreviewKind.PICTURE -> open(uri, signal).use(::picture)
            FilePreviewKind.PDF -> open(uri, signal).use { pdf(it, page) }
            FilePreviewKind.MEDIA -> open(uri, signal).use(::media)
            FilePreviewKind.TEXT -> text(uri, signal) ?: if (details.mime.startsWith("video/")) open(uri, signal).use(::media) else FileContent.Icon
        }
    }

    private suspend fun <T> read(command: Command, block: (Uri, CancellationSignal) -> T): T = try {
        val uri = Uri.parse(command.payload)
        queries.query { signal ->
            try { block(uri, signal) }
            catch (failure: FilePreviewFailure) { throw failure }
            catch (_: OutOfMemoryError) { throw FilePreviewFailure(R.string.files_this_file_is_too_large_to_preview) }
            catch (failure: Exception) {
                signal.throwIfCanceled()
                // Providers answer a missing file and a missing permission with the same exceptions.
                if (!canRead(uri)) throw FilePreviewFailure(R.string.files_droidcast_can_no_longer_read_this_file)
                if (failure is FileNotFoundException || failure is IllegalArgumentException || failure is SecurityException)
                    throw FilePreviewFailure(if (fileFolder(command) != null) R.string.files_this_file_was_moved_or_deleted_refresh_the else R.string.files_this_file_was_moved_or_deleted, retry = true)
                throw FilePreviewFailure(R.string.files_this_file_could_not_be_read, retry = true)
            }
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (failure: FilePreviewFailure) { throw failure }
    catch (_: Exception) { throw FilePreviewFailure(R.string.files_the_storage_app_did_not_answer, retry = true) }

    /** Nothing can interrupt a read from a pipe that stays empty, so this waits in short steps that a cancelled preview can leave. */
    private fun stream(source: ParcelFileDescriptor, signal: CancellationSignal): InputStream = object : ParcelFileDescriptor.AutoCloseInputStream(source) {
        private val pipe = arrayOf(StructPollfd().apply { fd = source.fileDescriptor; events = OsConstants.POLLIN.toShort() })
        override fun read(buffer: ByteArray, offset: Int, count: Int): Int {
            do signal.throwIfCanceled() while (Os.poll(pipe, 200) == 0)
            return super.read(buffer, offset, count)
        }
    }

    /** Decoders need to move around in the file. A provider that only streams it gets a short-lived private copy. */
    private fun open(uri: Uri, signal: CancellationSignal): ParcelFileDescriptor {
        val source = resolver.openFileDescriptor(uri, "r", signal) ?: throw FileNotFoundException()
        try { Os.lseek(source.fileDescriptor, 0, OsConstants.SEEK_CUR); return source } catch (_: ErrnoException) { }
        val copy = File.createTempFile("preview", null, context.cacheDir)
        try {
            stream(source, signal).use { input -> FileOutputStream(copy).use { output ->
                val buffer = ByteArray(65_536); var total = 0L
                while (true) {
                    val count = input.read(buffer, 0, buffer.size)
                    if (count < 0) break
                    total += count
                    if (total > MAX_COPY) throw FilePreviewFailure(R.string.files_this_file_is_too_large_to_preview)
                    output.write(buffer, 0, count)
                }
            } }
            return ParcelFileDescriptor.open(copy, ParcelFileDescriptor.MODE_READ_ONLY)
        } finally { copy.delete() }
    }

    private fun picture(file: ParcelFileDescriptor): FileContent {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFileDescriptor(file.fileDescriptor, null, options)
        val damaged = R.string.files_this_image_cant_be_shown_it_may_be_damaged
        if (options.outWidth <= 0 || options.outHeight <= 0) throw FilePreviewFailure(damaged)
        val pixels = options.outWidth.toLong() * options.outHeight
        // Interlaced and progressive files can be held whole, at 4 bytes a pixel, however small the result and the file are.
        if (pixels > MAX_PIXELS || pixels * 4 > memoryLeft()) throw FilePreviewFailure(R.string.files_this_image_is_too_large_to_preview)
        val format = options.outMimeType
        options.inSampleSize = sampleSize(options.outWidth, options.outHeight)
        options.inJustDecodeBounds = false
        val bitmap = BitmapFactory.decodeFileDescriptor(file.fileDescriptor, null, options) ?: throw FilePreviewFailure(damaged)
        return FileContent.Picture(upright(bitmap, file, format))
    }
    // The platform reader covers these formats from API 26, so no AndroidX dependency is needed.
    @SuppressLint("ExifInterface")
    private fun upright(bitmap: Bitmap, file: ParcelFileDescriptor, format: String?): Bitmap {
        // These decoders already apply the rotation stored in the file.
        if (format == "image/heif" || format == "image/avif") return bitmap
        val orientation = runCatching { ExifInterface(file.fileDescriptor).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1) }.getOrDefault(1)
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

    private fun pdf(file: ParcelFileDescriptor, page: Int): FileContent {
        val renderer = try { PdfRenderer(file) }
            catch (_: SecurityException) { throw FilePreviewFailure(R.string.files_this_pdf_needs_a_password_open_it_in_a_pdf) }
            catch (_: IOException) { throw FilePreviewFailure(R.string.files_this_pdf_cant_be_shown_it_may_be_damaged) }
        return renderer.use {
            if (it.pageCount == 0) throw FilePreviewFailure(R.string.files_this_pdf_has_no_pages)
            val index = page.coerceIn(0, it.pageCount - 1)
            fun damaged() = FilePreviewFailure(R.string.files_this_page_cant_be_shown_it_may_be_damaged, pages = it.pageCount)
            // Some versions of Android refuse a damaged page, others open it without a size.
            val opened = try { it.openPage(index) } catch (_: IllegalStateException) { throw damaged() }
            opened.use { sheet ->
                if (sheet.width <= 0 || sheet.height <= 0) throw damaged()
                val scale = MAX_SIDE.toFloat() / maxOf(sheet.width, sheet.height)
                val bitmap = Bitmap.createBitmap((sheet.width * scale).toInt().coerceIn(1, MAX_SIDE), (sheet.height * scale).toInt().coerceIn(1, MAX_SIDE), Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(Color.WHITE)
                sheet.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                FileContent.Picture(bitmap, index, it.pageCount)
            }
        }
    }

    private fun text(uri: Uri, signal: CancellationSignal): FileContent? {
        val source = resolver.openFileDescriptor(uri, "r", signal) ?: throw FileNotFoundException()
        val bytes = stream(source, signal).use { FileText.prefix(it, TEXT_BYTES + 1) }
        val truncated = bytes.size > TEXT_BYTES
        return FileText.decode(if (truncated) bytes.copyOf(TEXT_BYTES) else bytes, !truncated)?.let { FileContent.Text(lines(it), truncated) }
    }

    private fun media(file: ParcelFileDescriptor): FileContent {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(file.fileDescriptor)
            fun number(key: Int) = retriever.extractMetadata(key)?.toIntOrNull() ?: 0
            val video = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO) != null
            val width = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val height = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val turned = number(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            // Android 8.0 can only return a frame at full size, which a 4K video would make too large.
            val poster = if (video && Build.VERSION.SDK_INT >= 27 && width > 0 && height > 0) {
                val sample = sampleSize(width, height, 960)
                retriever.getScaledFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, (if (turned) height else width) / sample, (if (turned) width else height) / sample)
            } else null
            val ratio = if (width <= 0 || height <= 0) 16f / 9 else if (turned) height.toFloat() / width else width.toFloat() / height
            return FileContent.Media(video, poster, number(MediaMetadataRetriever.METADATA_KEY_DURATION), ratio)
        } catch (_: RuntimeException) { throw FilePreviewFailure(R.string.files_this_file_cant_be_played_it_may_be_damaged) }
        finally { retriever.release() }
    }
}
