package dev.tinycast.android

import android.app.Activity
import android.os.ParcelFileDescriptor
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

/** Changes the emulator's real screen settings, and puts them back. */
internal class ScreenChanges(private val activity: () -> Activity) {
    private val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
    fun shell(command: String) = ParcelFileDescriptor.AutoCloseInputStream(testAutomation().executeShellCommand(command)).bufferedReader().use { it.readText() }
    private fun override(name: String) = shell("wm $name").lines().firstOrNull { it.startsWith("Override") }?.substringAfter(": ") ?: "reset"
    private val size = override("size")
    private val density = override("density")
    fun turn() = device.setOrientationLeft()
    fun turnBack() = device.setOrientationNatural()
    /** Waits until the window has a new configuration. */
    fun change(act: ScreenChanges.() -> Unit) {
        val before = activity().resources.configuration.toString()
        act()
        val end = System.currentTimeMillis() + 15_000
        while (activity().resources.configuration.toString() == before) { check(System.currentTimeMillis() < end) { "The window kept its configuration" }; Thread.sleep(50) }
    }
    fun restore() {
        listOf("wm size $size", "wm density $density", "settings put system font_scale 1.0", "cmd uimode night no").forEach(::shell)
        turnBack()
    }
}
