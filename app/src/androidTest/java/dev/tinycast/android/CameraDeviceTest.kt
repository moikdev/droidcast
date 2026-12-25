package dev.tinycast.android

import android.Manifest
import android.content.ClipboardManager
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.KeyEvent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Uses the emulator's real virtual camera. Every photo it saves is deleted again. */
@OptIn(ExperimentalTestApi::class)
@RunWith(AndroidJUnit4::class)
class CameraDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()
    private val automation get() = testAutomation()
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val store get() = compose.activity.store
    private val saved = mutableListOf<Photo>()

    private fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).bufferedReader().use { it.readText() }
    private val taken = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    private val availability = object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
        override fun onCameraAvailable(id: String) { taken -= id }
        override fun onCameraUnavailable(id: String) { taken += id }
    }
    private val cameras get() = context.getSystemService(android.hardware.camera2.CameraManager::class.java)
    /** The camera service's own list of who has a camera open. On old Android asking it often keeps it from closing the camera. */
    private fun cameraInUse(): Boolean = if (Build.VERSION.SDK_INT < 29) taken.isNotEmpty() else shell("dumpsys media.camera").substringAfter("Active Camera Clients:").substringBefore("Allowed user IDs").contains(context.packageName)
    private fun waitForRelease() = compose.waitUntil(10_000) { !cameraInUse() }

    /** Android withholds the camera from the app while its permission stays granted. */
    private fun access(mode: String) = if (Build.VERSION.SDK_INT >= 29) shell("appops set --uid ${context.packageName} CAMERA $mode")
        else shell("appops set ${context.packageName} CAMERA ${if (mode == "foreground") "allow" else mode}") // "While in use" came with Android 10.

    @Before fun prepare() {
        cameras.registerAvailabilityCallback(availability, android.os.Handler(android.os.Looper.getMainLooper()))
        shell("pm grant ${context.packageName} ${Manifest.permission.CAMERA}")
        compose.runOnUiThread { store.reset(); store.camera.facing = null; store.camera.mirrored = true }
        compose.waitForIdle()
    }
    @After fun clean() {
        cameras.unregisterAvailabilityCallback(availability)
        access("foreground")
        if (compose.activityRule.scenario.state != Lifecycle.State.DESTROYED)
            compose.activityRule.scenario.onActivity { it.store.reset(); if (Build.VERSION.SDK_INT != 26) it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        saved.forEach { runCatching { context.contentResolver.delete(it.uri, null, null) } }
    }
    private fun openCamera() {
        compose.onNodeWithTag("search").performTextReplacement("Open camera")
        compose.onNodeWithTag("result-open-camera").performClick()
    }
    private fun waitForPreview() = compose.waitUntil(30_000) {
        compose.onAllNodes(hasTestTag("camera-take") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun photo(): Photo {
        compose.waitUntil(30_000) { store.camera.photo != null }
        return store.camera.photo!!.also { saved += it }
    }
    private fun exists(photo: Photo) = runCatching { context.contentResolver.openInputStream(photo.uri)!!.close() }.isSuccess

    @Test fun realPhotoIsSavedUprightCopiedAndDeletedAndTheCameraClosesWithTheShot() {
        assertFalse("camera ran before the command", cameraInUse())
        openCamera(); waitForPreview()
        assertTrue(cameraInUse())
        // Live frames, not a flat placeholder.
        compose.waitUntil(10_000) {
            val frame = compose.onNodeWithTag("camera-preview").captureToImage().asAndroidBitmap()
            (0 until 400).map { frame.getPixel(frame.width * (it % 20 + 1) / 22, frame.height * (it / 20 + 1) / 22) }.distinct().size > 8
        }
        compose.onNodeWithTag("camera-take").performClick()
        val photo = photo()
        // The page reads the picture from storage before it shows it.
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("camera-photo").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("camera-photo").assertIsDisplayed()
        waitForRelease()

        // Before Android 10 the photo is in the app's own media folder, which has none of these columns.
        if (Build.VERSION.SDK_INT >= 29) context.contentResolver.query(photo.uri, arrayOf(MediaStore.Images.Media.MIME_TYPE, MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.IS_PENDING, MediaStore.Images.Media.WIDTH, MediaStore.Images.Media.HEIGHT, MediaStore.Images.Media.ORIENTATION), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("image/jpeg", it.getString(0)); assertEquals("Pictures/Droidcast/", it.getString(1)); assertEquals(0, it.getInt(2))
            assertEquals(photo.width, it.getInt(3)); assertEquals(photo.height, it.getInt(4)); assertEquals(0, it.getInt(5))
        }
        val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(photo.uri)!!.use { BitmapFactory.decodeStream(it, null, size) }
        assertEquals(photo.width to photo.height, size.outWidth to size.outHeight)

        compose.onNodeWithTag("camera-copy").performClick(); compose.waitForIdle()
        compose.runOnUiThread {
            assertEquals(photo.uri, compose.activity.getSystemService(ClipboardManager::class.java).primaryClip!!.getItemAt(0).uri)
        }
        compose.onNodeWithTag("camera-delete").performClick()
        compose.onNodeWithTag("camera-keep").performClick()
        assertTrue(exists(photo))
        compose.onNodeWithTag("camera-delete").performClick()
        compose.onNodeWithTag("camera-confirm-delete").performClick()
        compose.waitUntil(5_000) { !exists(photo) }
        assertNull(store.dialog)
    }

    @Test fun enterTakesThePhotoAndEscapeClosesTheCamera() {
        openCamera(); waitForPreview()
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        device.pressKeyCode(KeyEvent.KEYCODE_ENTER)
        val first = photo()
        compose.onNodeWithTag("camera-again").performClick()
        waitForPreview()
        assertTrue(cameraInUse()); assertTrue("Take another must keep the last photo", exists(first))
        device.pressKeyCode(KeyEvent.KEYCODE_ESCAPE)
        compose.waitUntil(5_000) { store.dialog == null }
        waitForRelease()
    }

    @Test fun theCameraIsReleasedWheneverTheScreenIsHiddenAndComesBack() {
        openCamera(); waitForPreview()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
        val deadline = System.currentTimeMillis() + 10_000
        while (cameraInUse() && System.currentTimeMillis() < deadline) Thread.sleep(200)
        assertFalse(cameraInUse())
        compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        waitForPreview()
        assertTrue(cameraInUse())
    }

    @Test fun thePhotoFollowsTheScreenOrientationAndSurvivesRotation() {
        org.junit.Assume.assumeTrue("Android 8.0 does not let a see-through window choose its orientation", Build.VERSION.SDK_INT != 26)
        for (orientation in listOf(ActivityInfo.SCREEN_ORIENTATION_PORTRAIT, ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE)) {
            compose.runOnUiThread { store.reset() }
            compose.activityRule.scenario.onActivity { it.requestedOrientation = orientation }
            compose.waitForIdle()
            openCamera(); waitForPreview()
            compose.onNodeWithTag("camera-take").performClick()
            val photo = photo()
            // The sensor is mounted at 90° to the screen's own upright, which Android reports, so the expected shape is computed, not assumed.
            val sensor = context.getSystemService(android.hardware.camera2.CameraManager::class.java).let { manager ->
                val id = manager.cameraIdList.first { manager.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.LENS_FACING) == store.camera.facing!! }
                manager.getCameraCharacteristics(id).get(android.hardware.camera2.CameraCharacteristics.SENSOR_ORIENTATION)!!
            }
            val display = compose.activity.window.decorView.display.rotation * 90
            val turn = if (store.camera.facing == 0) sensor + display else sensor - display + 360
            assertEquals("turned $turn", turn % 180 != 0, photo.height > photo.width)
            compose.activityRule.scenario.recreate()
            compose.waitForIdle()
            assertEquals(photo, store.camera.photo)
            compose.waitUntil(5_000) { compose.onAllNodesWithTag("camera-photo").fetchSemanticsNodes().isNotEmpty() }
        }
    }

    @Test fun turningWhileThePreviewRunsTurnsThePhotoToo() {
        org.junit.Assume.assumeTrue("Android 8.0 does not always turn a window that shows another one behind it", Build.VERSION.SDK_INT != 26)
        val screen = ScreenChanges { compose.activity }
        openCamera(); waitForPreview()
        fun take(): Photo { compose.waitForIdle(); Thread.sleep(1500); waitForPreview(); compose.onNodeWithTag("camera-take").performClick(); return photo() }
        try {
            val first = take(); compose.onNodeWithTag("camera-again").performClick(); waitForPreview()
            screen.change { turn() }
            val second = take()
            assertEquals("${first.width}x${first.height}, then ${second.width}x${second.height}", first.width > first.height, second.width < second.height)
        } finally { screen.restore() }
    }

    @Test fun accessWithdrawnBeforeOrDuringUseExplainsItselfAndRecovers() {
        openCamera(); waitForPreview()
        access("ignore")
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("camera-fix").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("camera-status").assertTextEquals(CameraIssue.DISABLED.message)
        waitForRelease()
        compose.runOnUiThread { store.reset() }
        openCamera()
        compose.waitUntil(20_000) { compose.onAllNodesWithTag("camera-fix").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("camera-status").assertTextEquals(CameraIssue.DISABLED.message)
        compose.onNodeWithTag("camera-take").assertDoesNotExist()
        access("foreground")
        compose.onNodeWithTag("camera-fix").performClick()
        waitForPreview()
    }

    @Test fun aDeviceWithoutACameraCanStillInstallDroidcast() {
        val features = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_CONFIGURATIONS).reqFeatures.orEmpty()
            .filter { it.name.orEmpty().startsWith("android.hardware.camera") }.associate { it.name to it.flags }
        // The camera permission makes the plain and autofocus features required unless the manifest says otherwise.
        assertEquals(mapOf("android.hardware.camera" to 0, "android.hardware.camera.any" to 0, "android.hardware.camera.autofocus" to 0), features)
    }

    @Test fun choicesOutliveThePalette() {
        compose.runOnUiThread { store.camera.mirrored = false; store.camera.facing = 1 }
        // Closing the palette ends its activity and store, but not the process.
        compose.activityRule.scenario.close()
        androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use { next ->
            next.onActivity { assertFalse(it.store.camera.mirrored); assertEquals(1, it.store.camera.facing) }
        }
    }

    @Test fun pixelsAreTurnedUprightThenMirrored() {
        // 3×2 with a red top-left and a blue top-right corner.
        val source = Bitmap.createBitmap(3, 2, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE); setPixel(0, 0, Color.RED); setPixel(2, 0, Color.BLUE) }
        fun check(rotation: Int, mirror: Boolean, width: Int, height: Int, red: Pair<Int, Int>, blue: Pair<Int, Int>) {
            val turned = PhotoFiles.upright(source, rotation, mirror)
            val label = "$rotation mirrored=$mirror"
            assertEquals(label, width to height, turned.width to turned.height)
            assertEquals(label, Color.RED, turned.getPixel(red.first, red.second))
            assertEquals(label, Color.BLUE, turned.getPixel(blue.first, blue.second))
        }
        check(0, false, 3, 2, 0 to 0, 2 to 0)
        check(0, true, 3, 2, 2 to 0, 0 to 0)
        check(90, false, 2, 3, 1 to 0, 1 to 2)
        check(90, true, 2, 3, 0 to 0, 0 to 2)
        check(180, false, 3, 2, 2 to 1, 0 to 1)
        check(270, false, 2, 3, 0 to 2, 0 to 0)
        check(270, true, 2, 3, 1 to 2, 1 to 0)
    }

    @Test fun theOlderAndroidRouteSavesReadsAndDeletesWithoutStoragePermission() {
        val bitmap = Bitmap.createBitmap(8, 4, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.GREEN) }
        val uri = PhotoFiles.saveToAppMedia(context, "Droidcast_test.jpg") { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) }
        val photo = Photo(uri, 8, 4).also { saved += it }
        assertEquals("content", uri.scheme)
        assertEquals(8, PhotoFiles.thumbnail(context, photo, 1600)!!.width)
        assertEquals(1, context.contentResolver.delete(uri, null, null))
        assertFalse(exists(photo))
    }
}
