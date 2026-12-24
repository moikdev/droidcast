package dev.tinycast.android

import android.content.Context
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream

/** PDF files in chat. They are sent as they are, only by a provider whose format for them is documented. */
internal object AiDocuments {
    /** Upstream's budget for everything attached to one message. Providers allow more, but a phone has to hold it in memory. */
    const val MAX_BYTES = 10 * 1024 * 1024
    /** What Anthropic takes in one request for models with a smaller context. OpenAI names no limit. */
    const val MAX_PAGES = 100
    const val TYPE = "application/pdf"

    /** The name decides first, as for the other kinds. */
    fun isPdf(name: String, type: String?) = name.endsWith(".pdf", true) || AiFiles.isImage(name, null) == null && type == TYPE

    /** Why this model can't be sent a PDF, or null. An OpenAI-format server that never implemented the part may bill the upload before refusing it. */
    fun problem(provider: AiProvider, model: AiModel, started: Boolean = false): String? = when (provider) {
        AiProvider.OPENAI, AiProvider.ANTHROPIC -> if (model.documents == false) refused(model, started) else null
        AiProvider.OPENROUTER -> when (model.documents) {
            true -> null
            false -> refused(model, started)
            null -> "Droidcast doesn't know whether ${model.id} accepts PDF files. Choose it again from the provider's list" + if (started) ", then start a new chat." else "."
        }
        AiProvider.GEMINI, AiProvider.CUSTOM -> "Droidcast can send PDF files only to OpenAI, Anthropic and OpenRouter. Attach the text or pictures of the pages instead."
    }

    /** A chat that has [started] keeps its model. */
    private fun refused(model: AiModel, started: Boolean) = if (started) "${model.id} doesn't accept PDF files, and this chat keeps its model. Start a new chat with another one."
        else "${model.id} doesn't accept PDF files. Choose another model in AI settings or a preset."

    /** Refuses a PDF that would take the message over a limit, counting the ones already attached. */
    fun admit(file: AiFile, attached: List<AiFile>) {
        val all = attached.filter { it.pdf != null } + file
        if (all.sumOf { it.pdf!!.size.toLong() } > MAX_BYTES) throw AiFailure("${file.name} wasn't added. The PDF files in one message can be up to ${MAX_BYTES / 1024 / 1024} MB together.")
        if (all.sumOf { it.pages } > MAX_PAGES) throw AiFailure("${file.name} has ${file.pages} pages and wasn't added. The PDF files in one message can have up to $MAX_PAGES pages together.")
    }

    /** Runs off the main thread. */
    fun read(context: Context, name: String, bytes: ByteArray): AiFile {
        if (bytes.size > MAX_BYTES) throw AiFailure("$name is too large. A PDF can be up to ${MAX_BYTES / 1024 / 1024} MB.")
        val pages = if (!readerWorks(context)) {
            if (!String(bytes, 0, minOf(bytes.size, 1024), Charsets.ISO_8859_1).contains("%PDF-")) throw AiFailure("$name isn't a PDF that this device can read.")
            0 // The provider still checks its own limit.
        } else try { pages(context, bytes).also { if (it == 0) throw AiFailure("$name has no pages.") } }
            catch (failure: AiFailure) { throw failure }
            catch (_: SecurityException) { throw AiFailure("$name needs a password. Attach a copy without one.") }
            catch (_: Exception) { throw AiFailure("$name isn't a PDF that this device can read.") }
        // OpenAI tells the kind of file from its name.
        return AiFile(if (name.endsWith(".pdf", true)) name else "$name.pdf", pdf = bytes, pages = pages)
    }

    /** On Android 8, one file that can't be opened makes the reader refuse every file after it, until the app restarts. A page made here shows whether that has happened. */
    fun readerWorks(context: Context): Boolean {
        val page = ByteArrayOutputStream()
        PdfDocument().apply { finishPage(startPage(PdfDocument.PageInfo.Builder(10, 10, 1).create())); writeTo(page); close() }
        return runCatching { pages(context, page.toByteArray()) }.isSuccess
    }

    /** Android's reader needs a real file, so this one is unlinked before anything is written: no copy can be left behind. */
    private fun pages(context: Context, bytes: ByteArray): Int {
        val file = File.createTempFile("pages", null, context.cacheDir)
        val descriptor = try { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_WRITE) } finally { file.delete() }
        return descriptor.use {
            FileOutputStream(it.fileDescriptor).write(bytes)
            PdfRenderer(it).use(PdfRenderer::getPageCount)
        }
    }
}
