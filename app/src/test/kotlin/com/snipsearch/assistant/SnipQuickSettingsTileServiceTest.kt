package com.snipsearch.assistant

import android.app.role.RoleManager
import android.service.quicksettings.Tile
import com.snipsearch.R
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.settings.SetupActivity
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

    /** System UI ignores taps on an unavailable tile, which left it dead exactly when it had to offer setup. */
    @Test fun withoutTheRoleTheTileStaysTappableAndOpensSetup() {
        val app = RuntimeEnvironment.getApplication()
        val roles = shadowOf(app.getSystemService(RoleManager::class.java))
        roles.addAvailableRole(RoleManager.ROLE_ASSISTANT)
        val service = Robolectric.setupService(SnipQuickSettingsTileService::class.java)
        service.onStartListening()
        assertEquals(Tile.STATE_INACTIVE, service.qsTile.state)
        assertEquals(app.getString(R.string.tile_subtitle_needs_role), service.qsTile.subtitle)
        assertEquals(SetupActivity::class.java.name, service.tapIntent().component?.className)
        // With the role, a service Android has not started is explained by the capture activity.
        roles.addHeldRole(RoleManager.ROLE_ASSISTANT)
        assertEquals(TileCaptureActivity::class.java.name, service.tapIntent().component?.className)
    }
}
