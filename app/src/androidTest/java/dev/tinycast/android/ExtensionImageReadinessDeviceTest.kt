package dev.tinycast.android

import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import dev.tinycast.android.extensions.ExtensionDetailImages
import dev.tinycast.android.extensions.NativeDetailImage
import org.junit.Rule
import org.junit.Test
import java.io.File

/** A loaded picture is always shown. Before `loadForMain` about one in 400 stayed on "Image loading" here, and none did in a plain activity. */
class ExtensionImageReadinessDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    private fun picture(id: Int) = "data:image/svg+xml;base64," + Base64.encodeToString(
        "<svg xmlns='http://www.w3.org/2000/svg' id='p$id' width='${20 + id % 50}' height='20'><rect width='20' height='20' fill='#00ff00'/></svg>".toByteArray(), Base64.NO_WRAP)

    @Test fun everyLoadedPictureIsShown() {
        var turn by mutableIntStateOf(0)
        val folder = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "image-readiness").apply { mkdirs() }
        ExtensionDetailImages(folder).use { images ->
            compose.setContent {
                Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                    key(turn) { NativeDetailImage(picture(turn), "Picture $turn", images, information = "About this picture".takeIf { turn % 2 == 0 }) }
                }
            }
            repeat(1000) { id ->
                compose.runOnUiThread { turn = id }
                compose.waitUntil("Picture $id is shown", 5000) {
                    compose.onAllNodes(hasTestTag("extension-detail-image"), useUnmergedTree = true).fetchSemanticsNodes().singleOrNull()?.config?.let {
                        it.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() == "Picture $id" && it.getOrNull(SemanticsProperties.StateDescription) == "Image ready"
                    } == true
                }
            }
        }
        folder.deleteRecursively()
    }
}
