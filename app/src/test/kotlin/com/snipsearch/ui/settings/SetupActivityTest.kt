package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.snipsearch.R
import com.snipsearch.storage.SetupStore
import com.snipsearch.runLastComposeFrame
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class SetupActivityTest {
    @After fun finishCompose() { runLastComposeFrame() }

    /**
     * Compose's frame clock is process-wide and stalls after earlier Robolectric sandboxes, so a
     * mounted screen may not recompose or animate in the full suite. Each slide is read from a
     * freshly created activity: Next saves the requested slide in instance state.
     */
    @Test fun theSlideshowWalksThroughEachStepWithItsReferencePicture() {
        val app = RuntimeEnvironment.getApplication()
        SetupStore(app).tileAdded = true
        Settings.Global.putInt(app.contentResolver, "power_button_long_press", 1)
        Settings.Secure.putInt(app.contentResolver, "navigation_mode", 2)
        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup().visible()
        try {
            var activity = controller.get()
            assertTrue("opening setup records it", SetupStore(app).setupShown)

            var nodes = activity.semantics()
            nodes.assertShows(
                app.getString(R.string.setup_step_counter, 1, 4),
                app.getString(R.string.setup_role_title),
                app.getString(R.string.settings_assistant_inactive),
                app.getString(R.string.setup_skip),
                app.getString(R.string.setup_next),
            )
            assertTrue(nodes.any { it.description == app.getString(R.string.setup_role_photo) })
            assertTrue(SemanticsProperties.Heading in nodes.single { it.label == app.getString(R.string.setup_role_title) }.config)
            nodes.click(app.getString(R.string.settings_assistant_button))
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(activity).nextStartedActivity.action)

            nodes.click(app.getString(R.string.setup_next))
            controller.recreate()
            activity = controller.get()
            nodes = activity.semantics()
            nodes.assertShows(
                app.getString(R.string.setup_step_counter, 2, 4),
                app.getString(R.string.setup_screen_title),
                app.getString(R.string.setup_screen_note),
                app.getString(R.string.setup_back),
            )
            assertTrue(nodes.any { it.description == app.getString(R.string.setup_screen_photo) })
            assertFalse(app.getString(R.string.setup_role_title) in nodes.mapNotNull { it.label })
            nodes.click(app.getString(R.string.setup_screen_button))
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(activity).nextStartedActivity.action)

            nodes.click(app.getString(R.string.setup_next))
            controller.recreate()
            nodes = controller.get().semantics()
            nodes.assertShows(
                app.getString(R.string.setup_tile_title),
                app.getString(R.string.setup_tile_body),
                // A tile already seen in Quick Settings needs no request.
                app.getString(R.string.setup_tile_already_added),
            )
            assertTrue(nodes.any { it.description == app.getString(R.string.setup_tile_photo) })
            for (hidden in listOf(R.string.setup_tile_button, R.string.setup_tile_steps)) {
                assertFalse(app.getString(hidden) in nodes.mapNotNull { it.label })
            }

            nodes.click(app.getString(R.string.setup_next))
            controller.recreate()
            activity = controller.get()
            nodes = activity.semantics()
            nodes.assertShows(
                app.getString(R.string.setup_step_counter, 4, 4),
                app.getString(R.string.setup_open_title),
                app.getString(R.string.setup_done),
            )
            nodes.assertGuide(SetupTrigger.Corner)
            Settings.Global.putInt(app.contentResolver, "power_button_long_press", 5)
            controller.recreate()
            controller.get().semantics().assertGuide(SetupTrigger.Power)

            Settings.Global.putInt(app.contentResolver, "power_button_long_press", 1)
            Settings.Secure.putInt(app.contentResolver, "navigation_mode", 0)
            controller.recreate()
            controller.get().semantics().assertGuide(SetupTrigger.Home)

            shadowOf(app.packageManager).setSystemFeature("com.google.android.feature.CONTEXTUAL_SEARCH", true)
            controller.recreate()
            activity = controller.get()
            nodes = activity.semantics()
            nodes.assertGuide(SetupTrigger.Tile)
            nodes.click(app.getString(R.string.setup_done))
            assertTrue(activity.isFinishing)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun roleAndGuideRefreshOnResumeAndFocusAfterReturningFromSettings() {
        val app = RuntimeEnvironment.getApplication()
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        Settings.Global.putInt(app.contentResolver, "power_button_long_press", 5)
        Settings.Secure.putInt(app.contentResolver, "navigation_mode", 0)
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        val created = Robolectric.buildActivity(SetupActivity::class.java).create()
        assertTrue(created.get().assistantEnabled)
        assertEquals(SetupTrigger.Power, created.get().guide.trigger)
        created.destroy()

        roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SetupActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertFalse(activity.assistantEnabled)
            roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
            Settings.Global.putInt(app.contentResolver, "power_button_long_press", 1)
            controller.pause().resume()
            assertTrue(activity.assistantEnabled)
            assertEquals(SetupTrigger.Home, activity.guide.trigger)
            roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
            Settings.Secure.putString(app.contentResolver, "contextual_search_package", "example.search")
            activity.onWindowFocusChanged(true)
            assertFalse(activity.assistantEnabled)
            assertEquals(SetupTrigger.Tile, activity.guide.trigger)
        } finally { controller.pause().stop().destroy() }
    }

    private fun List<SemanticsNode>.assertGuide(expected: SetupTrigger) {
        val app = RuntimeEnvironment.getApplication()
        for (trigger in SetupTrigger.entries) {
            val instruction = app.getString(trigger.instruction)
            val description = app.getString(trigger.illustration)
            assertEquals(instruction, if (trigger == expected || trigger == SetupTrigger.Tile) 1 else 0, count { it.label == instruction })
            assertEquals(description, trigger == expected, any { it.description == description })
        }
    }

    private val SemanticsNode.label: String?
        get() = config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text
    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    private fun List<SemanticsNode>.assertShows(vararg texts: String) {
        val shown = flatMap { listOfNotNull(it.label, it.description) }
        for (text in texts) assertTrue("$text in $shown", text in shown)
    }

    private fun List<SemanticsNode>.click(label: String) {
        val node = single { it.label == label && SemanticsActions.OnClick in it.config }
        assertTrue(requireNotNull(node.config[SemanticsActions.OnClick].action).invoke())
    }

    private fun SetupActivity.semantics(): List<SemanticsNode> {
        repeat(8) {
            Snapshot.sendApplyNotifications()
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
        }
        val root = descendants(window.decorView).filterIsInstance<ViewRootForTest>().single()
        return root.semanticsOwner.getAllSemanticsNodes(true)
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
