package com.snipsearch.ui.settings

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.graphics.drawable.Icon
import android.os.Looper
import com.snipsearch.assistant.SnipQuickSettingsTileService
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.annotation.LooperMode
import java.util.concurrent.Executor
import java.util.function.Consumer

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(shadows = [AssistantSetupCardTest.TileRequestShadow::class])
class AssistantSetupCardTest {
    private val context: Context = RuntimeEnvironment.getApplication()

    @After fun reset() {
        TileRequestShadow.answer = null
        TileRequestShadow.requests.clear()
    }

    @Test fun everyTileRequestResultMapsToAStatus() {
        val expected = mapOf(
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED to TileStatus.Added,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED to TileStatus.AlreadyAdded,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED to TileStatus.Idle,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS to TileStatus.Idle,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND to TileStatus.Idle,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_MISMATCHED_PACKAGE to TileStatus.AddManually,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_BAD_COMPONENT to TileStatus.AddManually,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_NO_STATUS_BAR_SERVICE to TileStatus.AddManually,
            -1 to TileStatus.AddManually,
        )
        for ((result, status) in expected) assertEquals("result $result", status, tileStatusFor(result))
    }

    @Test fun statusesOfferTheButtonOnlyWhileAskingAgainCanHelp() {
        assertEquals(listOf(TileStatus.Idle), TileStatus.entries.filter { it.canRequest })
        assertEquals(listOf(TileStatus.Added, TileStatus.AlreadyAdded), TileStatus.entries.filter { it.inQuickSettings })
        for (status in TileStatus.entries) assertEquals(status.name, status == TileStatus.Idle, status.message == null)
    }

    @Test fun theRequestNamesTheSnipSearchTileAndReportsOnTheMainThread() {
        for ((result, status) in listOf(
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED to TileStatus.Added,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED to TileStatus.AlreadyAdded,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED to TileStatus.Idle,
        )) {
            TileRequestShadow.answer = result
            val reported = mutableListOf<TileStatus>()
            requestQuickSettingsTile(context) { reported += it }
            assertTrue("reported before the main thread ran", reported.isEmpty())
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(listOf(status), reported)
        }
        val tile = ComponentName(context, SnipQuickSettingsTileService::class.java)
        assertEquals(List(3) { tile to "SnipSearch" }, TileRequestShadow.requests)
    }

    @Test fun aRefusedRequestFallsBackToManualStepsWithoutThrowing() {
        TileRequestShadow.answer = null
        val reported = mutableListOf<TileStatus>()
        requestQuickSettingsTile(context) { reported += it }
        assertEquals(listOf(TileStatus.AddManually), reported)
    }

    @Test fun aMissingStatusBarServiceFallsBackToManualSteps() {
        val noStatusBar = object : ContextWrapper(context) {
            override fun getSystemService(name: String): Any? =
                if (name == Context.STATUS_BAR_SERVICE) null else super.getSystemService(name)
        }
        val reported = mutableListOf<TileStatus>()
        requestQuickSettingsTile(noStatusBar) { reported += it }
        assertEquals(listOf(TileStatus.AddManually), reported)
        assertTrue(TileRequestShadow.requests.isEmpty())
    }

    /** Stands in for System UI: answers with [answer], or refuses when it is null. */
    @Implements(StatusBarManager::class)
    class TileRequestShadow {
        @Implementation
        fun requestAddTileService(
            component: ComponentName,
            label: CharSequence,
            @Suppress("UNUSED_PARAMETER") icon: Icon,
            executor: Executor,
            callback: Consumer<Int>,
        ) {
            requests += component to label.toString()
            val result = answer ?: throw IllegalStateException("System UI refused the request")
            executor.execute { callback.accept(result) }
        }

        companion object {
            var answer: Int? = null
            val requests = mutableListOf<Pair<ComponentName, String>>()
        }
    }
}
