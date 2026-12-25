package com.snipsearch.ui.settings

import android.content.Context
import com.snipsearch.search.CookieSessionManager
import com.snipsearch.search.PrivacyPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class PrivacySettingsModelTest {
    private val context = RuntimeEnvironment.getApplication()
    private lateinit var prefs: PrivacyPreferences
    private var policyChanges = 0

    @Before fun reset() {
        context.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE).edit().clear().commit()
        prefs = PrivacyPreferences(context)
        policyChanges = 0
    }

    private fun model(draft: String? = null) = PrivacySettingsModel(prefs, { policyChanges++ }, draft)

    @Test fun partialKeystrokesNeverChangeThePolicyAndAValidChangeAppliesOnce() {
        val model = model()
        assertEquals("30", model.draft)
        assertTrue(model.isSaved)
        assertFalse(model.canApply)
        assertFalse(model.applyTimeout())

        for (text in listOf("", "4", "45")) model.edit(text)
        assertEquals(0, policyChanges)
        assertEquals(30, prefs.idleMinutes)
        assertFalse(model.isSaved)
        assertTrue(model.canApply)

        assertTrue(model.applyTimeout())
        assertEquals(1, policyChanges)
        assertEquals(45, prefs.idleMinutes)
        assertEquals(45, model.savedMinutes)
        assertTrue(model.isSaved)
        assertFalse(model.canApply)
        // A repeated tap or IME action does not apply again.
        assertFalse(model.applyTimeout())
        assertEquals(1, policyChanges)

        // An unchanged value written differently is already saved and is not reapplied.
        model.edit("045")
        assertTrue(model.isSaved)
        assertFalse(model.applyTimeout())
        assertEquals(1, policyChanges)
    }

    @Test fun invalidDraftsCannotBeAppliedAndAreNeverTurnedIntoAnotherNumber() {
        val model = model()
        for (text in listOf("", "0", "1441", "10000", "99999999999999", "-5", "-1a2", "4.5", "1,440", "30 min", "½")) {
            model.edit(text)
            assertEquals(text, model.draft)
            assertFalse(text, model.canApply)
            assertFalse(text, model.applyTimeout())
        }
        // Cutting a long paste short must not leave a valid number behind.
        model.edit("0".repeat(30) + "45" + "000")
        assertFalse(model.canApply)
        assertEquals(0, policyChanges)
        assertEquals(30, prefs.idleMinutes)
        // Pasted spaces and direction marks are harmless, and every script's digits count.
        for ((text, minutes) in listOf("1" to 1, "1440" to 1440, " 45\u00a0" to 45, "\u200f٩٠" to 90, "१२०" to 120, "１５" to 15)) {
            model.edit(text)
            assertTrue(text, model.applyTimeout())
            assertEquals(minutes, prefs.idleMinutes)
        }
    }

    @Test fun strictSavesImmediatelyDiscardsTheDraftAndKeepsTheLastAppliedTimeout() {
        val model = model()
        model.edit("90")
        assertTrue(model.applyTimeout())
        model.edit("")            // invalid
        model.changeStrict(true)     // never blocked by the invalid draft
        assertTrue(model.strict)
        assertTrue(prefs.strict)
        assertEquals(2, policyChanges)
        assertEquals("90", model.draft)
        assertFalse(model.canApply)
        model.edit("15")
        assertFalse("Strict has no timeout to apply", model.applyTimeout())
        model.changeStrict(true)     // no change, no policy refresh
        assertEquals(2, policyChanges)

        model.changeStrict(false)
        assertFalse(prefs.strict)
        assertEquals(3, policyChanges)
        assertEquals("90", model.draft)
        assertTrue(model.isSaved)
        assertEquals(90, prefs.idleMinutes)
    }

    @Test fun settingsSurviveARelaunchAndARestoredDraftStaysUnapplied() {
        model().apply { edit("120"); applyTimeout(); changeStrict(true) }
        val relaunched = model()
        assertTrue(relaunched.strict)
        assertEquals(120, relaunched.savedMinutes)
        relaunched.changeStrict(false)
        assertEquals("120", relaunched.draft)

        val restored = model(draft = "7")
        assertEquals("7", restored.draft)
        assertTrue(restored.canApply)
        assertEquals(120, prefs.idleMinutes)
    }

    @Test fun modeChangesAndAppliedTimeoutsDriveTheRealCookiePolicy() {
        var now = 10_000_000L
        var removals = 0
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { removals++; done() }
            override fun seed(origin: String, done: (Boolean) -> Unit) = done(true)
            override fun clearStorage() = Unit
        }, { prefs.strict }, { prefs.idleMinutes * 60_000L }, { now - 10 * 60_000L }, {}, { now })
        val model = PrivacySettingsModel(prefs, manager::refreshPolicy)

        model.edit("4")                // keystrokes toward 45: nothing changes
        model.edit("45")
        assertEquals(0, removals)
        model.applyTimeout()           // longer limit; the last use 10 minutes ago is still fresh
        assertEquals(0, removals)
        model.edit("5")
        model.applyTimeout()           // the last use is past the new 5 minute limit
        assertEquals(1, removals)

        now += 1_000
        model.changeStrict(true)
        assertEquals(2, removals)
        model.changeStrict(false)
        assertEquals(3, removals)
        assertEquals(5, prefs.idleMinutes)
    }
}
