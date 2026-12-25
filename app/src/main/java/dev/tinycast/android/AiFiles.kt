package dev.tinycast.android

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Build
import android.os.Parcelable
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/** One attached file, exactly as it would be sent: [text] for a text file, [jpeg] for an image or [pdf]. No [pages] means they could not be counted. */
internal class AiFile(val name: String, val text: String? = null, val jpeg: ByteArray? = null, val width: Int = 0, val height: Int = 0, val pdf: ByteArray? = null, val pages: Int = 0) {
    val detail get() = if (jpeg != null) "$width × $height · ${size(jpeg.size)}" else if (pdf != null) listOfNotNull("PDF", if (pages == 0) null else trCount(R.plurals.ai_pages, pages), size(pdf.size)).joinToString(" · ") else "${tr(R.string.text)} · ${size(text!!.toByteArray().size)}"
    private fun size(bytes: Int) = if (bytes < 1024) trCount(R.plurals.ai_bytes, bytes) else tr(R.string.ai_kb, (bytes + 1023) / 1024)
}

/** Upstream's limits and text format for attachments. */
internal object AiFiles {
    const val MAX_FILES = 6
    const val MAX_TEXT_BYTES = 32 * 1024
    const val MAX_IMAGE_BYTES = 20 * 1024 * 1024
    const val MAX_EDGE = 1568
    private const val MAX_PIXELS = 100_000_000L
    private const val MAX_NAME = 64
    private val textEndings = ("txt md markdown csv tsv json jsonl yaml yml toml ini xml html css js jsx ts tsx swift m mm h c cc cpp hpp rs go rb py php java kt kts " +
        "sh zsh bash sql log conf plist patch diff").split(' ').toSet()
    private val imageEndings = "png jpg jpeg gif webp heic heif bmp".split(' ').toSet()
    private val textTypes = setOf("application/json", "application/xml")

    /** The name decides first, because pickers give many source files a generic type. Null is a kind of file that can't be sent. */
    fun isImage(name: String, type: String?): Boolean? {
        val ending = name.substringAfterLast('.', "").lowercase()
        return when {
            ending in imageEndings -> true
            ending in textEndings -> false
            type?.startsWith("image/") == true -> true
            type?.startsWith("text/") == true || type in textTypes -> false
            else -> null
        }
    }
    /** One line without hidden characters, which could make a text look like another one. */
    fun plain(value: String) = value.map { if (it.isISOControl() || Character.getType(it) in setOf(Character.FORMAT.toInt(), Character.LINE_SEPARATOR.toInt(), Character.PARAGRAPH_SEPARATOR.toInt())) ' ' else it }
        .joinToString("").trim()
    fun cleanName(value: String?): String {
        val name = plain(value.orEmpty())
        // The ending says what the file is, so a long name loses its middle.
        return if (name.length > MAX_NAME) name.take(MAX_NAME - 13).trimEnd() + "…" + name.takeLast(12) else name.ifEmpty { "file" }
    }
    fun decodeText(name: String, bytes: ByteArray): String {
        if (bytes.size > MAX_TEXT_BYTES) throw AiFailure(R.string.ai_is_too_large_a_text_file_can_be_up_to_kb, name, MAX_TEXT_BYTES / 1024)
        val text = try { Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString().removePrefix("\uFEFF") }
            catch (_: java.nio.charset.CharacterCodingException) { null }
        if (text == null || '\u0000' in text) throw AiFailure(R.string.ai_isnt_plain_text_that_droidcast_can_read, name)
        if (text.isBlank()) throw AiFailure(R.string.ai_is_empty, name)
        return text
    }
    /** Text files travel inside the message. Each fence is longer than any in the file, so the file can't end it early. */
    fun inline(files: List<AiFile>): String = files.filter { it.text != null }.joinToString("") {
        val fence = "`".repeat(maxOf(3, (Regex("`+").findAll(it.text!!).maxOfOrNull { run -> run.value.length } ?: 0) + 1))
        "\n\nAttached file: ${it.name}\n$fence\n${it.text.trimEnd('\n')}\n$fence"
    }

    /** Runs off the main thread. Reads one byte past the limit at most, whatever size the source claims. */
    suspend fun read(context: Context, uri: Uri): AiFile {
        // Another app must not be able to name one of Droidcast's own files. Android ignores a user number before the authority, as in "0@".
        if (uri.scheme != "content" || context.packageManager.resolveContentProvider(uri.authority.orEmpty().substringAfterLast('@'), 0)?.packageName == context.packageName) throw AiFailure(R.string.ai_this_file_cant_be_attached)
        val documents = DocumentProviderQueries(context.contentResolver)
        val type = runCatching { documents.mimeType(uri) }.getOrNull()
        val name = cleanName(runCatching { documents.displayName(uri) }.getOrNull())
        val pdf = AiDocuments.isPdf(name, type)
        val image = !pdf && isImage(name, type) ?: throw AiFailure(R.string.ai_cant_be_attached_choose_an_image_a_pdf_or_a, name)
        val limit = if (pdf) AiDocuments.MAX_BYTES else if (image) MAX_IMAGE_BYTES else MAX_TEXT_BYTES
        val bytes = try { readDocument(context.contentResolver, uri) { read(it, limit + 1) } } catch (left: kotlinx.coroutines.CancellationException) { throw left } catch (_: Exception) { null }
            ?: throw AiFailure(R.string.ai_couldnt_be_read_choose_it_again, name)
        if (pdf) return AiDocuments.read(context, name, bytes)
        if (!image) return AiFile(name, text = decodeText(name, bytes))
        if (bytes.size > limit) throw AiFailure(R.string.ai_is_too_large_an_image_can_be_up_to_mb, name, MAX_IMAGE_BYTES / 1024 / 1024)
        val bitmap = try { decode(bytes) } catch (_: Exception) { null } catch (_: OutOfMemoryError) { null } ?: throw AiFailure(R.string.ai_isnt_an_image_that_this_device_can_read, name)
        // Encoding again leaves out the location and other details stored in a photo.
        return AiFile(name, jpeg = ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray(), width = bitmap.width, height = bitmap.height)
    }
    private fun read(input: InputStream, limit: Int): ByteArray {
        val result = ByteArrayOutputStream(); val buffer = ByteArray(16 * 1024)
        while (result.size() < limit) {
            val count = input.read(buffer, 0, minOf(buffer.size, limit - result.size()))
            if (count < 0) break
            result.write(buffer, 0, count)
        }
        return result.toByteArray()
    }

    private fun scale(width: Int, height: Int) = minOf(1f, MAX_EDGE.toFloat() / maxOf(width, height))
    private fun decode(bytes: ByteArray): Bitmap? {
        val upright = if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            val (width, height) = info.size.run { width to height }
            require(width.toLong() * height <= MAX_PIXELS)
            val scale = scale(width, height)
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize((width * scale).toInt().coerceAtLeast(1), (height * scale).toInt().coerceAtLeast(1))
        } else decodeBeforeP(bytes) ?: return null
        // JPEG has no transparency, and clear pixels would turn black.
        return Bitmap.createBitmap(upright.width, upright.height, Bitmap.Config.ARGB_8888).also { Canvas(it).apply { drawColor(Color.WHITE); drawBitmap(upright, 0f, 0f, null) } }
    }
    private fun decodeBeforeP(bytes: ByteArray): Bitmap? {
        val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
        if (options.outWidth <= 0 || options.outHeight <= 0 || options.outWidth.toLong() * options.outHeight > MAX_PIXELS) return null
        options.inJustDecodeBounds = false
        options.inSampleSize = generateSequence(1) { it * 2 }.first { maxOf(options.outWidth, options.outHeight) / (it * 2) < MAX_EDGE }
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options) ?: return null
        val turn = when (ExifInterface(ByteArrayInputStream(bytes)).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f; ExifInterface.ORIENTATION_ROTATE_180 -> 180f; ExifInterface.ORIENTATION_ROTATE_270 -> 270f; else -> 0f
        }
        val scale = scale(bitmap.width, bitmap.height)
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postScale(scale, scale); postRotate(turn) }, true)
    }

    /** Listed in the share sheet as "Ask AI", and only while a provider is set up. */
    const val SHARE_ALIAS = "dev.tinycast.android.AiShareActivity"
    fun isShare(intent: Intent) = intent.component?.className == SHARE_ALIAS
}

/** Puts what another app shared in the chat's message box. Only Send sends it. */
internal fun PaletteStore.receiveAiShare(intent: Intent) {
    if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return
    @Suppress("DEPRECATION") val shared = try {
        val stream = intent.extras?.get(Intent.EXTRA_STREAM)
        (if (stream is List<*>) stream else listOf(stream)).filterIsInstance<Parcelable>().filterIsInstance<Uri>() to intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
    } catch (_: RuntimeException) { emptyList<Uri>() to null }
    val (files, text) = shared
    // One character over the limit is enough for Send to refuse it with an explanation, so nothing is cut unseen.
    if (!text.isNullOrBlank()) ai.draft = listOf(ai.draft, text.take(Ai.MAX_MESSAGE + 1)).filter(String::isNotBlank).joinToString("\n\n")
    dialog = "ai-chat"; focusEpoch++
    if (files.isNotEmpty()) ai.attach(files)
    else if (text.isNullOrBlank()) ai.problem = KeptText(R.string.ai_nothing_was_shared_that_droidcast_can_use)
}

@Composable
internal fun AiAttachButton(ai: Ai) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) ai.attach(it) }
    IconButton(onClick = { runCatching { picker.launch(arrayOf("image/*", AiDocuments.TYPE, "text/*", "application/json", "application/xml", "application/octet-stream")) }.onFailure { ai.problem = KeptText(R.string.ai_this_device_has_no_file_picker) } },
        enabled = !ai.attaching, modifier = Modifier.paletteFocusBookmark().padding(vertical = 4.dp).size(48.dp).semantics { contentDescription = tr(R.string.ai_attach_files) }.testTag("ai-attach")) {
        Glyph("attach", if (ai.attaching) PaletteTheme.tertiary else PaletteTheme.ink, 22)
    }
}

/** What Send would add to the message. */
@Composable
internal fun AiFileStrip(ai: Ai, host: String) {
    if (ai.attaching) AiNote(tr(R.string.ai_reading_files), false, "ai-files-reading")
    if (ai.files.isEmpty()) return
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).testTag("ai-files"), Arrangement.spacedBy(8.dp)) {
        ai.files.forEach { file -> key(file) {
            Surface(color = PaletteTheme.control, border = BorderStroke(1.dp, PaletteTheme.separator), shape = RoundedCornerShape(10.dp)) {
                Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    val preview = remember(file) { file.jpeg?.let { BitmapFactory.decodeByteArray(it, 0, it.size, BitmapFactory.Options().apply { inSampleSize = 4 })?.asImageBitmap() } }
                    if (preview != null) Image(preview, null, Modifier.size(44.dp).clip(RoundedCornerShape(6.dp)), contentScale = ContentScale.Crop) else Glyph("note", PaletteTheme.secondary, 24)
                    Column(Modifier.padding(start = 10.dp, top = 6.dp, bottom = 6.dp).widthIn(max = 200.dp)) {
                        Text(file.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(file.detail, fontSize = 12.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = PaletteTheme.secondary)
                    }
                    IconButton(onClick = { ai.files.remove(file) }, modifier = Modifier.size(48.dp).semantics { contentDescription = tr(R.string.ai_remove, file.name) }.testTag("ai-file-remove")) { Glyph("close", PaletteTheme.secondary, 18) }
                }
            }
        } }
    }
    Text(tr(R.string.ai_sent_to_with_this_message_only, host), fontSize = 12.sp, lineHeight = 17.sp, color = PaletteTheme.secondary, modifier = Modifier.padding(top = 4.dp, bottom = 6.dp).testTag("ai-files-note"))
}
