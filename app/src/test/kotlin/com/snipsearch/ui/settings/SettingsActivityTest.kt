package com.snipsearch.ui.settings

import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.os.Looper
import android.provider.Settings
import android.service.quicksettings.TileService
import android.view.View
import android.view.ViewGroup
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import com.snipsearch.R
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.PrivacyPreferences
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretBytes
import com.snipsearch.security.SecretTestKeyBackend
import com.snipsearch.storage.DeepLKeyStore
import com.snipsearch.storage.ProviderSelectionStore
import com.snipsearch.storage.SetupStore
import com.snipsearch.storage.TranslationStore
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

    @Test fun theAssistantRowShowsAToastWhenBothLaunchesFail() {
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        val activity = controller.get()
        val application = shadowOf(activity.application)
        // The first launch opened setup.
        application.nextStartedActivity
        application.checkActivities(true)
        try {
            activity.semantics().row(R.string.settings_assistant_row).click()
            assertEquals(activity.getString(R.string.settings_assistant_unavailable), ShadowToast.getTextOfLatestToast())
            assertNull(shadowOf(activity).nextStartedActivity)
        } finally {
            application.checkActivities(false)
            controller.pause().stop().destroy()
        }
    }

    @Test fun setupOpensByItselfOnceAndACardOffersItWhileTheRoleIsMissing() {
        val app = RuntimeEnvironment.getApplication()
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val setup = SetupStore(app)
        fun launch(check: (SettingsActivity, List<SemanticsNode>) -> Unit) {
            val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
            try { check(controller.get(), controller.get().semantics()) }
            finally { controller.pause().stop().destroy() }
        }
        val card = app.getString(R.string.settings_card_button)
        launch { activity, _ ->
            assertEquals(SetupActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
        }
        // Skipped: later launches leave the user in Settings, with the card instead.
        setup.setupShown = true
        launch { activity, nodes ->
            assertNull(shadowOf(activity).nextStartedActivity)
            assertTrue(app.getString(R.string.settings_assistant_inactive) in nodes.row(R.string.settings_assistant_row).texts)
            nodes.single { card in it.texts }.click()
            assertEquals(SetupActivity::class.java.name, shadowOf(activity).nextStartedActivity.component?.className)
        }
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        launch { activity, nodes ->
            assertNull(shadowOf(activity).nextStartedActivity)
            assertFalse(nodes.any { card in it.texts })
            assertTrue(app.getString(R.string.settings_assistant_active) in nodes.row(R.string.settings_assistant_row).texts)
        }
    }

    @Test fun statusRefreshesOnResumeAndOnFocus() {
        val app = RuntimeEnvironment.getApplication()
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertFalse(activity.status!!.roleHeld)
            roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
            PrivacyPreferences(app).strict = true
            controller.pause().resume()
            assertTrue(activity.status!!.roleHeld)
            assertTrue(activity.status!!.cookiesStrict)
            // Quick Settings and the assistant page can close without pausing Settings.
            roles.removeHeldRole(RoleManager.ROLE_ASSISTANT)
            SetupStore(app).tileAdded = true
            activity.onWindowFocusChanged(true)
            assertFalse(activity.status!!.roleHeld)
            assertTrue(activity.status!!.tileAdded)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun everyRowOpensItsPage() {
        val pages = mapOf(
            R.string.settings_setup_row to SetupActivity::class.java,
            R.string.packs_title to TranslationLanguagesActivity::class.java,
            R.string.deepl_key_row to DeepLActivity::class.java,
            R.string.privacy_title to PrivacySettingsActivity::class.java,
            R.string.help_title to HelpActivity::class.java,
            R.string.practice_title to PracticeActivity::class.java,
            R.string.about_title to AboutActivity::class.java,
        )
        SetupStore(RuntimeEnvironment.getApplication()).setupShown = true
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            val nodes = controller.get().semantics()
            for ((row, page) in pages) {
                nodes.row(row).click()
                assertEquals(page.name, shadowOf(controller.get()).nextStartedActivity.component?.className)
            }
            nodes.row(R.string.settings_assistant_row).click()
            assertEquals(Settings.ACTION_VOICE_INPUT_SETTINGS, shadowOf(controller.get()).nextStartedActivity.action)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun googleTranslateConsentCanBeWithdrawnButNotGiven() {
        val app = RuntimeEnvironment.getApplication()
        val ask = app.getString(R.string.settings_consent_withdraw_label, "Google Translate")
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            assertFalse(controller.get().semantics().any { it.description == ask })
            TranslationStore(app).confirm("google")
            controller.recreate()
            controller.get().semantics().single { it.description == ask }.click()
            assertFalse(TranslationStore(app).confirmed("google"))
            controller.recreate()
            val nodes = controller.get().semantics()
            assertFalse(nodes.any { it.description == ask })
            assertTrue(app.getString(R.string.settings_consent_asks, "Google Translate") in nodes.row(R.string.translate_google).texts)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun holdingTheTileOpensSettingsEvenBeforeSetupWasShown() {
        val app = RuntimeEnvironment.getApplication()
        val hold = Intent(TileService.ACTION_QS_TILE_PREFERENCES).setPackage(app.packageName)
        val target = app.packageManager.resolveActivity(hold, 0)!!.activityInfo
        assertEquals(SettingsActivity::class.java.name, target.name)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java, hold).create()
        try { assertNull(shadowOf(controller.get()).nextStartedActivity) }
        finally { controller.destroy() }
    }

    @Test fun theTileRowOffersTheTileUntilItIsInQuickSettings() {
        val app = RuntimeEnvironment.getApplication()
        val add = app.getString(R.string.setup_tile_button)
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            assertTrue(controller.get().semantics().any { add in it.texts })
            SetupStore(app).tileAdded = true
            controller.recreate()
            val nodes = controller.get().semantics()
            assertFalse(nodes.any { add in it.texts })
            assertTrue(app.getString(R.string.settings_tile_added) in nodes.row(R.string.settings_tile_row).texts)
        } finally { controller.pause().stop().destroy() }
    }

    @Test fun deepLKeyRowFollowsSavedKeyAndShowsDeepLConsentWhenAdded() {
        val app = RuntimeEnvironment.getApplication()
        val cipher = KeystoreSecretCipher(
            SecretTestKeyBackend(),
            strongBoxAvailable = { false },
        )
        val keys = DeepLKeyStore(app, cipher)
        val askDeepL = app.getString(R.string.settings_consent_withdraw_label, "DeepL")
        SetupStore(app).setupShown = true
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup().visible()
        try {
            var nodes = controller.get().semantics()
            assertTrue(app.getString(R.string.deepl_key_not_added) in nodes.row(R.string.deepl_key_row).texts)
            assertFalse(nodes.any { it.description == askDeepL })

            SecretBytes.adopt("test-key:fx".toByteArray()).use { keys.save(it) }
            TranslationStore(app).confirm("deepl")
            controller.recreate()
            nodes = controller.get().semantics()
            assertTrue(controller.get().status!!.deepLKeySaved)
            assertTrue(app.getString(R.string.deepl_key_added) in nodes.row(R.string.deepl_key_row).texts)
            assertTrue(nodes.any { it.description == askDeepL })

            nodes.single { it.description == askDeepL }.click()
            assertFalse(TranslationStore(app).confirmed("deepl"))
        } finally {
            keys.remove()
            controller.pause().stop().destroy()
        }
    }

    @Test fun anEngineRowNamesTheChoiceAndOpensToChangeIt() = withVisualCapability(true) { controller ->
        for ((title, names) in mapOf(
            R.string.settings_text_provider to (BuiltInProviders.GOOGLE.displayName to BuiltInProviders.DUCKDUCKGO.displayName),
            R.string.settings_visual_provider to (BuiltInProviders.GOOGLE_LENS.displayName to BuiltInProviders.BING_VISUAL.displayName),
        )) {
            val (current, other) = names
            val app = RuntimeEnvironment.getApplication()
            val row = controller.get().semantics().row(title)
            assertTrue(current in row.texts)
            assertFalse(other in controller.get().radioRows())
            row.click()
            controller.recreate()

            val rows = controller.get().radioRows()
            val group = controller.get().semantics().single { it.description == app.getString(title) }
            assertEquals(app.getString(R.string.settings_group_selected, current), group.config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals(true, rows.getValue(current).config[SemanticsProperties.Selected])
            assertEquals(app.getString(R.string.settings_selected), rows.getValue(current).config.getOrNull(SemanticsProperties.StateDescription))
            assertEquals(false, rows.getValue(other).config[SemanticsProperties.Selected])
            assertEquals(app.getString(R.string.settings_not_selected), rows.getValue(other).config.getOrNull(SemanticsProperties.StateDescription))
            rows.getValue(other).click()
            controller.recreate()

            assertEquals(true, controller.get().radioRows().getValue(other).config[SemanticsProperties.Selected])
            assertTrue(other in controller.get().semantics().row(title).texts)
        }
        val saved = ProviderSelectionStore(controller.get())
        assertEquals(BuiltInProviders.DUCKDUCKGO, saved.textProvider)
        assertEquals(BuiltInProviders.BING_VISUAL, saved.visualProvider)
    }

    @Test fun withoutVisualSearchTheRowSaysSo() = withVisualCapability(false) { controller ->
        val app = RuntimeEnvironment.getApplication()
        val row = controller.get().semantics().row(R.string.settings_visual_provider)
        assertTrue(app.getString(R.string.settings_visual_scope) in row.texts)
        assertFalse(SemanticsActions.OnClick in row.config)
    }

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

    private val SemanticsNode.texts: List<String>
        get() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    private fun SemanticsNode.click() = assertTrue(requireNotNull(config[SemanticsActions.OnClick].action).invoke())

    /** A row's title comes first, then its current value. */
    private fun List<SemanticsNode>.row(title: Int): SemanticsNode {
        val text = RuntimeEnvironment.getApplication().getString(title)
        return single { it.texts.size > 1 && it.texts.first() == text }
    }

    private fun SettingsActivity.radioRows(): Map<String, SemanticsNode> = semantics()
        .filter { it.config.getOrNull(SemanticsProperties.Role) == Role.RadioButton }
        .associateBy { it.texts.single() }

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
