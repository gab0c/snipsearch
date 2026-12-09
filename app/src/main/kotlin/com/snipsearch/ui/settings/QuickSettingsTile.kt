package com.snipsearch.ui.settings

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import androidx.annotation.StringRes
import com.snipsearch.R
import com.snipsearch.assistant.SnipQuickSettingsTileService
import com.snipsearch.storage.SetupStore

/** What the tile controls show after asking System UI to add the tile. */
internal enum class TileStatus(@StringRes val message: Int?, val canRequest: Boolean, val inQuickSettings: Boolean) {
    Idle(null, canRequest = true, inQuickSettings = false),
    Added(R.string.setup_tile_added, canRequest = false, inQuickSettings = true),
    AlreadyAdded(R.string.setup_tile_already_added, canRequest = false, inQuickSettings = true),
    AddManually(R.string.setup_tile_manual, canRequest = false, inQuickSettings = false),
}

/** Maps a [StatusBarManager.requestAddTileService] result to what the tile controls show next. */
internal fun tileStatusFor(result: Int): TileStatus = when (result) {
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> TileStatus.Added
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> TileStatus.AlreadyAdded
    // Declined, a request dialog already open, or SnipSearch left the foreground: asking again can work.
    StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED,
    StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS,
    StatusBarManager.TILE_ADD_REQUEST_ERROR_APP_NOT_IN_FOREGROUND,
    -> TileStatus.Idle
    // No status bar service, or System UI refused the component: the Quick Settings editor still works.
    else -> TileStatus.AddManually
}

/**
 * Asks System UI to offer the SnipSearch tile and reports the outcome on the main thread.
 * Where the request is unsupported it reports [TileStatus.AddManually] instead of throwing.
 * A tile System UI reports as present is remembered, so Settings stops offering it.
 */
internal fun requestQuickSettingsTile(context: Context, onStatus: (TileStatus) -> Unit) {
    val manager = context.getSystemService(StatusBarManager::class.java)
    if (manager == null) {
        onStatus(TileStatus.AddManually)
        return
    }
    try {
        manager.requestAddTileService(
            ComponentName(context, SnipQuickSettingsTileService::class.java),
            context.getString(R.string.tile_label),
            Icon.createWithResource(context, R.drawable.ic_qs_snipsearch),
            context.mainExecutor,
        ) { result ->
            val status = tileStatusFor(result)
            if (status.inQuickSettings) SetupStore(context).tileAdded = true
            onStatus(status)
        }
    } catch (_: RuntimeException) {
        onStatus(TileStatus.AddManually)
    }
}
