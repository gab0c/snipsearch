package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.net.ConnectivityManager
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.ImageButton
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.snipsearch.R
import com.snipsearch.extraction.ocr.OcrCoordinator
import com.snipsearch.extraction.ocr.SessionOcrRunner
import com.snipsearch.ui.theme.SnipTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/**
 * Back to crop returns to the whole captured screen, not to the crop alone, so the user can adjust
 * the same area, select another one, or select text instead.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class BackToSelectionTest {
    @Test fun backToCropReturnsToTheWholeScreenWithTheSameAreaSelected() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        // Offline, so the image search stops at its status page without encoding or uploading.
        shadowOf(activity.getSystemService(ConnectivityManager::class.java)).clearAllNetworks()
        val screenshot = Bitmap.createBitmap(400, 800, Bitmap.Config.ARGB_8888)
        val runner = SessionOcrRunner(OcrCoordinator(activity.applicationContext, engineFactory = { error("no OCR in host tests") }))
        var dismissed = 0
        try {
            activity.setContent {
                SnipTheme {
                    OverlayScreen(screenshot, emptyList(), onDismiss = { dismissed++ }, ocrRunner = runner)
                }
            }
            activity.frames()
            val selectImage = activity.getString(R.string.overlay_select_image_action)
            val layer = activity.nodes().single { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty().isNotEmpty() &&
                    node.customActions().any { it.label == selectImage }
            }
            assertTrue(layer.customActions().single { it.label == selectImage }.action())
            activity.frames()
            val cropMode = activity.getString(R.string.overlay_screenshot_crop_mode)
            val searchImage = activity.getString(R.string.overlay_search_image_with, "Google Lens")
            val box = activity.getString(R.string.overlay_crop_box_description)
            assertTrue(activity.hasNode(cropMode))
            activity.frames()
            val selected = activity.nodes().single { it.description == box }.boundsInRoot
            assertTrue("the crop box has been laid out: $selected", selected.width > 0f && selected.height > 0f)

            assertTrue(requireNotNull(activity.nodes().single { it.description == searchImage }.config[SemanticsActions.OnClick].action).invoke())
            activity.frames()
            val back = activity.views().filterIsInstance<ImageButton>()
                .single { it.contentDescription == activity.getString(R.string.visual_cancel) }
            // Search sends a copy of the crop; the screenshot stays for the way back.
            assertFalse(screenshot.isRecycled)
            assertFalse("the full screen is hidden behind image results", activity.hasNode(cropMode))

            assertTrue(back.performClick())
            activity.frames()
            assertTrue("the image results closed", activity.views().none { it === back })
            assertTrue("the whole screen is back in image selection", activity.hasNode(cropMode))
            assertEquals(selected, activity.nodes().single { it.description == box }.boundsInRoot)
            assertTrue("the same area can be searched again", activity.hasNode(searchImage))
            assertFalse(screenshot.isRecycled)
            assertEquals(0, dismissed)
        } finally {
            controller.pause().stop().destroy()
            runner.onSessionDestroy()
            screenshot.recycle()
        }
    }

    private fun ComponentActivity.frames() = repeat(8) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        // Robolectric runs no traversal for a Compose-only change; lay out new nodes here.
        views().filterIsInstance<ViewRootForTest>().forEach { it.measureAndLayoutForTest() }
    }

    private fun ComponentActivity.views(): Sequence<View> = descendants(window.decorView)

    // The overlay's own root; the image results body inside the sheet is a second one.
    private fun ComponentActivity.nodes(): List<SemanticsNode> =
        views().filterIsInstance<ViewRootForTest>().first().semanticsOwner.getAllSemanticsNodes(true)

    private fun ComponentActivity.hasNode(description: String) = nodes().any { it.description == description }

    private fun SemanticsNode.customActions() = config.getOrNull(SemanticsActions.CustomActions).orEmpty()

    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
