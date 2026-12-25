package dev.tinycast.android

import android.app.Activity
import android.app.Instrumentation
import android.content.*
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.media.ExifInterface
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.view.KeyEvent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.*
import org.junit.Assert.*
import org.junit.runner.RunWith
import java.io.File
import java.io.FileNotFoundException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Previews are read through a provider double; the palette and the index use a real folder granted in Android's picker. */
@SdkSuppress(minSdkVersion = 31)
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class FilePreviewDeviceTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val context get() = instrumentation.targetContext
    private val device get() = UiDevice.getInstance(instrumentation)
    private val directory get() = File(context.filesDir, "folder-search")
    private val root = "DroidcastPreviewFixture"
    private val work get() = File(context.cacheDir, "preview-fixture")
    private var palette: Map<String, Any?>? = null
    private var grants = emptySet<Uri>()
    private var scenario: ActivityScenario<*>? = null
    private lateinit var store: PaletteStore
    private val files get() = store.folderSearch

    @Before fun remember() {
        palette = context.getSharedPreferences("palette", Context.MODE_PRIVATE).all.toMap()
        grants = context.contentResolver.persistedUriPermissions.map { it.uri }.toSet()
        work.mkdirs()
    }
    @After fun restore() {
        repeat(4) { if (device.currentPackageName == "com.google.android.documentsui") device.pressBack() }
        if (::store.isInitialized) compose.runOnUiThread { files.cancelRefresh() }
        scenario?.close()
        context.contentResolver.persistedUriPermissions.filter { it.uri !in grants }.forEach { context.contentResolver.releasePersistableUriPermission(it.uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        directory.deleteRecursively(); work.deleteRecursively(); context.getExternalFilesDir(null)!!.resolve("preview").deleteRecursively()
        palette?.let { restorePalettePreferences(context, it) }
        device.executeShellCommand("rm -rf /sdcard/Download/$root")
    }

    // Fixture files

    private fun jpeg(turned: Boolean = false): ByteArray {
        val bitmap = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).apply { drawColor(Color.BLUE); drawRect(0f, 0f, 200f, 200f, Paint().apply { color = Color.RED }) }
        val file = File(work, "photo.jpg")
        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        if (turned) ExifInterface(file.path).apply { setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString()); saveAttributes() }
        return file.readBytes()
    }
    private fun pdf(pages: Int, width: Int = 300, height: Int = 400): ByteArray {
        val document = PdfDocument()
        for (number in 1..pages) document.startPage(PdfDocument.PageInfo.Builder(width, height, number).create()).also {
            it.canvas.drawText("Page number $number", 40f, 80f, Paint().apply { textSize = 24f })
            document.finishPage(it)
        }
        return java.io.ByteArrayOutputStream().also(document::writeTo).toByteArray().also { document.close() }
    }
    /** Encrypted with a password nobody knows. */
    private fun lockedPdf(): ByteArray {
        val key = "<" + "28BF4E5E4E758A4164004E56FFFA01082E2E00B6D0683E802F0CA9FE6453697A" + ">"
        val out = StringBuilder("%PDF-1.4\n"); val table = StringBuilder("xref\n0 5\n0000000000 65535 f \n")
        for ((index, body) in listOf("<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Count 1 /Kids [3 0 R] >>", "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] >>",
            "<< /Filter /Standard /V 1 /R 2 /O $key /U $key /P -4 >>").withIndex()) {
            table.append("%010d 00000 n \n".format(out.length)); out.append("${index + 1} 0 obj\n$body\nendobj\n")
        }
        val start = out.length
        return out.append(table).append("trailer\n<< /Size 5 /Root 1 0 R /Encrypt 4 0 R /ID [<0123456789ABCDEF0123456789ABCDEF> <0123456789ABCDEF0123456789ABCDEF>] >>\nstartxref\n$start\n%%EOF\n")
            .toString().toByteArray()
    }
    /** A complete black-and-white PNG, tiny as a file however many pixels it has. */
    private fun plainPng(width: Int, height: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val data = java.io.DataOutputStream(out)
        fun chunk(name: String, body: ByteArray) {
            val named = name.toByteArray() + body
            data.writeInt(body.size); data.write(named); data.writeInt(java.util.zip.CRC32().apply { update(named) }.value.toInt())
        }
        data.write(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a))
        chunk("IHDR", ByteBuffer.allocate(13).putInt(width).putInt(height).put(byteArrayOf(1, 0, 0, 0, 0)).array())
        val packed = java.io.ByteArrayOutputStream()
        java.util.zip.DeflaterOutputStream(packed).use { deflater -> ByteArray(1 + (width + 7) / 8).let { row -> repeat(height) { deflater.write(row) } } }
        chunk("IDAT", packed.toByteArray()); chunk("IEND", ByteArray(0))
        return out.toByteArray()
    }
    /** Three pages, of which the second is listed but missing from the file. */
    private fun pdfWithDamagedPage(): ByteArray {
        val page = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 300 400] >>"
        val out = StringBuilder("%PDF-1.4\n"); val table = StringBuilder("xref\n0 1\n0000000000 65535 f \n")
        for ((number, body) in listOf(1 to "<< /Type /Catalog /Pages 2 0 R >>", 2 to "<< /Type /Pages /Count 3 /Kids [3 0 R 9 0 R 4 0 R] >>", 3 to page, 4 to page)) {
            table.append("%d 1\n%010d 00000 n \n".format(number, out.length)); out.append("$number 0 obj\n$body\nendobj\n")
        }
        val start = out.length
        return out.append(table).append("trailer\n<< /Size 5 /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n").toString().toByteArray()
    }
    private fun wav(seconds: Int): ByteArray {
        val rate = 8000; val size = rate * seconds
        return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".toByteArray()).putInt(36 + size).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(rate).putInt(rate).putShort(1).putShort(8).put("data".toByteArray()).putInt(size).put(ByteArray(size) { 128.toByte() }).array()
    }

    /** Plays the storage app: each file has a type, and a way of misbehaving. */
    private inner class Storage : ContentProvider() {
        val files = HashMap<String, Pair<String, () -> ParcelFileDescriptor>>()
        val release = CountDownLatch(1)
        val entered = CountDownLatch(1)
        @Volatile var cancelled = false
        @Volatile var written = 0L
        fun put(name: String, mime: String, bytes: ByteArray) {
            val file = File(work, "served-$name").apply { writeBytes(bytes) }
            files[name] = mime to { ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY) }
        }
        fun stream(name: String, mime: String, bytes: ByteArray, times: Int) {
            files[name] = mime to { ParcelFileDescriptor.createPipe().let { (read, write) ->
                Thread { runCatching { ParcelFileDescriptor.AutoCloseOutputStream(write).use { output -> repeat(times) { output.write(bytes); written += bytes.size } } } }.start()
                read
            } }
        }
        override fun onCreate() = true
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? {
            val name = uri.lastPathSegment!!
            val mime = files[name]?.first ?: throw FileNotFoundException(name)
            return MatrixCursor(arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_MIME_TYPE, Document.COLUMN_SIZE, Document.COLUMN_LAST_MODIFIED)).apply { addRow(arrayOf(name, mime, null, 0)) }
        }
        override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?, signal: CancellationSignal?): Cursor? {
            if (uri.lastPathSegment == "stuck") {
                signal?.setOnCancelListener { cancelled = true }
                entered.countDown()
                release.await(20, TimeUnit.SECONDS)
            }
            return query(uri, projection, selection, args, order)
        }
        override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor = files[uri.lastPathSegment]?.second?.invoke() ?: throw FileNotFoundException()
        override fun openFile(uri: Uri, mode: String, signal: CancellationSignal?) = openFile(uri, mode)
        override fun getType(uri: Uri) = files[uri.lastPathSegment]?.first
        override fun insert(uri: Uri, values: ContentValues?) = null
        override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
    }
    private fun served(name: String) = Command("files:recent", name, "", Kind.FILE, "note", payload = "content://dev.droidcast.fixture/$name")
    private fun Storage.previews(timeout: Long = 10_000, granted: Boolean = true) = FilePreviews(this@FilePreviewDeviceTest.context, ContentResolver.wrap(this), timeout) { granted }
    private fun FilePreviews.load(name: String, page: Int = 0) = runBlocking { served(name).let { content(it, details(it), page) } }
    private fun FilePreviews.problem(name: String) = assertThrows(name, FilePreviewFailure::class.java) { load(name) }

    @Test fun everyKindOfFileIsReadWithinItsLimits() {
        val storage = Storage()
        storage.put("photo.jpg", "image/jpeg", jpeg()); storage.put("turned.jpg", "image/jpeg", jpeg(turned = true))
        storage.put("report.pdf", "application/pdf", pdf(3)); storage.put("tone.wav", "audio/x-wav", wav(4))
        storage.put("huge.log", "text/plain", ByteArray(5_000_000) { if (it % 80 == 79) 10 else 97 }); storage.put("empty.txt", "text/plain", ByteArray(0))
        storage.put("data.bin", "application/octet-stream", byteArrayOf(1, 0, 2)); storage.put("Folder", Document.MIME_TYPE_DIR, ByteArray(0))
        storage.put("code.ts", "video/mp2ts", "const a = 1".toByteArray())
        val previews = storage.previews()
        val photo = previews.load("photo.jpg") as FileContent.Picture
        assertEquals(400 to 200, photo.bitmap.width to photo.bitmap.height)
        val turned = previews.load("turned.jpg") as FileContent.Picture
        assertEquals("The camera's rotation is applied", 200 to 400, turned.bitmap.width to turned.bitmap.height)
        val page = previews.load("report.pdf", 1) as FileContent.Picture
        assertEquals(1 to 3, page.page to page.pages); assertTrue(maxOf(page.bitmap.width, page.bitmap.height) <= FilePreviews.MAX_SIDE)
        assertEquals("A page past the end shows the last one", 2, (previews.load("report.pdf", 99) as FileContent.Picture).page)
        val tone = previews.load("tone.wav") as FileContent.Media
        assertFalse(tone.video); assertEquals(4000, tone.duration)
        val huge = previews.load("huge.log") as FileContent.Text
        assertTrue(huge.truncated); assertEquals(FilePreviews.TEXT_BYTES, huge.lines.sumOf { it.length + 1 } - 1)
        assertEquals(listOf(""), (previews.load("empty.txt") as FileContent.Text).lines)
        assertSame(FileContent.Icon, previews.load("data.bin")); assertSame(FileContent.Icon, previews.load("Folder"))
        assertEquals(listOf("const a = 1"), (previews.load("code.ts") as FileContent.Text).lines)
    }

    @Test fun damagedMissingRevokedAndStuckFilesSayWhatHappened() {
        val storage = Storage()
        storage.put("broken.jpg", "image/jpeg", jpeg().copyOf(12)); storage.put("noise.png", "image/png", ByteArray(4000) { (it * 31).toByte() })
        storage.put("broken.pdf", "application/pdf", "%PDF-1.7 nothing here".toByteArray()); storage.put("broken.wav", "audio/x-wav", ByteArray(50) { 1 })
        val previews = storage.previews()
        assertTrue(previews.problem("broken.jpg").message!!.startsWith("This image can't be shown."))
        assertTrue(previews.problem("noise.png").message!!.startsWith("This image can't be shown."))
        assertEquals("This PDF can't be shown. It may be damaged.", previews.problem("broken.pdf").message)
        assertTrue(previews.problem("broken.wav").message!!.startsWith("This file can't be played."))
        assertEquals("This file was moved or deleted.", previews.problem("gone.txt").message)
        assertEquals("Droidcast can no longer read this file. Choose it or its folder again.", storage.previews(granted = false).problem("gone.txt").message)
        storage.put("stuck", "text/plain", ByteArray(0))
        try {
            assertEquals("The storage app did not answer.", storage.previews(timeout = 400).problem("stuck").message)
            assertTrue(storage.entered.await(1, TimeUnit.SECONDS))
            val deadline = System.currentTimeMillis() + 3000
            while (!storage.cancelled && System.currentTimeMillis() < deadline) Thread.sleep(20)
            assertTrue("The storage app is told to stop", storage.cancelled)
        } finally { storage.release.countDown() }
    }

    @Test fun aPictureThatNeedsMoreMemoryThanIsFreeIsRefused() {
        val storage = Storage().apply { put("photo.jpg", "image/jpeg", jpeg()) }
        fun previews(free: Long) = FilePreviews(context, ContentResolver.wrap(storage), memoryLeft = { free }) { true }
        val needed = 400 * 200 * 4L
        assertEquals("This image is too large to preview.", previews(needed - 1).problem("photo.jpg").message)
        assertTrue(previews(needed).load("photo.jpg") is FileContent.Picture)
    }

    @Test fun imagesOver200MegapixelsAndPdfsWithAPasswordSaySo() {
        val storage = Storage().apply { put("poster.png", "image/png", plainPng(20_000, 10_001)); put("small.png", "image/png", plainPng(200, 100)); put("locked.pdf", "application/pdf", lockedPdf()) }
        val previews = FilePreviews(context, ContentResolver.wrap(storage), memoryLeft = { Long.MAX_VALUE }) { true }
        assertEquals("This image is too large to preview.", previews.problem("poster.png").message)
        assertEquals(200, (previews.load("small.png") as FileContent.Picture).bitmap.width)
        assertEquals("This PDF needs a password. Open it in a PDF app.", previews.problem("locked.pdf").message)
    }

    @Test fun streamedFilesAreCopiedWithinALimitAndLeaveNothingBehind() {
        val storage = Storage()
        storage.stream("streamed.pdf", "application/pdf", pdf(2), 1)
        storage.stream("endless.jpg", "image/jpeg", ByteArray(1 shl 20), 4096)
        storage.stream("endless.txt", "text/plain", ByteArray(65_536) { 97 }, 65_536)
        val previews = storage.previews(timeout = 30_000)
        assertEquals(2, (previews.load("streamed.pdf") as FileContent.Picture).pages)
        assertEquals("This file is too large to preview.", previews.problem("endless.jpg").message)
        assertTrue("Reading stopped near the limit", storage.written < 80L * 1024 * 1024)
        storage.written = 0
        assertTrue((previews.load("endless.txt") as FileContent.Text).truncated)
        assertTrue("Only the start of a text is read", storage.written < 1024 * 1024)
        assertEquals(emptyList<String>(), context.cacheDir.list()!!.filter { it.startsWith("preview") && it.endsWith(".tmp") })
    }

    @Test fun storageAppsThatStopSendingDoNotBlockLaterPreviews() {
        val storage = Storage(); val writers = CopyOnWriteArrayList<ParcelFileDescriptor>()
        for ((name, mime) in listOf("silent.txt" to "text/plain", "silent.jpg" to "image/jpeg"))
            storage.files[name] = mime to { ParcelFileDescriptor.createPipe().let { (read, write) -> writers.add(write); read } }
        storage.put("next.txt", "text/plain", "next".toByteArray())
        try {
            for (name in listOf("silent.txt", "silent.jpg")) assertEquals("The storage app did not answer.", storage.previews(timeout = 500).problem(name).message)
            assertEquals(2, writers.size)
            assertEquals(listOf("next"), (storage.previews(timeout = 3000).load("next.txt") as FileContent.Text).lines)
        } finally { writers.forEach { it.close() } }
    }

    @Test fun aSupersededReadIsCancelledAndNeverAnswers() = runBlocking {
        val storage = Storage()
        storage.put("stuck", "text/plain", "late".toByteArray())
        var answered = false
        val previews = storage.previews()
        val job = launch(Dispatchers.Default) { previews.details(served("stuck")); answered = true }
        assertTrue(storage.entered.await(5, TimeUnit.SECONDS))
        job.cancelAndJoin()
        storage.release.countDown()
        delay(300)
        assertFalse(answered)
        // The other worker is still free for the next selection.
        storage.put("next.txt", "text/plain", "next".toByteArray())
        assertEquals(listOf("next"), (previews.load("next.txt") as FileContent.Text).lines)
    }

    @Test fun aFileStillOpeningDoesNotStartAfterTheUserLeaves() {
        val file = File(work, "tone.wav").apply { writeBytes(wav(20)) }
        val scope = MainScope()
        lateinit var player: FilePlayer
        fun main(block: () -> Unit) = instrumentation.runOnMainSync(block)
        try {
            main { player = FilePlayer(context, Uri.fromFile(file), scope); player.toggle(); player.pause() }
            repeat(20) { Thread.sleep(100); main { assertFalse(player.playing) } }
            main { player.toggle() }
            val deadline = System.currentTimeMillis() + 5000
            var playing = false
            while (!playing && System.currentTimeMillis() < deadline) { Thread.sleep(50); main { playing = player.playing } }
            assertTrue("Play works again afterwards", playing)
        } finally { main { player.release() }; scope.cancel() }
    }

    // The palette with a real folder

    private fun put(path: String, bytes: ByteArray, date: String = "202601021030") {
        val source = context.getExternalFilesDir(null)!!.resolve("preview/file").apply { parentFile!!.mkdirs(); writeBytes(bytes) }
        val target = "/sdcard/Download/$root/$path"
        device.executeShellCommand("mkdir -p ${target.substringBeforeLast('/')}")
        device.executeShellCommand("cp ${source.path} $target")
        device.executeShellCommand("touch -t $date $target")
        assertEquals(bytes.size.toString(), device.executeShellCommand("stat -c %s $target").trim())
    }
    private fun writeFiles() {
        assertFalse("Fixture path must be unused", device.executeShellCommand("ls /sdcard/Download").lineSequence().any { it == root })
        put("Trip/beach.jpg", jpeg()); put("Trip/report.pdf", pdf(3)); put("Trip/chime.wav", wav(3))
        put("Trip/Zürich-notes.txt", "Bring the quartz lantern.\nPlatform 9.".toByteArray()); put("Trip/broken.jpg", ByteArray(60) { 7 })
        put("Trip/.secret.txt", "hidden words".toByteArray()); put("Trip/node_modules/skip.txt", "skipped words".toByteArray())
    }
    private fun choose(expected: Int = 6) {
        scenario?.close()
        scenario = ActivityScenario.launch(SettingsActivity::class.java).also { it.onActivity { activity -> store = activity.store; activity.selectPage("folders") } }
        compose.waitUntil(10_000) { !files.loading }
        lateinit var launcher: androidx.activity.result.ActivityResultLauncher<Uri?>
        scenario!!.onActivity { activity ->
            launcher = (activity as SettingsActivity).activityResultRegistry.register("preview-tree", androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) { files.selected(it) }
            assertTrue(files.beginSelection(null))
            launcher.launch(DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Download/$root"))
        }
        assertTrue(device.wait(Until.hasObject(By.pkg("com.google.android.documentsui").text("Trip")), 10_000))
        device.wait(Until.findObject(By.text("USE THIS FOLDER")), 5000).click()
        device.wait(Until.findObject(By.text("ALLOW")), 3000)?.click()
        settle()
        assertNull(files.error); assertEquals(files.status, expected, files.count)
        compose.runOnUiThread { launcher.unregister() }
    }
    private fun settle() = compose.waitUntil(20_000) { !files.loading && !files.selecting && !files.changing && !files.busy && files.folders.isNotEmpty() }
    private fun openFiles(query: String) {
        scenario?.close()
        scenario = ActivityScenario.launch(MainActivity::class.java).also { it.onActivity { activity -> store = activity.store; activity.store.filter("Files") } }
        compose.waitUntil(10_000) { !files.loading }
        search(query)
    }
    private fun search(query: String) {
        compose.onNodeWithTag("search").performTextReplacement(query)
        compose.waitUntil(8000) { store.query == query && !files.searching }
        compose.waitForIdle()
    }
    private fun titles() = compose.runOnUiThread { store.results().map { it.title } }
    private fun waitFor(tag: String) { compose.waitUntil(10_000) { compose.onAllNodesWithTag(tag, true).fetchSemanticsNodes().isNotEmpty() } }
    private fun info(label: String) = compose.onNodeWithTag("file-info-$label", true)
    private fun key(code: Int, meta: Int = 0) {
        val now = android.os.SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) instrumentation.sendKeySync(KeyEvent(now, now, action, code, 0, meta))
        compose.waitForIdle()
    }
    private fun act(label: String) {
        val file = compose.runOnUiThread { store.results()[store.selected] }
        val action = compose.runOnUiThread { fileActions(store, file).single { it.first == label }.second }
        scenario!!.onActivity { (it as MainActivity).execute(action) }
    }
    /** Lists files of another storage app as recent documents. */
    private fun recent(vararg names: String) {
        val authority = "${instrumentation.context.packageName}.filefixture"
        for (name in names) context.contentResolver.openOutputStream(Uri.parse("content://$authority/$name"))!!.use { it.write("Sent by $name".toByteArray()) }
        scenario!!.onActivity { activity -> for (name in names) (activity as MainActivity).rememberDocument(Uri.parse("content://$authority/$name")) }
        compose.waitUntil(8000) { compose.runOnUiThread { store.files.map { it.title }.containsAll(names.toList()) } }
    }
    /** Keeps the app's own requests from leaving it, and records them. */
    private fun intercepting(vararg actions: String, block: (List<Intent>) -> Unit) {
        val started = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action !in actions) return null
                started.add(intent); return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        instrumentation.addMonitor(monitor)
        try { block(started) } finally { instrumentation.removeMonitor(monitor) }
    }
    private fun leaveAndReturn(change: () -> Unit) {
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.CREATED)
        change()
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
    }
    private fun clip() = context.getSystemService(ClipboardManager::class.java)
    private val wide get() = context.resources.displayMetrics.run { widthPixels / density } >= 700

    @Test fun previewPageShowsTheFileAndWorksFromTheKeyboard() {
        writeFiles(); choose(); openFiles("report")
        assertEquals(listOf("report.pdf"), titles())
        act("Preview"); waitFor("file-preview-picture"); waitFor("file-page")
        compose.onNodeWithTag("file-page").assertTextEquals("Page 1 of 3")
        info("Name").assertTextEquals("report.pdf"); info("Where").assertTextEquals("$root/Trip"); info("Size").assertExists(); info("Modified").assertTextContains("2026", substring = true)
        key(KeyEvent.KEYCODE_PAGE_DOWN)
        compose.waitUntil(5000) { compose.onAllNodesWithText("Page 2 of 3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("file-page-next").performScrollTo().performClick()
        compose.waitUntil(5000) { compose.onAllNodesWithText("Page 3 of 3").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("file-page-next").assertIsNotEnabled()
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.onNodeWithTag("file-preview").run { if (wide) assertExists() else assertDoesNotExist() }
        assertNull(store.dialog); assertEquals("report", store.query)

        // Touching the page after a button had focus must not leave the keyboard without a target.
        act("Preview"); waitFor("file-page")
        compose.onNodeWithTag("inline-back").requestFocus()
        compose.onNodeWithTag("file-preview").performTouchInput { swipeUp() }
        compose.waitForIdle()
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.waitUntil(3000) { store.dialog == null }

        search("chime"); act("Preview"); waitFor("file-media-play")
        compose.onNodeWithTag("file-media-play").assertContentDescriptionEquals("Play")
        compose.onNodeWithTag("file-media-time", true).assertTextEquals("00:00 / 00:03")
        compose.onNodeWithTag("file-media-play").performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onNodeWithTag("file-media-play").fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.ContentDescription] == listOf("Pause") }
        key(KeyEvent.KEYCODE_ESCAPE)

        // A page this narrow would be hundreds of thousands of pixels tall at full width.
        put("Trip/report.pdf", pdf(1, 3, 1600))
        search("report"); act("Preview"); waitFor("file-preview-picture")
        compose.onNodeWithTag("file-preview-picture", true).assertExists()
        key(KeyEvent.KEYCODE_ESCAPE)

        // One damaged page must not hide the pages after it.
        put("Trip/report.pdf", pdfWithDamagedPage())
        act("Preview"); waitFor("file-preview-picture")
        key(KeyEvent.KEYCODE_PAGE_DOWN); waitFor("file-preview-problem")
        compose.onNodeWithTag("file-preview-problem", true).assertTextEquals("This page can't be shown. It may be damaged.")
        compose.onNodeWithTag("file-page").assertTextEquals("Page 2 of 3")
        compose.onNodeWithTag("file-page-next").performScrollTo().performClick()
        waitFor("file-preview-picture"); compose.onNodeWithTag("file-page").assertTextEquals("Page 3 of 3")
        key(KeyEvent.KEYCODE_ESCAPE)

        search("broken"); act("Preview"); waitFor("file-preview-problem")
        compose.onNodeWithTag("file-preview-problem", true).assertTextContains("can't be shown", substring = true)
        info("Name").assertTextEquals("broken.jpg")
        key(KeyEvent.KEYCODE_ESCAPE)
    }

    @Test fun previewPageScrollsWithTheArrowKeysAndOpensWithEnter() {
        writeFiles(); put("Trip/Zürich-notes.txt", (1..400).joinToString("\n") { "Line $it" }.toByteArray())
        choose(); openFiles("zurich")
        act("Preview")
        fun line(number: Int) = compose.onAllNodesWithText("Line $number").fetchSemanticsNodes().isNotEmpty()
        compose.waitUntil(10_000) { line(1) }
        repeat(12) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.waitUntil(5000) { !line(1) }
        repeat(14) { key(KeyEvent.KEYCODE_DPAD_UP) }
        compose.waitUntil(5000) { line(1) }
        intercepting(Intent.ACTION_VIEW) { started ->
            key(KeyEvent.KEYCODE_ENTER)
            compose.waitUntil(8000) { started.isNotEmpty() }
            assertTrue(Uri.decode(started.single().data.toString()).endsWith("Trip/Zürich-notes.txt")); assertEquals("text/plain", started.single().type)
        }
    }

    @Test fun aFileChangedOrDeletedInAnotherAppIsReadAgainOnReturn() {
        writeFiles(); choose(); openFiles("zurich")
        act("Preview")
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Platform 9.").fetchSemanticsNodes().isNotEmpty() }
        leaveAndReturn { put("Trip/Zürich-notes.txt", "Now platform 12, not 9.".toByteArray(), "202601031030") }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Now platform 12, not 9.").fetchSemanticsNodes().isNotEmpty() }
        info("Size").assertTextContains("23", substring = true)
        leaveAndReturn { device.executeShellCommand("rm /sdcard/Download/$root/Trip/Zürich-notes.txt") }
        waitFor("file-preview-problem")
        leaveAndReturn { put("Trip/Zürich-notes.txt", "Back again".toByteArray()) }
        compose.waitUntil(10_000) { compose.onAllNodesWithText("Back again").fetchSemanticsNodes().isNotEmpty() }
    }

    @Test fun soundStopsWhenTheAppIsPausedAndWhenThePreviewCloses() {
        val audio = context.getSystemService(android.media.AudioManager::class.java)
        writeFiles(); put("Trip/chime.wav", wav(60)); choose(); openFiles("chime")
        fun button(label: String) { compose.waitUntil(8000) { compose.onAllNodes(hasTestTag("file-media-play") and hasContentDescription(label)).fetchSemanticsNodes().isNotEmpty() } }
        act("Preview"); waitFor("file-media-play")
        assertFalse("Nothing plays by itself", audio.isMusicActive)
        compose.onNodeWithTag("file-media-play").performScrollTo().performClick()
        button("Pause"); compose.waitUntil(5000) { audio.isMusicActive }
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
        val deadline = System.currentTimeMillis() + 8000
        while (audio.isMusicActive && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertFalse("Paused with the app", audio.isMusicActive)
        scenario!!.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); button("Play")
        compose.onNodeWithTag("file-media-play").performScrollTo().performClick()
        button("Pause"); compose.waitUntil(5000) { audio.isMusicActive }
        key(KeyEvent.KEYCODE_ESCAPE)
        compose.waitUntil(8000) { !audio.isMusicActive }
    }

    @Test fun mainSearchEndsWithAtMostFiveFilesFromThreeCharacters() {
        writeFiles(); for (number in 1..7) put("Trip/lantern-$number.txt", "Light $number".toByteArray())
        choose(13)
        compose.runOnUiThread { files.changeIncludeInLauncher(true) }; settle()
        scenario!!.close()
        scenario = ActivityScenario.launch(MainActivity::class.java).also { it.onActivity { activity -> store = activity.store } }
        compose.waitUntil(10_000) { !files.loading }
        compose.runOnUiThread { store.save("notes", "Lantern repairs", "Wick and oil") }
        fun kinds() = compose.runOnUiThread { store.results().filter { it.id != "web" }.map { it.kind } }
        search("la"); assertFalse(Kind.FILE in kinds())
        search("lantern")
        compose.waitUntil(8000) { Kind.FILE in kinds() }
        assertEquals(List(5) { Kind.FILE }, kinds().takeLast(5)); assertEquals(5, kinds().count { it == Kind.FILE })
        assertEquals("Lantern repairs", titles().first())
    }

    @Test fun filesFromOtherStorageAppsWaitForPermissionToLoad() {
        Assume.assumeTrue("Needs a wide screen", wide)
        openFiles(""); recent("cloud-memo.txt"); search("cloud-memo")
        waitFor("file-preview-waiting")
        compose.onNodeWithText("Sent by cloud-memo.txt").assertDoesNotExist()
        compose.onNodeWithTag("file-preview-waiting-action").performScrollTo().performClick()
        compose.waitUntil(8000) { compose.onAllNodesWithText("Sent by cloud-memo.txt").fetchSemanticsNodes().isNotEmpty() }
        scenario!!.recreate(); scenario!!.onActivity { store = (it as MainActivity).store }
        compose.waitUntil(8000) { compose.onAllNodesWithText("Sent by cloud-memo.txt").fetchSemanticsNodes().isNotEmpty() }
        val file = compose.runOnUiThread { store.results().first { it.title == "cloud-memo.txt" } }
        assertNull("This storage app does not say where the file is", filePath(file))
        assertFalse("Copy path" in compose.runOnUiThread { fileActions(store, file).map { it.first } })
        assertEquals("Below the chosen folder", "Work/2026/plan.txt", filePath(file.copy(id = "files:index:1", title = "plan.txt", keywords = "Work/2026/plan.txt")))
    }

    @Test fun shareGivesReadAccessAndMissingFilesAreReportedHere() {
        writeFiles(); choose(); openFiles("report")
        intercepting(Intent.ACTION_CHOOSER) { started ->
            device.executeShellCommand("rm /sdcard/Download/$root/Trip/report.pdf")
            compose.runOnUiThread { clip().setPrimaryClip(ClipData.newPlainText("before", "before")) }
            for (label in listOf("Share", "Copy file")) {
                compose.runOnUiThread { store.message = null }
                act(label)
                compose.waitUntil(8000) { store.message == "This file was moved or deleted. Refresh the index in Search folders." }
            }
            assertEquals("before", compose.runOnUiThread { clip().primaryClip!!.getItemAt(0).text.toString() })
            assertEquals(emptyList<Intent>(), started)

            search("zurich"); act("Share")
            compose.waitUntil(8000) { started.isNotEmpty() }
            val chooser = started.single(); val send = chooser.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)!!
            val uri = send.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)!!
            assertTrue(uri.toString().endsWith("-notes.txt")); assertEquals(uri, send.clipData!!.getItemAt(0).uri)
            assertEquals(Intent.ACTION_SEND to "text/plain", send.action to send.type)
            assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, send.flags and (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION))
            assertEquals("Droidcast is not offered", listOf(context.packageName), chooser.getParcelableArrayExtra(Intent.EXTRA_EXCLUDE_COMPONENTS)!!.map { (it as ComponentName).packageName })
        }
    }

    @Test fun aSlowShareOrCopyEndsWhenTheUserMovesOn() {
        openFiles(""); recent("slow-memo.txt"); search("slow-memo")
        intercepting(Intent.ACTION_CHOOSER) { started ->
            act("Share")
            compose.runOnUiThread { store.dialog = "note" }
            Thread.sleep(3500)
            assertEquals("Another page is open", emptyList<Intent>(), started); assertEquals("note", store.dialog)
            compose.runOnUiThread { store.dialog = null }
            act("Copy file"); act("Copy name")
            Thread.sleep(3500)
            assertEquals("The later copy stays", "slow-memo.txt", compose.runOnUiThread { clip().primaryClip!!.getItemAt(0).text?.toString() })
            act("Share")
            compose.waitUntil(8000) { started.isNotEmpty() }
        }
    }

    @Test fun wideScreensShowTheSelectedFileBesideTheResults() {
        Assume.assumeTrue("Needs a wide screen", wide)
        writeFiles(); choose(); openFiles("")
        val rows = compose.runOnUiThread { store.results() }
        assertEquals(6, rows.size)
        // Walk the whole list quickly: what stays on screen belongs to the last selection.
        repeat(rows.size - 1) { key(KeyEvent.KEYCODE_DPAD_DOWN) }
        compose.waitUntil(8000) { runCatching { info("Name").assertTextEquals(rows.last().title) }.isSuccess }
        val photo = rows.first { it.title == "beach.jpg" }
        compose.onNodeWithTag("result-${photo.id}").performScrollTo().performClick()
        waitFor("file-preview-picture")
        info("Name").assertTextEquals("beach.jpg")
        assertEquals("A tap on another row selects it", photo.id, compose.runOnUiThread { store.results()[store.selected].id })

        device.executeShellCommand("rm /sdcard/Download/$root/Trip/report.pdf")
        compose.onNodeWithTag("result-${rows.first { it.title == "report.pdf" }.id}").performScrollTo().performClick()
        waitFor("file-preview-problem")
        compose.onNodeWithTag("file-preview-problem", true).assertTextEquals("This file was moved or deleted. Refresh the index in Search folders.")
        put("Trip/report.pdf", pdf(1))
        compose.onNodeWithTag("file-preview-problem-action").performClick()
        waitFor("file-preview-picture")

        context.contentResolver.releasePersistableUriPermission(Uri.parse(files.folders.single().uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        compose.runOnUiThread { files.revalidate() }
        compose.waitUntil(5000) { files.count == 0 }
        compose.waitForIdle()
        assertEquals(emptyList<String>(), titles())
        compose.onNodeWithTag("file-preview").assertDoesNotExist()
    }

    @Test fun actionsCopyShareAndOpenTheFolderWithReadAccessOnly() {
        writeFiles(); choose(); openFiles("zurich")
        assertEquals("Accents are optional", listOf("Zürich-notes.txt"), titles())
        val started = CopyOnWriteArrayList<Intent>()
        val monitor = object : Instrumentation.ActivityMonitor() {
            override fun onStartActivity(intent: Intent): Instrumentation.ActivityResult? {
                if (intent.action !in setOf(Intent.ACTION_OPEN_DOCUMENT, Intent.ACTION_CHOOSER)) return null
                started.add(intent); return Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null)
            }
        }
        val file = compose.runOnUiThread { store.results().single() }
        assertEquals(listOf("Preview", "Open containing folder", "Share", "Copy file", "Copy name", "Copy path"), compose.runOnUiThread { fileActions(store, file).map { it.first } })
        assertTrue(context.contentResolver.persistedUriPermissions.filter { it.uri !in grants }.none { it.isWritePermission })
        act("Copy name"); assertEquals("Zürich-notes.txt", compose.runOnUiThread { clip().primaryClip!!.getItemAt(0).text.toString() })
        act("Copy path"); assertEquals("/storage/emulated/0/Download/$root/Trip/Zürich-notes.txt", compose.runOnUiThread { clip().primaryClip!!.getItemAt(0).text.toString() })
        instrumentation.addMonitor(monitor)
        try {
            act("Open containing folder")
            compose.waitUntil(8000) { started.isNotEmpty() }
            assertTrue(started.single().getParcelableExtra<Uri>(DocumentsContract.EXTRA_INITIAL_URI)!!.toString().endsWith("%2FTrip"))
        } finally { instrumentation.removeMonitor(monitor) }
        compose.waitUntil(5000) { compose.runOnUiThread { files.count == 6 } }
        act("Copy file")
        compose.waitUntil(8000) { store.message == "File copied to clipboard" }
        assertEquals(listOf("text/plain"), compose.runOnUiThread { clip().primaryClipDescription!!.filterMimeTypes("*/*").toList() })
        // Another app, with its own UID, pastes the file.
        val receiver = instrumentation.context.packageName
        device.executeShellCommand("run-as $receiver rm -f files/pasted-file.txt")
        device.executeShellCommand("am start -W -n $receiver/dev.tinycast.android.FilePasteActivity")
        var pasted = ""
        compose.waitUntil(10_000) { pasted = device.executeShellCommand("run-as $receiver cat files/pasted-file.txt"); pasted.startsWith("read") || pasted.startsWith("failed") }
        assertEquals("read Bring the quartz lantern.\nPlatform 9.", pasted)
        device.pressBack()
    }

    @Test fun textIsSearchedOnlyWhileTheOptionIsOn() {
        writeFiles(); choose()
        val database = File(directory, "text.db")
        assertFalse(files.searchText); assertFalse(database.exists())
        openFiles("quartz lantern"); assertEquals(emptyList<String>(), titles())
        compose.runOnUiThread { files.changeSearchText(true) }; settle()
        compose.waitUntil(20_000) { "Text from" in files.status }
        search("QUARTZ lantern"); assertEquals(listOf("Zürich-notes.txt"), titles())
        assertEquals("Found in text", compose.runOnUiThread { fileSection(store.results().single(), store) })
        search("skipped words"); assertEquals("Ignored folders are not read", emptyList<String>(), titles())
        search("hidden words"); assertEquals("Hidden files are not read", emptyList<String>(), titles())
        search("100%_"); assertEquals("Symbols are plain text", emptyList<String>(), titles())
        assertFalse("The name index holds no contents", "quartz" in File(directory, "index.json").readText())
        compose.runOnUiThread { files.changeSearchText(false) }; settle()
        assertFalse("Turning it off deletes the copy", database.exists())
        search("quartz lantern"); assertEquals(emptyList<String>(), titles())
        compose.runOnUiThread { files.changeSearchText(true) }; settle()
        compose.waitUntil(20_000) { "Text from" in files.status }
        assertTrue(database.exists())

        // A copy that cannot be read says so instead of finding nothing, and Refresh makes a new one.
        database.writeBytes(ByteArray(8192) { 7 })
        repeat(2) { round ->
            search("quartz lantern $round"); search("quartz lantern")
            assertEquals(emptyList<String>(), titles())
            compose.onNodeWithTag("file-search-status", true).assertTextEquals("Text inside files could not be searched")
        }
        compose.runOnUiThread { files.refresh() }; settle()
        compose.waitUntil(20_000) { "Text from" in files.status && titles() == listOf("Zürich-notes.txt") }
        compose.onNodeWithTag("file-search-status", true).assertTextEquals(files.countLabel)

        fun copied() = database.exists() && "quartz" in database.readBytes().toString(Charsets.ISO_8859_1)
        assertTrue(copied())
        compose.runOnUiThread { files.changeEnabled(false) }
        compose.waitUntil(10_000) { !files.enabled && !files.changing }
        assertFalse("Turning folder search off deletes the copy", database.exists())
        compose.runOnUiThread { files.changeEnabled(true) }; settle()
        compose.waitUntil(20_000) { "Text from" in files.status && copied() }
        val folder = files.folders.single()
        context.contentResolver.releasePersistableUriPermission(Uri.parse(folder.uri), Intent.FLAG_GRANT_READ_URI_PERMISSION)
        compose.runOnUiThread { files.revalidate() }
        compose.waitUntil(10_000) { files.count == 0 && !copied() }

        choose(); compose.waitUntil(20_000) { "Text from" in files.status && copied() }
        compose.runOnUiThread { files.remove(files.folders.single()) }
        compose.waitUntil(10_000) { files.folders.isEmpty() && !files.changing && !files.busy }
        assertFalse("Removing the folder deletes the copy", database.exists() && "quartz" in database.readBytes().toString(Charsets.ISO_8859_1))
    }

    @Test fun aTypedIgnoreRuleSurvivesRotation() {
        val settings = ActivityScenario.launch<SettingsActivity>(Intent(context, SettingsActivity::class.java).putExtra("page", "folders")).also { scenario = it }
        waitFor("folder-ignore")
        compose.onNodeWithTag("folder-ignore").performScrollTo().performClick()
        compose.onNodeWithTag("folder-ignore-field").performScrollTo().performTextReplacement("Old backups")
        compose.waitForIdle(); settings.recreate(); waitFor("folder-ignore")
        compose.onNodeWithTag("folder-ignore-field").assertTextContains("Old backups")
            .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.TextSelectionRange, androidx.compose.ui.text.TextRange(11)))
    }

    @Test fun ignoreRulesRebuildTheIndexAndOldIndexesAreReplaced() {
        writeFiles(); choose(); openFiles("skip")
        assertEquals(emptyList<String>(), titles())
        compose.runOnUiThread { files.changeRules(files.rules.remove("node_modules")) }
        compose.waitUntil(20_000) { !files.busy && files.count == 8 }
        search("skip"); assertEquals(listOf("skip.txt"), titles())
        compose.runOnUiThread { files.changeRules(files.rules.copy(includeHidden = true)) }
        compose.waitUntil(20_000) { !files.busy && files.count == 9 }
        compose.runOnUiThread { files.changeRules(files.rules.add("*.jpg").restoreDefaults().copy(includeHidden = false)) }
        compose.waitUntil(20_000) { !files.busy && files.count == 6 }

        scenario!!.close(); scenario = null
        val index = File(directory, "index.json")
        val old = JSONObject(index.readText()).put("version", 1).also { it.remove("rules") }
        index.writeText(old.toString())
        openFiles("beach")
        compose.waitUntil(20_000) { !files.busy && files.count == 6 }
        assertNull(files.error); assertEquals(2, JSONObject(index.readText()).getInt("version"))
        search("beach"); assertEquals(listOf("beach.jpg"), titles())
    }
}
