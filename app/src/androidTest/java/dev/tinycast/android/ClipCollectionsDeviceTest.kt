package dev.tinycast.android

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class ClipCollectionsDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app: Context get() = instrumentation.targetContext
    private val owned = "Clip test"
    private val store get() = compose.activity.store
    private val images get() = store.clipImages
    private val directory get() = File(app.filesDir, "clip-images")
    private val clipboard get() = compose.activity.getSystemService(ClipboardManager::class.java)
    private lateinit var initialIntent: Intent

    @Before fun start() { initialIntent = Intent(compose.activity.intent); clean() }
    @After fun stop() { clean(); compose.runOnUiThread { compose.activity.intent = initialIntent } }
    private fun clean() {
        compose.runOnUiThread {
            store.reset()
            images.items.forEach { store.delete(it.id) }
            store.clips.filter { it.title.startsWith(owned) }.forEach { store.delete(it.id) }
        }
        waitForFiles(0)
    }
    private fun waitForFiles(count: Int) = compose.waitUntil("$count image files", 10_000) { directory.list().orEmpty().size == count }
    private fun fixture(name: String) = Uri.parse("content://${instrumentation.context.packageName}.clipfixture/$name")
    private fun asset(name: String) = instrumentation.context.assets.open("clips/$name").use { it.readBytes() }
    private fun share(uri: Uri?) {
        compose.activityRule.scenario.onActivity {
            it.onNewIntent(Intent(it, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("image/png").putExtra(Intent.EXTRA_STREAM, uri))
        }
        compose.waitForIdle()
    }
    private fun waitForTag(tag: String) = compose.waitUntil(tag, 15_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun saveShared(name: String, title: String): ClipImage {
        share(fixture(name)); waitForTag("clip-image-details")
        compose.onNodeWithTag("clip-image-name").performTextReplacement(title)
        compose.onNodeWithTag("clip-image-save").performClick(); compose.waitForIdle()
        return images.items.first()
    }
    private fun actions(id: String) { compose.runOnUiThread { store.actionCommand = store.command(id); store.dialog = "actions" }; compose.waitForIdle() }
    private fun action(label: String) {
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-$label"))
        compose.onNodeWithTag("action-$label").performClick(); compose.waitForIdle()
    }
    private fun chooseType(type: ClipType) {
        compose.onNodeWithTag("clip-type").performClick(); compose.onNodeWithTag("clip-type-${type.name}").performClick(); compose.waitForIdle()
    }

    @Test fun aSharedImageIsReviewedSavedUnchangedAndFoundAgain() {
        share(fixture("landscape.png")); waitForTag("clip-image-details")
        assertTrue("Nothing is kept before Save", images.items.isEmpty())
        compose.onNodeWithTag("clip-image-name").assertTextContains("landscape.png")
        compose.onNodeWithTag("clip-image-details").assertTextContains("1200 × 800 · PNG", substring = true)
        val editing = store.clipImage
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertSame("Rotation keeps the image being saved", editing, store.clipImage)
        compose.onNodeWithTag("clip-image-name").performTextReplacement(" ")
        compose.onNodeWithTag("clip-image-save").performClick()
        compose.onNodeWithTag("clip-image-error").assertTextEquals("Give it a name first")
        assertTrue("The error has its own line above the buttons", compose.onNodeWithTag("clip-image-error").fetchSemanticsNode().boundsInRoot.bottom <=
            compose.onNodeWithTag("clip-image-save").fetchSemanticsNode().boundsInRoot.top)
        compose.onNodeWithTag("clip-image-name").performTextReplacement("$owned view")
        compose.onNodeWithTag("clip-image-save").performClick(); compose.waitForIdle()

        val saved = images.items.single()
        assertNull(store.dialog); assertNull(store.clipImage)
        assertArrayEquals(asset("landscape.png"), images.file(saved).readBytes())
        assertEquals("A new process reads the same list", listOf(saved), ClipImages(app).items)
        compose.activityRule.scenario.recreate(); compose.waitForIdle()
        assertNull("The share is not opened twice", store.clipImage)
        compose.onNodeWithTag("search").performTextReplacement("$owned view"); compose.waitForIdle()
        assertEquals(saved.id, store.results().first().id)
        compose.onNodeWithTag("result-${saved.id}").assertIsDisplayed()
    }

    @Test fun cameraOrientationIsAppliedToSizeAndPixels() {
        val saved = saveShared("rotated.jpg", "$owned rotated")
        assertEquals(300 to 400, saved.width to saved.height)
        val picture = runBlocking { images.picture(saved, 1600)!! }
        assertEquals(300 to 400, picture.width to picture.height)
        // The stored top-left is red; turned a quarter clockwise it belongs at the top right.
        fun red(x: Int, y: Int) = picture.getPixel(x, y).let { android.graphics.Color.red(it) > 200 && android.graphics.Color.blue(it) < 60 }
        assertTrue(red(250, 50)); assertFalse(red(50, 50)); assertFalse(red(250, 350))
    }

    @Test fun webpAndGifKeepTheirRealTypeWhateverTheSenderClaims() {
        assertEquals("image/webp", saveShared("picture.webp", "$owned webp").mime)
        assertEquals("image/gif", saveShared("picture.gif", "$owned gif").mime)
        assertEquals(2, images.items.size)
    }

    @Test fun unusableImagesExplainThemselvesAndLeaveNothingBehind() {
        val kept = saveShared("landscape.png", "$owned kept")
        fun refused(uri: Uri?, message: String) {
            share(uri); waitForTag("clip-image-problem")
            compose.onNodeWithTag("clip-image-problem").assertTextEquals(message)
            compose.onNodeWithTag("clip-image-save").assertDoesNotExist()
            compose.onNodeWithTag("clip-image-close").performClick(); compose.waitForIdle()
            waitForFiles(1); assertEquals(listOf(kept), images.items)
        }
        refused(null, ClipImageRules.UNREADABLE)
        refused(fixture("refused"), ClipImageRules.UNREADABLE)
        refused(fixture("missing.png"), ClipImageRules.UNSUPPORTED)
        refused(fixture("broken"), ClipImageRules.UNREADABLE)
        refused(fixture("not-an-image.png"), ClipImageRules.UNSUPPORTED)
        refused(fixture("no-pixels.png"), ClipImageRules.UNSUPPORTED)
        refused(fixture("bomb.png"), ClipImageRules.TOO_LARGE)
        refused(fixture("endless"), ClipImageRules.TOO_LARGE)
        // Another app must not be able to make Droidcast read its own files.
        refused(Uri.fromFile(images.file(kept)), ClipImageRules.UNREADABLE)
        refused(images.uri(kept), "This image is already saved in Droidcast.")
    }

    @Test fun aStuckSenderCanBeCancelledOrTimesOut() {
        share(fixture("silent"))
        compose.onNodeWithTag("clip-image-loading").assertIsDisplayed()
        compose.onNodeWithTag("clip-image-save").assertIsNotEnabled()
        waitForFiles(1)
        compose.onNodeWithTag("clip-image-cancel").performClick(); compose.waitForIdle()
        assertNull(store.dialog); waitForFiles(0)
        val failure = assertThrows(ClipImageRejected::class.java) { runBlocking { images.stage(fixture("silent"), 500) } }
        assertTrue(failure.message!!.contains("took too long")); waitForFiles(0)
        share(fixture("landscape.png")); waitForTag("clip-image-details"); waitForFiles(1)
        compose.onNodeWithTag("clip-image-cancel").performClick(); waitForFiles(0)
    }

    @Test fun sharedTextReplacesAnUnsavedImageAndLeavesNoFile() {
        fun shareText(flags: Int) {
            compose.activityRule.scenario.onActivity {
                it.onNewIntent(Intent(it, MainActivity::class.java).setAction(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "$owned text").addFlags(flags))
            }
            compose.waitForIdle()
        }
        listOf(0, Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY).forEach { flags ->
            share(fixture("landscape.png")); waitForTag("clip-image-details"); waitForFiles(1)
            shareText(flags)
            assertEquals("text-input", store.dialog); assertNull(store.clipImage); waitForFiles(0)
        }
    }

    @Test fun aCopiedImageIsSavedAndCopiedBackThroughAReadOnlyLink() {
        compose.runOnUiThread {
            clipboard.setPrimaryClip(ClipData(ClipDescription("Fixture", arrayOf("text/html", "image/png")), ClipData.Item(fixture("landscape.png"))))
            store.filter("Clips")
        }
        compose.waitForIdle()
        compose.onNodeWithTag("clip-save-clipboard").performClick(); waitForTag("clip-image-details")
        compose.onNodeWithTag("clip-image-save").performClick(); compose.waitForIdle()
        val saved = images.items.single()
        compose.onNodeWithTag("result-${saved.id}").performClick(); compose.waitForIdle()
        var copied: ClipData? = null
        compose.runOnUiThread { copied = clipboard.primaryClip }
        val uri = copied!!.getItemAt(0).uri
        assertTrue(copied!!.description.hasMimeType("image/png")); assertNull(copied!!.getItemAt(0).text)
        assertArrayEquals(asset("landscape.png"), app.contentResolver.openInputStream(uri)!!.use { it.readBytes() })
        assertEquals("image/png", app.contentResolver.getType(uri))
        // Not exported: an app that was never given the link's grant cannot read it.
        val provider = app.packageManager.resolveContentProvider(uri.authority!!, 0)!!
        assertFalse(provider.exported); assertTrue(provider.grantUriPermissions)
        assertThrows(IllegalArgumentException::class.java) {
            androidx.core.content.FileProvider.getUriForFile(app, uri.authority!!, File(app.filesDir, "other"))
        }
        compose.runOnUiThread { images.file(saved).delete(); compose.activity.copyClipImage(saved.id) }
        assertEquals("This image is no longer available. Delete it and save it again.", store.message)
    }

    @Test fun aCopiedLinkToTextIsReadFromItsAppWithoutWaitingForeverOrWithoutLimit() {
        fun save(uri: Uri) {
            compose.runOnUiThread {
                store.message = null
                clipboard.setPrimaryClip(ClipData(ClipDescription("Fixture", arrayOf("text/plain")), ClipData.Item(uri))); store.filter("Clips")
            }
            compose.waitForIdle(); compose.onNodeWithTag("clip-save-clipboard").performClick()
            compose.waitUntil(10_000) { store.editing != null || store.message != null }
        }
        fun text(name: String) = fixture(name).buildUpon().appendQueryParameter("type", "text/plain").build()
        for (unreadable in listOf(text("refused"), text("endless"), text("silent"), fixture("landscape.png"))) {
            save(unreadable)
            assertNull("$unreadable", store.editing); assertEquals("Nothing to save. Copy some text or an image first.", store.message)
        }
        save(text("words"))
        assertEquals("Words from another app é", store.editing!!.body); assertEquals("clip", store.dialog)
    }

    @Test fun sensitiveClipboardContentIsNotSaved() {
        fun copy(sensitive: Boolean) = compose.runOnUiThread {
            clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", "$owned secret").apply {
                description.extras = android.os.PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", sensitive) }
            })
            store.filter("Clips")
        }
        copy(true); compose.waitForIdle()
        compose.onNodeWithTag("clip-save-clipboard").performClick(); compose.waitForIdle()
        assertNull(store.dialog); assertNull(store.editing)
        assertEquals("Not saved. The app you copied from marked this as sensitive, such as a password.", store.message)
        copy(false); compose.waitForIdle()
        compose.onNodeWithTag("clip-save-clipboard").performClick(); compose.waitForIdle()
        assertEquals("$owned secret", store.editing!!.body)
    }

    @Test fun previewRenamePinAndDeleteCoverEverythingAnImageOwns() {
        val saved = saveShared("landscape.png", "$owned old name")
        val size = kotlinx.coroutines.runBlocking { images.picture(saved, 64) }!!.width
        assertEquals(size, images.cachedPicture(saved, 64)!!.width)
        actions(saved.id)
        compose.onNodeWithTag("action-Edit saved clip").assertDoesNotExist()
        action("Preview image")
        compose.onNodeWithTag("clip-image-picture").assertIsDisplayed(); compose.onNodeWithTag("clip-image-share").assertIsDisplayed()
        compose.onNodeWithTag("clip-image-copy").performClick(); compose.waitForIdle()
        assertNull(store.dialog)
        actions(saved.id); action("Rename image")
        compose.onNodeWithTag("clip-image-name").performTextReplacement("$owned new name")
        compose.onNodeWithTag("clip-image-save").performClick(); compose.waitForIdle()
        assertEquals("$owned new name", images.find(saved.id)!!.title); waitForFiles(1)
        actions(saved.id); action("Pin command")
        compose.runOnUiThread { store.setAlias(saved.id, "cliptestimage") }
        assertTrue(saved.id in store.pins)

        val snapshot = store.backupSnapshot()
        assertFalse(saved.id in snapshot.pins); assertFalse(saved.id in snapshot.aliases); assertFalse(saved.id in snapshot.usage)
        assertFalse(BackupCodec.encode(snapshot, BackupCategory.entries.toSet()).contains(ClipImageRules.PREFIX))

        actions(saved.id); action("Delete from Droidcast")
        compose.onNodeWithTag("confirm-delete").performClick(); compose.waitForIdle()
        assertNull(store.command(saved.id)); assertFalse(saved.id in store.pins); assertFalse(saved.id in store.aliases); waitForFiles(0)
        assertNull("A deleted picture stays out of memory", images.cachedPicture(saved, 64))
        assertTrue(ClipImages(app).items.isEmpty())
    }

    @Test fun startupRemovesFilesThatHaveNoEntry() = withFolder { folder, prefs, open ->
        val kept = ClipImage(ClipImageRules.PREFIX + UUID.randomUUID(), "Kept", "image/png", 1, 1, 1)
        val lost = kept.copy(id = ClipImageRules.PREFIX + UUID.randomUUID())
        File(folder, kept.fileName).writeText("x"); File(folder, "half-received").writeText("x")
        prefs.edit().putString("items", ClipImageRules.encode(listOf(kept, lost))).commit()
        assertEquals(listOf(kept), open().items)
        compose.waitUntil(5_000) { folder.list()!!.toList() == listOf(kept.fileName) }
    }

    @Test fun aDamagedListIsRebuiltFromTheFilesAndNoImageIsLost() = withFolder { folder, prefs, open ->
        fun file(asset: String, mime: String, title: String) = ClipImage(ClipImageRules.PREFIX + UUID.randomUUID(), title, mime, 0, 0, 0)
            .also { File(folder, it.fileName).writeBytes(asset(asset)) }
        val named = file("landscape.png", "image/png", "Named"); val turned = file("rotated.jpg", "image/jpeg", "Lost name")
        // Only the second entry is damaged, then the whole list is, then Android lost it.
        for ((stored, names) in listOf(ClipImageRules.encode(listOf(named)).dropLast(1) + ",{}]" to setOf("Named", "Recovered image"), "[{broken" to setOf("Recovered image"),
                null to setOf("Recovered image"))) {
            prefs.edit().putString("items", stored).commit()
            val images = open()
            // Saving before the rebuild is done must not turn the other files into leftovers.
            val added = file("picture.gif", "image/gif", "")
            compose.runOnUiThread { images.add(added, "New") }
            compose.waitUntil(10_000) { compose.runOnUiThread { images.items.size == 3 } }
            assertEquals(names + "New", images.items.map { it.title }.toSet())
            val recovered = images.items.single { it.id == turned.id }
            assertTrue("The size counts the camera's orientation", recovered.width < recovered.height); assertTrue(recovered.bytes > 0)
            val again = open(); Thread.sleep(500)
            assertEquals(images.items, again.items)
            assertEquals(again.items.map { it.fileName }.toSet(), folder.list()!!.toSet())
            compose.runOnUiThread { again.delete(added.id) }
            compose.waitUntil(5_000) { folder.list()!!.size == 2 }
        }
    }

    private fun withFolder(test: (File, android.content.SharedPreferences, () -> ClipImages) -> Unit) {
        val name = "clip-images-test"
        val folder = File(app.filesDir, name).apply { deleteRecursively(); mkdirs() }
        try { test(folder, app.getSharedPreferences(name, Context.MODE_PRIVATE)) { compose.runOnUiThread { ClipImages(app, name) } } }
        finally { folder.deleteRecursively(); app.deleteSharedPreferences(name) }
    }

    @Test fun savedTextFiltersByTypeSearchesEditsAndStopsAtItsLimit() {
        val ids = mutableMapOf<ClipType, String>()
        compose.runOnUiThread {
            ids[ClipType.TEXT] = store.save("clips", "$owned prose", "Meet at the north gate")
            ids[ClipType.LINK] = store.save("clips", "$owned site", "example.com/tickets")
            ids[ClipType.COLOR] = store.save("clips", "$owned shade", "#FF5733")
        }
        ids[ClipType.IMAGE] = saveShared("landscape.png", "$owned picture").id
        compose.runOnUiThread { store.filter("Clips") }; compose.waitForIdle()
        assertTrue(store.results().map { it.id }.containsAll(ids.values))
        ids.forEach { (type, id) ->
            chooseType(type)
            assertTrue(type.name, id in store.results().map { it.id }); assertTrue(store.results().all { ClipType.of(it) == type })
        }
        chooseType(ClipType.ALL)
        ids.forEach { (type, id) ->
            compose.onNodeWithTag("results").performScrollToNode(hasTestTag("result-$id"))
            compose.onNodeWithTag("result-$id").assertContentDescriptionContains(type.rowLabel, substring = true)
        }
        compose.onNodeWithTag("search").performTextReplacement("north gate"); compose.waitForIdle()
        assertEquals(ids[ClipType.TEXT], store.results().first().id)
        // Elsewhere a first # searches notes. Here it belongs to the color.
        compose.onNodeWithTag("search").performTextReplacement("#FF5733"); compose.waitForIdle()
        assertEquals(ids[ClipType.COLOR], store.results().firstOrNull()?.id)
        actions(ids.getValue(ClipType.TEXT))
        compose.onNodeWithTag("action-Open link").assertDoesNotExist()
        action("Edit saved clip")
        compose.onNodeWithTag("editor-body").assertTextContains("Meet at the north gate").performTextReplacement("south gate")
        compose.onNodeWithTag("save-editor").performClick(); compose.waitForIdle()
        assertEquals("south gate", store.clips.first { it.id == ids[ClipType.TEXT] }.body)
        actions(ids.getValue(ClipType.LINK))
        compose.onNodeWithTag("inline-menu-choices").performScrollToNode(hasTestTag("action-Open link"))
        compose.runOnUiThread {
            store.dialog = null
            repeat(ClipText.MAX_COUNT - store.clips.size) { store.save("clips", "$owned $it", "text") }
            val failure = assertThrows(IllegalArgumentException::class.java) { store.save("clips", "$owned extra", "text") }
            assertTrue(failure.message!!.startsWith("Delete a saved clip first"))
            assertEquals("The oldest clip is not dropped", ids[ClipType.LINK], store.clips.first { it.id == ids[ClipType.LINK] }.id)
        }
    }
}
