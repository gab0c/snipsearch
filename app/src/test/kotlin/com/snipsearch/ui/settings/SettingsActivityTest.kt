package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.snipsearch.R
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.storage.ProviderSelectionStore
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowToast
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class SettingsActivityTest {
    @Test fun setupLaunchesVoiceSettingsAndFailuresFallBackSafely() {
        val actions = mutableListOf<String?>()
        assertTrue(launchSettings { actions += it.action })
        assertEquals(listOf(Settings.ACTION_VOICE_INPUT_SETTINGS), actions)
        actions.clear()
        assertTrue(launchSettings {
            actions += it.action
            if (it.action == Settings.ACTION_VOICE_INPUT_SETTINGS) throw ActivityNotFoundException()
        })
        assertEquals(listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_SETTINGS), actions)
        assertFalse(launchSettings { throw SecurityException() })
        assertFalse(launchSettings { throw ActivityNotFoundException() })
    }

    @Test fun assistantSettingsButtonsShowAToastWhenBothLaunchesFail() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val application = shadowOf(activity.application)
        application.checkActivities(true)
        try {
            for (label in listOf(R.string.settings_assistant_button, R.string.setup_screen_button)) {
                ShadowToast.reset()
                val button = activity.semantics().single { it.label == activity.getString(label) }
                assertTrue(requireNotNull(button.config[SemanticsActions.OnClick].action).invoke())
                assertEquals(activity.getString(R.string.settings_assistant_unavailable), ShadowToast.getTextOfLatestToast())
                assertNull(shadowOf(activity).nextStartedActivity)
            }
        } finally {
            application.checkActivities(false)
            controller.pause().stop().destroy()
        }
    }

    @Test fun setupStepsShowWhileTheRoleIsMissing() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val labels = activity.semantics().mapNotNull { it.label }
            for (id in setupSteps + R.string.settings_assistant_inactive) assertTrue(activity.getString(id), activity.getString(id) in labels)
            for (id in listOf(R.string.setup_show, R.string.setup_hide, R.string.setup_open_summary)) {
                assertFalse(activity.getString(id), activity.getString(id) in labels)
            }
            assertFalse(activity.getString(R.string.setup_step_done) in activity.descriptions())
            // The screen content step opens the same guarded assistant settings page.
            val screen = activity.semantics().single { it.label == activity.getString(R.string.setup_screen_button) }
            assertTrue(requireNotNull(screen.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun aHeldRoleShrinksTheCardUntilTheUserReopensIt() {
        val roles = shadowOf(RuntimeEnvironment.getApplication().getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val labels = activity.semantics().mapNotNull { it.label }
            for (id in listOf(R.string.setup_title, R.string.settings_assistant_active, R.string.setup_open_summary, R.string.setup_show)) {
                assertTrue(activity.getString(id), activity.getString(id) in labels)
            }
            for (id in setupSteps) assertFalse(activity.getString(id), activity.getString(id) in labels)
            val show = activity.semantics().single { it.label == activity.getString(R.string.setup_show) }
            assertEquals(activity.getString(R.string.setup_collapsed), show.config.getOrNull(SemanticsProperties.StateDescription))
            assertTrue(requireNotNull(show.config[SemanticsActions.OnClick].action).invoke())

            // Read the reopened card from a recreated activity; the choice is saved instance state.
            controller.recreate()
            val reopened = controller.get()
            val shown = reopened.semantics().mapNotNull { it.label }
            for (id in setupSteps + R.string.setup_hide) assertTrue(reopened.getString(id), reopened.getString(id) in shown)
            assertFalse(reopened.getString(R.string.setup_open_summary) in shown)
            val hide = reopened.semantics().single { it.label == reopened.getString(R.string.setup_hide) }
            assertEquals(reopened.getString(R.string.setup_expanded), hide.config.getOrNull(SemanticsProperties.StateDescription))
            // Only the role step can be marked done; the tile step waits for System UI's answer.
            assertEquals(1, reopened.descriptions().count { it == reopened.getString(R.string.setup_step_done) })
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun stepsStayOpenWhenTheRoleIsGrantedAgainInTheSameVisit() {
        val roles = shadowOf(RuntimeEnvironment.getApplication().getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            assertTrue(controller.get().getString(R.string.setup_show) in controller.get().semantics().mapNotNull { it.label })
            // The user picks another assistant, then grants SnipSearch the role again.
            roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
            controller.recreate()
            controller.get().semantics()
            roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
            controller.recreate()
            val activity = controller.get()
            val labels = activity.semantics().mapNotNull { it.label }
            for (id in setupSteps + R.string.setup_hide) assertTrue(activity.getString(id), activity.getString(id) in labels)
            assertFalse(activity.getString(R.string.setup_open_summary) in labels)
        } finally { controller.pause().stop().destroy() }
    }

    private val setupSteps = listOf(
        R.string.setup_role_title,
        R.string.settings_assistant_button,
        R.string.setup_screen_title,
        R.string.setup_screen_button,
        R.string.setup_tile_title,
        R.string.setup_tile_button,
        R.string.setup_open_title,
        R.string.setup_open_gesture,
        R.string.setup_open_home,
        R.string.setup_open_tile,
    )

    private fun SettingsActivity.descriptions(): List<String> =
        semantics().flatMap { it.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    @Test fun textProviderRadioRowSelectsAndPersistsTheChoice() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            val google = BuiltInProviders.GOOGLE.displayName
            val duckDuckGo = BuiltInProviders.DUCKDUCKGO.displayName
            val nodes = activity.semantics()
            val textGroup = nodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() ==
                    activity.getString(R.string.settings_text_provider)
            }
            assertEquals(
                activity.getString(R.string.settings_group_selected, google),
                textGroup.config.getOrNull(SemanticsProperties.StateDescription),
            )
            val rows = activity.radioRows()
            assertEquals(true, rows.getValue(google).config[SemanticsProperties.Selected])
            assertEquals(activity.getString(R.string.settings_selected), rows.getValue(google).config.getOrNull(SemanticsProperties.StateDescription))
            val row = rows.getValue(duckDuckGo)
            assertEquals(false, row.config[SemanticsProperties.Selected])
            assertEquals(activity.getString(R.string.settings_not_selected), row.config.getOrNull(SemanticsProperties.StateDescription))
            assertTrue(requireNotNull(row.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(BuiltInProviders.DUCKDUCKGO, ProviderSelectionStore(activity).textProvider)

            controller.recreate()
            val updatedActivity = controller.get()
            val updatedNodes = updatedActivity.semantics()
            val updatedGroup = updatedNodes.single {
                it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() ==
                    updatedActivity.getString(R.string.settings_text_provider)
            }
            assertEquals(
                updatedActivity.getString(R.string.settings_group_selected, duckDuckGo),
                updatedGroup.config.getOrNull(SemanticsProperties.StateDescription),
            )
            val updated = updatedActivity.radioRows()
            assertEquals(false, updated.getValue(google).config[SemanticsProperties.Selected])
            assertEquals(updatedActivity.getString(R.string.settings_not_selected), updated.getValue(google).config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals(true, updated.getValue(duckDuckGo).config[SemanticsProperties.Selected])
            assertEquals(updatedActivity.getString(R.string.settings_selected), updated.getValue(duckDuckGo).config.getOrNull(SemanticsProperties.StateDescription))
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun unavailableVisualSearchShowsTheSavedProviderWithoutRadioRows() = withVisualCapability(false) { controller ->
        val activity = controller.get()
        val labels = activity.semantics().mapNotNull { it.label }
        assertTrue(activity.getString(R.string.settings_visual_scope) in labels)
        assertFalse(activity.getString(R.string.settings_visual_scope_active) in labels)
        assertTrue(BuiltInProviders.GOOGLE_LENS.displayName in labels)
        val rows = activity.radioRows()
        for (provider in visualProviders) assertFalse(provider.id, provider.displayName in rows)
    }

    @Test fun availableVisualSearchShowsSelectableVisualProviderRows() = withVisualCapability(true) { controller ->
        val activity = controller.get()
        val labels = activity.semantics().mapNotNull { it.label }
        assertTrue(activity.getString(R.string.settings_visual_scope_active) in labels)
        assertFalse(activity.getString(R.string.settings_visual_scope) in labels)
        val rows = activity.radioRows()
        for (provider in visualProviders) assertTrue(provider.id, provider.displayName in rows)
        val lens = rows.getValue(BuiltInProviders.GOOGLE_LENS.displayName)
        val bingName = BuiltInProviders.BING_VISUAL.displayName
        val bing = rows.getValue(bingName)
        val visualGroup = activity.semantics().single {
            it.config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull() ==
                activity.getString(R.string.settings_visual_provider)
        }
        assertEquals(
            activity.getString(R.string.settings_group_selected, BuiltInProviders.GOOGLE_LENS.displayName),
            visualGroup.config.getOrNull(SemanticsProperties.StateDescription),
        )
        assertEquals(true, lens.config[SemanticsProperties.Selected])
        assertEquals(activity.getString(R.string.settings_selected), lens.config.getOrNull(SemanticsProperties.StateDescription))
        assertEquals(false, bing.config[SemanticsProperties.Selected])
        assertEquals(activity.getString(R.string.settings_not_selected), bing.config.getOrNull(SemanticsProperties.StateDescription))
        assertTrue(requireNotNull(bing.config[SemanticsActions.OnClick].action).invoke())
        assertEquals(BuiltInProviders.BING_VISUAL, ProviderSelectionStore(activity).visualProvider)
        controller.recreate()
        assertEquals(true, controller.get().radioRows().getValue(bingName).config[SemanticsProperties.Selected])
    }

    private val visualProviders = listOf(
        BuiltInProviders.GOOGLE_LENS,
        BuiltInProviders.YANDEX_IMAGES,
        BuiltInProviders.BING_VISUAL,
    )

    private fun withVisualCapability(enabled: Boolean, verify: (ActivityController<SettingsActivity>) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        val info = shadowOf(app.packageManager).getInternalMutablePackageInfo(app.packageName).applicationInfo!!
        val original = info.metaData
        try {
            info.metaData = (original?.let(::Bundle) ?: Bundle()).apply {
                if (enabled) putBoolean(ProviderSelectionStore.VISUAL_FEATURE_METADATA, true)
                else remove(ProviderSelectionStore.VISUAL_FEATURE_METADATA)
            }
            val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
            try { verify(controller) }
            finally { controller.pause().stop().destroy() }
        } finally { info.metaData = original }
    }

    @Test fun aHeldRoleIsShownFromCreateBeforeTheFirstResume() {
        val roles = shadowOf(RuntimeEnvironment.getApplication().getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).create()
        // Read in onCreate, so the first composed frame already shows the held role.
        assertTrue(controller.get().assistantEnabled)
        controller.destroy()
    }

    @Test fun roleStatusRefreshesAfterReturningFromSettings() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        val activity = controller.get()
        val manager = activity.getSystemService(RoleManager::class.java)
        val roles = shadowOf(manager)
        assertFalse(manager.isRoleAvailable(RoleManager.ROLE_ASSISTANT))
        assertFalse(activity.assistantEnabled)
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        controller.pause().resume()
        assertFalse(activity.assistantEnabled)
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        controller.pause().resume()
        assertTrue(activity.assistantEnabled)
        roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
        controller.pause().resume()
        assertFalse(activity.assistantEnabled)
        activity.openAssistantSettings()
        assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        controller.pause().stop().destroy()
    }

    private val SemanticsNode.label: String?
        get() = config.getOrNull(SemanticsProperties.Text)?.singleOrNull()?.text

    private fun SettingsActivity.radioRows(): Map<String, SemanticsNode> = semantics()
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
        .associateBy { requireNotNull(it.label) }

    private fun SettingsActivity.semantics(): List<SemanticsNode> {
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
