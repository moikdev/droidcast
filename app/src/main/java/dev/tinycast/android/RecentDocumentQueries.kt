package dev.tinycast.android

import android.content.ContentResolver
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.OpenableColumns
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructPollfd
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.FileDescriptor
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

internal interface RecentDocumentReader {
    suspend fun displayName(uri: Uri): String?
    suspend fun mimeType(uri: Uri): String?
}

internal class DocumentProviderTimeout : IOException("Storage provider timed out")

/** Shared bounds also apply when an Activity is replaced while a provider is stuck. */
private object RecentDocumentWorkers {
    val queries = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(4),
        { task -> Thread(task, "Droidcast-document-provider").apply { isDaemon = true } })
    val cancellations = ThreadPoolExecutor(2, 2, 10, TimeUnit.SECONDS, ArrayBlockingQueue<Runnable>(8),
        { task -> Thread(task, "Droidcast-document-cancel").apply { isDaemon = true } })
    val readers = ThreadPoolExecutor(0, 3, 10, TimeUnit.SECONDS, SynchronousQueue<Runnable>(),
        { task -> Thread(task, "Droidcast-document-reader").apply { isDaemon = true } })
}

/**
 * Opens [uri] and gives it to [read] on a thread of its own. Cancelling returns at once, even while the
 * provider doesn't answer. A thread that can't be stopped is left behind, and only three can exist.
 */
internal suspend fun <T> readDocument(resolver: ContentResolver, uri: Uri, read: (InputStream) -> T): T = suspendCancellableCoroutine { continuation ->
    val signal = CancellationSignal()
    val task = FutureTask<Unit> {
        val result = runCatching {
            val document = resolver.openAssetFileDescriptor(uri, "r", signal) ?: throw IOException(tr(R.string.commands_cannot_read_this_document))
            document.use { InterruptibleInput(it.fileDescriptor, it.createInputStream()).use(read) }
        }
        if (continuation.isActive) continuation.resumeWith(result)
    }
    continuation.invokeOnCancellation {
        task.cancel(true)
        runCatching { RecentDocumentWorkers.cancellations.execute { runCatching { signal.cancel() } } }
    }
    try { RecentDocumentWorkers.readers.execute(task) }
    catch (failure: java.util.concurrent.RejectedExecutionException) {
        if (continuation.isActive) continuation.resumeWith(Result.failure(IOException(tr(R.string.files_the_storage_provider_is_busy_try_again), failure)))
    }
}

/** Interrupting a thread doesn't end its read from a pipe, so this waits for data in short steps first. */
internal class InterruptibleInput(private val descriptor: FileDescriptor, source: InputStream) : FilterInputStream(source) {
    override fun read(): Int { awaitData(); return super.read() }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int { awaitData(); return super.read(buffer, offset, length) }

    private fun awaitData() {
        val waiting = arrayOf(StructPollfd().also { it.fd = descriptor; it.events = OsConstants.POLLIN.toShort() })
        while (true) {
            if (Thread.interrupted()) throw InterruptedException()
            try { if (Os.poll(waiting, 100) != 0) return }
            catch (failure: ErrnoException) { if (failure.errno != OsConstants.EINTR) throw IOException(failure) }
        }
    }
}

/** getType has no provider cancellation API; abandoned calls still occupy bounded workers. */
internal class DocumentProviderQueries(private val resolver: ContentResolver, private val timeoutMillis: Long = 3_000,
                                       private val workers: ThreadPoolExecutor = RecentDocumentWorkers.queries) : RecentDocumentReader {
    private data class Value<T>(val value: T)
    internal suspend fun <T> query(operation: (CancellationSignal) -> T): T {
        val result = withTimeoutOrNull(timeoutMillis) {
            suspendCancellableCoroutine<Value<T>> { continuation ->
                val signal = CancellationSignal()
                val task = FutureTask<Unit> {
                    try {
                        signal.throwIfCanceled()
                        val value = operation(signal)
                        if (continuation.isActive) continuation.resumeWith(Result.success(Value(value)))
                    } catch (failure: Exception) {
                        if (continuation.isActive) continuation.resumeWith(Result.failure(failure))
                    }
                }
                continuation.invokeOnCancellation {
                    task.cancel(true); workers.remove(task)
                    // A provider cancellation listener may block. Keep it off the caller/main thread.
                    runCatching { RecentDocumentWorkers.cancellations.execute { runCatching { signal.cancel() } } }
                }
                try { workers.execute(task) }
                catch (failure: java.util.concurrent.RejectedExecutionException) {
                    if (continuation.isActive) continuation.resumeWith(Result.failure(IOException(tr(R.string.files_the_storage_provider_is_busy_try_again), failure)))
                }
            }
        } ?: throw DocumentProviderTimeout()
        return result.value
    }
    override suspend fun displayName(uri: Uri): String? = query { signal ->
        resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null, signal)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0)?.replace(Regex("[\\p{Cntrl}]"), " ")?.take(512)?.takeIf { it.isNotBlank() } else null
        }
    }
    suspend fun indexedMimeType(uri: Uri): String = query { signal ->
        val columns = arrayOf(Document.COLUMN_DOCUMENT_ID, Document.COLUMN_MIME_TYPE)
        resolver.query(uri, columns, null, null, null, signal)?.use { cursor ->
            if (cursor.moveToFirst() && cursor.getString(cursor.getColumnIndexOrThrow(columns[0])) == DocumentsContract.getDocumentId(uri))
                cursor.getString(cursor.getColumnIndexOrThrow(columns[1]))?.takeIf { it.isNotBlank() }
            else null
        } ?: throw IOException("Indexed document metadata unavailable")
    }
    override suspend fun mimeType(uri: Uri): String? = query { resolver.getType(uri) }
}
