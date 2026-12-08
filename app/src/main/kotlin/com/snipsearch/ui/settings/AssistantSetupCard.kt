package com.snipsearch.ui.settings

import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedCard
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.assistant.SnipQuickSettingsTileService

/**
 * First-run steps at the top of Settings: the assistant role, the system's screen content
 * switches, the Quick Settings tile, and the ways to open SnipSearch.
 *
 * The steps show while the role is missing. They stay open for the rest of a visit in which
 * the role was missing, so the remaining steps stay in view after the user grants it; later
 * visits start with a short summary that can reopen them. Nothing is stored.
 */
@Composable
internal fun AssistantSetupCard(
    roleHeld: Boolean,
    onOpenAssistantSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    var openWhileHeld by rememberSaveable { mutableStateOf(!roleHeld) }
    // Granting the role later in this visit keeps the remaining steps in view.
    SideEffect { if (!roleHeld) openWhileHeld = true }
    var tile by rememberSaveable { mutableStateOf(TileStatus.Idle) }
    OutlinedCard(modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(
                stringResource(R.string.setup_title),
                Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
            )
            Text(
                stringResource(if (roleHeld) R.string.settings_assistant_active else R.string.settings_assistant_inactive),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (roleHeld && !openWhileHeld) {
                Text(stringResource(R.string.setup_open_summary))
            } else {
                SetupStep(R.string.setup_role_title, done = roleHeld) {
                    Text(stringResource(R.string.setup_role_body))
                    Button(
                        onClick = onOpenAssistantSettings,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) { Text(stringResource(R.string.settings_assistant_button)) }
                }
                SetupStep(R.string.setup_screen_title) {
                    Text(stringResource(R.string.setup_screen_body))
                    OutlinedButton(
                        onClick = onOpenAssistantSettings,
                        modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                    ) { Text(stringResource(R.string.setup_screen_button)) }
                }
                SetupStep(R.string.setup_tile_title, done = tile.inQuickSettings) {
                    Text(stringResource(R.string.setup_tile_body))
                    tile.message?.let {
                        Text(stringResource(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    }
                    if (tile.canRequest) {
                        OutlinedButton(
                            onClick = { requestQuickSettingsTile(context) { tile = it } },
                            modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text(stringResource(R.string.setup_tile_button))
                        }
                    }
                }
                SetupStep(R.string.setup_open_title) {
                    Bullet(R.string.setup_open_gesture)
                    Bullet(R.string.setup_open_home)
                    Bullet(R.string.setup_open_tile)
                    Text(stringResource(R.string.setup_open_gesture_off), style = MaterialTheme.typography.bodySmall)
                }
            }
            if (roleHeld) {
                val toggleState = stringResource(if (openWhileHeld) R.string.setup_expanded else R.string.setup_collapsed)
                TextButton(
                    onClick = { openWhileHeld = !openWhileHeld },
                    modifier = Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { stateDescription = toggleState },
                ) {
                    Text(stringResource(if (openWhileHeld) R.string.setup_hide else R.string.setup_show))
                }
            }
        }
    }
}

@Composable
private fun SetupStep(@StringRes title: Int, done: Boolean = false, content: @Composable ColumnScope.() -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(title),
                // Not filled, so the check stays beside the title in a wide window.
                Modifier.weight(1f, fill = false).semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
            )
            if (done) {
                Icon(
                    painterResource(R.drawable.ic_check),
                    stringResource(R.string.setup_step_done),
                    Modifier.padding(start = 8.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        content()
    }
}

@Composable
private fun Bullet(@StringRes text: Int) {
    Row {
        Text(
            stringResource(R.string.setup_bullet),
            Modifier.alignByBaseline().padding(end = 8.dp).clearAndSetSemantics {},
        )
        Text(stringResource(text), Modifier.weight(1f).alignByBaseline())
    }
}

/** What the tile step shows after asking System UI to add the tile. */
internal enum class TileStatus(@StringRes val message: Int?, val canRequest: Boolean, val inQuickSettings: Boolean) {
    Idle(null, canRequest = true, inQuickSettings = false),
    Added(R.string.setup_tile_added, canRequest = false, inQuickSettings = true),
    AlreadyAdded(R.string.setup_tile_already_added, canRequest = false, inQuickSettings = true),
    AddManually(R.string.setup_tile_manual, canRequest = false, inQuickSettings = false),
}

/** Maps a [StatusBarManager.requestAddTileService] result to what the tile step shows next. */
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
        ) { result -> onStatus(tileStatusFor(result)) }
    } catch (_: RuntimeException) {
        onStatus(TileStatus.AddManually)
    }
}
