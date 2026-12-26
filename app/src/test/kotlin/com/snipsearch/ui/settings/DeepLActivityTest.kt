package com.snipsearch.ui.settings

import android.content.Context
import android.os.Bundle
import android.os.Looper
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
import com.snipsearch.search.DeepLKeyCheck
import com.snipsearch.security.KeystoreSecretCipher
import com.snipsearch.security.SecretTestKeyBackend
import com.snipsearch.storage.DeepLKeyStore
import com.snipsearch.storage.TranslationStore
import java.time.Duration
import kotlinx.coroutines.runBlocking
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

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class DeepLActivityTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private lateinit var store: DeepLKeyStore
    private var nextCheck: suspend (String) -> DeepLKeyCheck = { DeepLKeyCheck.Accepted }
    private var online = true

    @Before fun install() {
        app.getSharedPreferences("translation_keys", Context.MODE_PRIVATE).edit().clear().commit()
        app.getSharedPreferences("translation", Context.MODE_PRIVATE).edit().clear().commit()
        val cipher = KeystoreSecretCipher(SecretTestKeyBackend(), strongBoxAvailable = { false })
        store = DeepLKeyStore(app, cipher)
        DeepLActivity.keyStoreFactory = { store }
        DeepLActivity.onlineCheck = { online }
        DeepLActivity.checkKey = { nextCheck(it) }
    }

    @After fun restore() {
        DeepLActivity.keyStoreFactory = { DeepLKeyStore(it) }
        DeepLActivity.onlineCheck = { com.snipsearch.search.UploadNetworkCheck.hasInternetCapability(it) }
        DeepLActivity.checkKey = { com.snipsearch.search.checkDeepLKey(it) }
    }

    @Test fun rejectedAcceptedQuotaAndRemovalBehaveCorrectlyAndDraftNeverPersistsInSavedState() {
        val controller = Robolectric.buildActivity(DeepLActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            var nodes = activity.semantics()
            assertTrue(nodes.any { activity.getString(R.string.deepl_check_save) in it.texts })

            // Draft is never saved into Bundle on recreation.
            activity.editDraft("secret-draft-key:fx")
            activity.semantics()
            val outState = Bundle()
            controller.saveInstanceState(outState)
            assertFalse(outState.toString().contains("secret-draft-key"))
            assertTrue(outState.keySet().none { outState.get(it)?.toString()?.contains("secret-draft-key") == true })
            controller.recreate()
            assertEquals("", controller.get().draft)

            // Offline skips checkKey and saves nothing.
            online = false
            var checks = 0
            nextCheck = { checks++; DeepLKeyCheck.Accepted }
            controller.get().editDraft("valid-key:fx")
            runBlocking { controller.get().submitDraft() }
            assertEquals(0, checks)
            assertFalse(store.saved)
            assertEquals(activity.getString(R.string.translate_offline, "DeepL"), controller.get().status)

            // Rejected key is not saved.
            online = true
            nextCheck = { DeepLKeyCheck.Rejected }
            runBlocking { controller.get().submitDraft() }
            assertFalse(store.saved)
            assertEquals(activity.getString(R.string.deepl_check_rejected), controller.get().status)

            // Accepted key saves, clears draft, and removes cleanly.
            controller.get().editDraft("accepted-key:fx")
            nextCheck = { DeepLKeyCheck.Accepted }
            runBlocking { controller.get().submitDraft() }
            assertTrue(store.saved)
            assertEquals("", controller.get().draft)
            assertNull(controller.get().status)
            controller.get().removeSavedKey()
            assertFalse(store.saved)

            // QuotaUsed saves and explains quota is used up.
            controller.get().editDraft("quota-key:fx")
            nextCheck = { DeepLKeyCheck.QuotaUsed }
            runBlocking { controller.get().submitDraft() }
            assertTrue(store.saved)
            assertEquals("", controller.get().draft)
            assertEquals(activity.getString(R.string.deepl_quota_saved), controller.get().status)
            controller.recreate()
            nodes = controller.get().semantics()
            assertTrue(nodes.any { controller.get().getString(R.string.deepl_key_added) in it.texts })
            assertTrue(nodes.any { controller.get().getString(R.string.deepl_remove) in it.texts })

            // Remove deletes the key and withdraws consent.
            TranslationStore(app).confirm("deepl")
            nodes.single { controller.get().getString(R.string.deepl_remove) in it.texts }.click()
            assertFalse(store.saved)
            assertFalse(TranslationStore(app).confirmed("deepl"))
            assertNull(controller.get().status)
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private val SemanticsNode.texts: List<String>
        get() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private fun SemanticsNode.click() = assertTrue(requireNotNull(config[SemanticsActions.OnClick].action).invoke())

    private fun DeepLActivity.semantics(): List<SemanticsNode> {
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
