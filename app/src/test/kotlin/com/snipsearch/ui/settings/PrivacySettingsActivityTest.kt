package com.snipsearch.ui.settings

import android.content.Context
import android.os.Looper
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
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.PrivacyPreferences
import com.snipsearch.runLastComposeFrame
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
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
class PrivacySettingsActivityTest {
    private val context = RuntimeEnvironment.getApplication()
    private var removals = 0

    @Before fun install() {
        context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit().clear().commit()
        val prefs = PrivacyPreferences(context)
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { removals++; done() }
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() = Unit
        }, { prefs.strict }, { prefs.idleMinutes * 60_000L }, { 1L }, {}, { 2L })
        PrivacySettingsActivity.cookieSessions = { manager }
    }

    @After fun restore() {
        PrivacySettingsActivity.cookieSessions = CookieSessionManager::get
        runLastComposeFrame()
    }

    /**
     * Compose's frame clock is process-wide and stalls after earlier Robolectric sandboxes, so a
     * mounted screen may not recompose in the full suite. Every UI check therefore reads a freshly
     * created activity: settings come from preferences and an unapplied draft from saved state.
     */
    @Test fun privacyScreenAppliesChangesWithoutASaveButton() {
        val controller = Robolectric.buildActivity(PrivacySettingsActivity::class.java).setup().visible()
        fun fresh(): Pair<PrivacySettingsActivity, List<SemanticsNode>> {
            controller.recreate()
            return controller.get().let { it to it.semantics() }
        }
        try {
            var activity = controller.get()
            val saved = activity.getString(R.string.privacy_ttl_saved)
            val apply = activity.getString(R.string.privacy_ttl_apply)
            val prefs = { PrivacyPreferences(controller.get()) }
            var nodes = activity.semantics()
            val title = nodes.single { it.texts.contains(activity.getString(R.string.privacy_title)) }
            assertTrue(SemanticsProperties.Heading in title.config)
            for (heading in listOf(R.string.privacy_between_searches, R.string.privacy_clear_heading)) {
                assertTrue(SemanticsProperties.Heading in nodes.single { it.texts == listOf(activity.getString(heading)) }.config)
            }
            // The default comes first and is explained beside its radio button, with its time under it.
            val order = nodes.flatMap { it.texts }
            val inOrder = listOf(
                R.string.privacy_intro, R.string.privacy_switch_clears, R.string.privacy_keep, R.string.privacy_keep_body, R.string.privacy_ttl,
                R.string.privacy_strict, R.string.privacy_strict_body, R.string.privacy_clear_body, R.string.privacy_clear_session,
            ).map { order.indexOf(activity.getString(it)) }
            assertEquals(inOrder.sorted(), inOrder)
            assertFalse(-1 in inOrder)
            assertEquals(true, nodes.keepRow().config[SemanticsProperties.Selected])
            assertEquals(activity.getString(R.string.settings_selected), nodes.keepRow().config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals(false, nodes.strictRow().config[SemanticsProperties.Selected])
            assertEquals(activity.getString(R.string.settings_not_selected), nodes.strictRow().config.getOrNull(SemanticsProperties.StateDescription))
            assertTrue(nodes.field()!!.texts.contains(activity.getString(R.string.privacy_ttl_short)))
            assertTrue(nodes.any {
                it.config.getOrNull(SemanticsProperties.LiveRegion) == LiveRegionMode.Polite &&
                    it.texts.contains(activity.resources.getQuantityString(R.plurals.privacy_ttl_saved_minutes, 30, 30))
            })
            assertFalse(nodes.any { node -> node.texts.any { "Save" in it && "Saved" !in it } })
            assertEquals("30", nodes.field()!!.editable)
            assertTrue(nodes.any { it.description == saved })
            assertEquals(activity.resources.getQuantityString(R.plurals.privacy_ttl_saved_minutes, 30, 30),
                nodes.field()!!.texts.last())

            // Keystrokes only edit the draft, which survives recreation without being applied.
            for (text in listOf("4", "45")) activity.type(text)
            assertEquals(30, prefs().idleMinutes)
            assertEquals(0, removals)
            fresh().let { activity = it.first; nodes = it.second }
            assertEquals("45", nodes.field()!!.editable)
            assertEquals(activity.getString(R.string.privacy_ttl_unsaved), nodes.field()!!.texts.last())
            assertEquals(30, prefs().idleMinutes)
            val checkmark = nodes.single { it.description == apply && SemanticsActions.OnClick in it.config }
            assertFalse(SemanticsProperties.Disabled in checkmark.config)
            assertTrue(checkmark.act(SemanticsActions.OnClick))
            assertEquals(45, prefs().idleMinutes)

            fresh().let { activity = it.first; nodes = it.second }
            assertEquals("45", nodes.field()!!.editable)
            assertTrue(nodes.any { it.description == saved })
            assertFalse(nodes.any { it.description == apply && SemanticsActions.OnClick in it.config &&
                SemanticsProperties.Disabled !in it.config })

            // An invalid draft disables the checkmark but never blocks choosing Clear every time.
            activity.type("0")
            fresh().let { activity = it.first; nodes = it.second }
            assertEquals(activity.getString(R.string.privacy_ttl_invalid), nodes.field()!!.texts.last())
            assertTrue(SemanticsProperties.Error in nodes.field()!!.config)
            assertTrue(SemanticsProperties.Disabled in nodes.single { it.description == apply }.config)
            assertTrue(nodes.strictRow().act(SemanticsActions.OnClick))
            assertTrue(prefs().strict)
            assertEquals(1, removals)

            fresh().let { activity = it.first; nodes = it.second }
            assertNull("Clear every time hides the timeout", nodes.field())
            assertEquals(true, nodes.strictRow().config[SemanticsProperties.Selected])
            assertEquals(activity.getString(R.string.settings_selected), nodes.strictRow().config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals(false, nodes.keepRow().config[SemanticsProperties.Selected])
            assertTrue(nodes.keepRow().act(SemanticsActions.OnClick))
            assertFalse(prefs().strict)
            assertEquals(2, removals)

            // Keep for a while returns with the last applied timeout, not the discarded draft.
            fresh().let { activity = it.first; nodes = it.second }
            assertEquals("45", nodes.field()!!.editable)
            assertTrue(nodes.any { it.description == saved })
            assertTrue(nodes.any { node -> node.texts.contains(activity.getString(R.string.privacy_clear_session)) &&
                SemanticsActions.OnClick in node.config })
            assertEquals(45, prefs().idleMinutes)
        } finally { controller.pause().stop().destroy() }
    }

    private val SemanticsNode.texts: List<String>
        get() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()
    private val SemanticsNode.editable: String?
        get() = config.getOrNull(SemanticsProperties.EditableText)?.text

    private fun List<SemanticsNode>.field(): SemanticsNode? = singleOrNull { SemanticsActions.SetText in it.config }
    private fun List<SemanticsNode>.radioRow(label: Int): SemanticsNode = single {
        it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton &&
            it.texts.firstOrNull() == RuntimeEnvironment.getApplication().getString(label)
    }
    private fun List<SemanticsNode>.keepRow() = radioRow(R.string.privacy_keep)
    private fun List<SemanticsNode>.strictRow() = radioRow(R.string.privacy_strict)

    private fun SemanticsNode.act(action: androidx.compose.ui.semantics.SemanticsPropertyKey<androidx.compose.ui.semantics.AccessibilityAction<() -> Boolean>>): Boolean =
        requireNotNull(config[action].action).invoke()

    /** Robolectric does not deliver IME edits, so type through the field's own change handler. */
    private fun PrivacySettingsActivity.type(text: String): Boolean {
        assertTrue(SemanticsActions.SetText in semantics().field()!!.config)
        model.edit(text)
        return true
    }


    private fun PrivacySettingsActivity.semantics(): List<SemanticsNode> {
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
