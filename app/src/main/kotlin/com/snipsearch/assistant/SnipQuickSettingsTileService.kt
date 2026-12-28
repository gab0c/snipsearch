package com.snipsearch.assistant

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Intent
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.service.voice.VoiceInteractionService
import androidx.annotation.VisibleForTesting
import com.snipsearch.R
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.settings.SetupActivity
import com.snipsearch.ui.settings.isAssistantRoleHeld

/**
 * Opens the overlay when SnipSearch is the assistant, and setup when it is not. Holding the tile
 * opens Settings, through SettingsActivity's QS_TILE_PREFERENCES filter.
 *
 * The tap starts [TileCaptureActivity] so this UID is in the foreground before the
 * session asks for a screenshot. Android 17 drops that screenshot when the assistant
 * starts a session from the background.
 */
class SnipQuickSettingsTileService : TileService() {
    // Settings offers the tile until System UI reports it in Quick Settings.
    override fun onTileAdded() {
        super.onTileAdded()
        SetupStore(this).tileAdded = true
    }

    override fun onTileRemoved() {
        super.onTileRemoved()
        SetupStore(this).tileAdded = false
    }

    override fun onStartListening() {
        super.onStartListening()
        // Also covers a tile added before SnipSearch recorded it.
        SetupStore(this).tileAdded = true
        val tile = qsTile ?: return
        // Always tappable: System UI drops taps on a tile that is STATE_UNAVAILABLE.
        tile.state = Tile.STATE_INACTIVE
        tile.subtitle = getString(
            if (isAssistantActive()) R.string.tile_subtitle_ready else R.string.tile_subtitle_needs_role,
        )
        tile.updateTile()
    }

    override fun onClick() {
        super.onClick()
        startActivityAndCollapse(
            PendingIntent.getActivity(this, 0, tapIntent(), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE),
        )
    }

    /**
     * Android offers no direct request for the assistant role, so setup shows the way. With the role
     * but no running service, [TileCaptureActivity] says what to do.
     */
    @VisibleForTesting
    internal fun tapIntent(): Intent =
        if (isAssistantActive() || isAssistantRoleHeld()) {
            Intent(this, TileCaptureActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
        } else {
            Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun isAssistantActive(): Boolean {
        return VoiceInteractionService.isActiveService(
            this,
            ComponentName(this, SnipVoiceInteractionService::class.java),
        )
    }
}
