package dev.tinycast.android

import android.content.Context
import android.net.Uri
import android.system.Os
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.GZIPOutputStream
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.random.Random
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** The fixtures are synthetic: test-fixtures/import/make.mjs builds them. They are not exports from the real apps. */
@RunWith(AndroidJUnit4::class)
class ForeignImportDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs get() = context.getSharedPreferences("palette", Context.MODE_PRIVATE)
    private val store get() = compose.activity.store
    private val keys = listOf("notes", "links", "clips", "snippets", "aliases", "usage")
    private var original: Map<String, Any?> = emptyMap()

    @Before fun startEmpty() {
        original = prefs.all.toMap()
        compose.runOnUiThread { prefs.edit().apply { keys.forEach(::remove); putStringSet("pins", setOf("calculator")) }.commit(); store.reset(); store.beginBackup() }
        compose.waitForIdle()
    }
    @After fun restore() {
        compose.runOnUiThread {
            prefs.edit().apply {
                (keys + "pins").forEach { key -> when (val value = original[key]) { is String -> putString(key, value); is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet()); else -> remove(key) } }
            }.commit()
            store.discardImport(); store.reset()
        }
    }
    private fun fixture(name: String): Uri = file(name, InstrumentationRegistry.getInstrumentation().context.assets.open("import/$name").use { it.readBytes() })
    private fun file(name: String, bytes: ByteArray): Uri = Uri.fromFile(File(context.cacheDir, name).apply { writeBytes(bytes) })
    private fun choose(uri: Uri) { compose.runOnUiThread { store.readBackup(uri) }; settle() }
    private fun settle() { compose.waitUntil(20_000) { !store.backupBusy }; compose.waitForIdle() }
    private fun click(tag: String) { compose.onNodeWithTag(tag).performScrollTo().performClick(); compose.waitForIdle() }
    private fun apply() { click("backup-review"); click("backup-confirm"); settle(); assertNull(store.backupDocument) }
    private fun saved() = prefs.all.filterKeys { it in keys + "pins" }

    @Test fun tinycastBackupPreviewsWhatIsSkippedThenMergesOnce() {
        choose(fixture("sample.tinycast"))
        assertEquals("Tinycast", store.backupDocument?.source)
        compose.onNodeWithTag("import-source").performScrollTo().assertTextContains("Tinycast", substring = true)
        click("import-skipped")
        // The link rejected by the app's own validator is named, with its own reason.
        compose.onNodeWithText("Projects folder").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Start the link with https://, or with an app link such as mailto: or tel:").assertExists()
        assertTrue(store.notes.isEmpty() && store.links.isEmpty() && store.clips.isEmpty() && store.snippets.isEmpty())
        apply()
        assertEquals(setOf("Café plan", "Field notes", "Packing list"), store.notes.map { it.title }.toSet())
        assertEquals(setOf("https://example.com/search?q={query}", "https://example.com/team", "mailto:help@example.com", "https://example.com/?q={clipboard}"), store.links.map { it.body }.toSet())
        assertEquals(3, store.clips.size); assertEquals(2, store.snippets.size)
        assertEquals(setOf("docs", "sign"), store.aliases.values.toSet())
        assertTrue("calculator" in store.pins && "new-note" in store.pins)
        assertEquals("Search docs", store.commands().first { it.alias == "docs" }.title)

        val once = saved()
        choose(fixture("sample.tinycast"))
        compose.onNodeWithTag("backup-plan-summary").performScrollTo().assertTextContains("0 to apply · 12 duplicates kept", substring = true)
        apply()
        assertEquals(once, saved())
        // What was imported can be exported again as a Droidcast backup.
        BackupCodec.encode(store.backupSnapshot(), BackupCategory.entries.toSet())
    }

    @Test fun raycastExportNeedsItsPasswordAndNeverStoresIt() {
        val password = "fixture password"
        choose(fixture("sample.rayconfig"))
        compose.onNodeWithText("Enter the export password").assertIsDisplayed()
        compose.onNodeWithTag("import-unlock").assertIsNotEnabled()
        compose.onNodeWithTag("import-password").assertIsFocused().performTextInput("not the password")
        click("import-unlock"); settle()
        compose.onNodeWithTag("backup-error").performScrollTo().assertTextContains("doesn't open this file", substring = true)
        assertNull(store.backupDocument)
        // The field is emptied after each attempt and hides what is typed.
        compose.onNodeWithTag("import-password").assert(SemanticsMatcher.keyIsDefined(androidx.compose.ui.semantics.SemanticsProperties.Password))
        compose.onNodeWithTag("import-unlock").assertIsNotEnabled()
        compose.onNodeWithTag("import-password").performTextInput(password)
        compose.onNodeWithTag("import-password").performImeAction(); settle()
        assertEquals("Raycast", store.backupDocument?.source)
        assertNull(store.lockedImport)
        apply()
        assertEquals(listOf("https://example.com/issues?q={query}", "editor://open"), store.links.map { it.body })
        assertEquals(listOf("!re"), store.snippets.map { it.alias })
        assertEquals("ff", store.aliases["search-files"])
        val data = context.dataDir.walkTopDown().filter { it.isFile && it.length() < 5_000_000 && it.name != "sample.rayconfig" }
        for (secret in listOf(password, "fixture-token-that-must-not-appear")) assertEquals(emptyList<File>(), data.filter { secret in it.readText(Charsets.ISO_8859_1) }.toList())
    }

    /** The unit tests run on desktop Java. This checks Android's own cipher with Raycast's 16-byte nonce and a file read in several parts. */
    @Test fun largeExportOpensWithAndroidsCipherAndRefusesAChange() {
        val nonce = ByteArray(16) { 0x33 }
        val salt = ByteArray(16) { 0x22 }
        fun zip(bytes: ByteArray) = ByteArrayOutputStream().also { out -> GZIPOutputStream(out).use { it.write(bytes) } }.toByteArray()
        val content = Random(5).run { ByteArray(5 * 1024 * 1024 + 7) { nextInt(32, 127).toByte() } }
        val header = zip("""{"schemaVersion":3,"encryption":{"iv":"${"33".repeat(16)}","salt":"${"22".repeat(16)}"}}""".toByteArray())
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(Scrypt.derive("x".toByteArray(), salt, 16384, 8, 32), "AES"), GCMParameterSpec(128, nonce))
        val file = "RAYCFG3\n".toByteArray() + ByteArray(4) { (header.size ushr it * 8).toByte() } + header + cipher.doFinal(zip(content))
        assertTrue(file.size > 4 * 1024 * 1024)
        assertArrayEquals(content, RaycastContainer.open(file, "x", 1L shl 24).readBytes())
        for (at in listOf(file.size / 2, file.size - 1)) {
            file[at] = (file[at].toInt() xor 1).toByte()
            assertThrows(PasswordNeeded::class.java) { RaycastContainer.open(file, "x", 1L shl 24) }
            file[at] = (file[at].toInt() xor 1).toByte()
        }
    }

    @Test fun cancellingAtEveryStepChangesNothing() {
        val before = saved()
        choose(fixture("sample.rayconfig"))
        click("import-cancel")
        assertNull(store.lockedImport); assertEquals("backup", store.dialog)
        choose(fixture("sample.tinycast"))
        click("backup-cancel-import")
        assertNull(store.backupDocument)

        // A file that keeps arriving, so the import is certainly still running when it is cancelled.
        val pipe = File(context.cacheDir, "slow.tinycast").apply { delete() }
        Os.mkfifo(pipe.path, 384)
        val writer = Thread {
            runCatching { pipe.outputStream().use { out -> out.write("RAYCFG3\n".toByteArray()); while (true) { out.write(0); out.flush(); Thread.sleep(5) } } }
        }.apply { start() }
        compose.mainClock.autoAdvance = false // the progress bar never stops moving
        compose.runOnUiThread { store.readBackup(Uri.fromFile(pipe)) }
        compose.mainClock.advanceTimeBy(500)
        assertTrue(store.backupBusy)
        compose.onNodeWithTag("import-cancel").performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick)
        compose.mainClock.autoAdvance = true
        settle()
        assertEquals("Import cancelled", store.message)
        assertNull(store.backupDocument); assertNull(store.importJob)
        writer.join(5000); assertFalse(writer.isAlive)
        pipe.delete()
        assertEquals(before, saved())
    }

    @Test fun damagedAndUnknownFilesExplainThemselves() {
        val before = saved()
        val whole = InstrumentationRegistry.getInstrumentation().context.assets.open("import/sample.tinycast").use { it.readBytes() }
        choose(file("cut.tinycast", whole.copyOf(whole.size / 2)))
        compose.onNodeWithTag("backup-error").performScrollTo().assertTextContains("damaged", substring = true)
        choose(file("photo.tinycast", ByteArray(100) { 0x55 }))
        compose.onNodeWithTag("backup-error").performScrollTo().assertTextContains("Choose a Droidcast backup", substring = true)
        assertNull(store.backupDocument)
        assertEquals(before, saved())
    }
}
