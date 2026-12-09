package com.snipsearch.assistant

import com.snipsearch.storage.SetupStore
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SnipQuickSettingsTileServiceTest {
    @Test fun systemUiCallbacksRecordWhetherTheTileIsInQuickSettings() {
        val store = SetupStore(RuntimeEnvironment.getApplication())
        val service = Robolectric.setupService(SnipQuickSettingsTileService::class.java)
        assertFalse(store.tileAdded)
        service.onTileAdded()
        assertTrue(store.tileAdded)
        service.onTileRemoved()
        assertFalse(store.tileAdded)
        // Listening means System UI is showing the tile, including one added before this was recorded.
        service.onStartListening()
        assertTrue(store.tileAdded)
    }
}
