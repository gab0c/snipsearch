package com.snipsearch.ui.settings

import android.os.Looper
import android.view.View
import android.view.ViewGroup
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
import com.snipsearch.ui.theme.SnipTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class ScreenAccessHelpTest {
    /** Tap handling on the card once merged it into one node, hiding the heading and each step from TalkBack. */
    @Test fun eachStepPictureAndActionIsItsOwnAccessibleNode() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var opened = 0
            var closed = 0
            activity.setContent { SnipTheme { ScreenAccessHelp(onOpenAssistantSettings = { opened++ }, onClose = { closed++ }) } }
            val nodes = activity.semantics()
            fun node(text: Int) = nodes.single { it.label == activity.getString(text) }
            assertTrue(SemanticsProperties.Heading in node(R.string.screen_help_title).config)
            for (step in listOf(R.string.screen_help_body, R.string.screen_help_step_open, R.string.screen_help_step_choose, R.string.screen_help_step_switch)) {
                node(step)
            }
            for (picture in listOf(R.string.app_name, R.string.screen_help_settings_photo, R.string.setup_screen_photo)) {
                assertEquals(1, nodes.count { it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() == activity.getString(picture) })
            }
            requireNotNull(node(R.string.setup_screen_button).config[SemanticsActions.OnClick].action).invoke()
            requireNotNull(node(R.string.overlay_close).config[SemanticsActions.OnClick].action).invoke()
            assertEquals(1 to 1, opened to closed)
        } finally { controller.pause().stop().destroy() }
    }

    private val SemanticsNode.label: String?
        get() = config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text

    private fun ComponentActivity.semantics(): List<SemanticsNode> {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        }
        val root = descendants(window.decorView).filterIsInstance<ViewRootForTest>().single()
        return root.semanticsOwner.getAllSemanticsNodes(true)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
