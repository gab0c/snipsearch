package com.snipsearch.ui.settings

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.snipsearch.R
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.theme.SnipTheme

/**
 * A made-up page to open SnipSearch over for real: a paragraph, a picture and a QR code, each with
 * the gestures to try on it. The steps stay readable in the frozen screen behind the overlay.
 */
class PracticeActivity : ComponentActivity() {
    private var roleHeld by mutableStateOf(false)
    private var guide by mutableStateOf(OpenGuide(SetupTrigger.Tile))
    private var tileAdded by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        refresh()
        setContent {
            SnipTheme {
                SettingsPage(stringResource(R.string.practice_title), onBack = ::finish) {
                    Column(Modifier.padding(horizontal = 24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                        if (roleHeld) {
                            Text(stringResource(R.string.practice_open))
                            Text(stringResource(guide.trigger.instruction), style = MaterialTheme.typography.titleMedium)
                            // Nothing says whether that shortcut is on, so name the way to turn it on and the tile.
                            val tile = when {
                                !tileAdded -> R.string.setup_tile_manual
                                guide.trigger != SetupTrigger.Tile -> R.string.setup_open_tile
                                else -> null
                            }
                            for (other in listOfNotNull(tile, guide.hint)) {
                                Text(stringResource(other), style = MaterialTheme.typography.bodySmall)
                            }
                        } else {
                            Text(stringResource(R.string.practice_open_first))
                            Button(
                                onClick = { startActivity(Intent(this@PracticeActivity, SetupActivity::class.java)) },
                                Modifier.defaultMinSize(minHeight = 48.dp),
                            ) { Text(stringResource(R.string.settings_card_button)) }
                        }
                        PracticePage()
                        Text(
                            stringResource(R.string.practice_privacy),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
    }

    private fun refresh() {
        roleHeld = isAssistantRoleHeld()
        guide = readOpenGuide()
        tileAdded = SetupStore(this).tileAdded
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // Quick Settings, where the tile is added, can close without pausing this activity.
        if (hasFocus) refresh()
    }
}

@Composable
private fun PracticePage() {
    Text(stringResource(R.string.practice_text), style = MaterialTheme.typography.titleLarge)
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Step(R.string.practice_step_tap)
        Step(R.string.practice_step_copy)
        Step(R.string.practice_step_search)
    }
    // Narrower than the text in landscape, where a full-width pair would not fit on screen.
    Row(Modifier.widthIn(max = 400.dp), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Image(
                painterResource(R.drawable.practice_picture),
                stringResource(R.string.practice_picture),
                Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)),
                contentScale = ContentScale.Crop,
            )
            Step(R.string.practice_step_picture)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            QrCode(PRACTICE_LINK, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
            Step(R.string.practice_step_code)
        }
    }
}

@Composable
private fun Step(@StringRes text: Int) {
    Text(stringResource(text), color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
}

/** Black on white in both themes, with the quiet zone scanners need. */
@Composable
private fun QrCode(content: String, modifier: Modifier) {
    val description = stringResource(R.string.practice_code, content)
    val modules = remember(content) { qrModules(content) }
    Canvas(modifier.semantics { contentDescription = description }) {
        drawRect(Color.White)
        val cell = size.minDimension / modules.width
        for (y in 0 until modules.height) for (x in 0 until modules.width) {
            // A hair over one cell, so no light seams show between modules.
            if (modules[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell + 0.5f, cell + 0.5f))
        }
    }
}

/** One cell per module, including the writer's quiet zone. */
internal fun qrModules(content: String): BitMatrix = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0)

/** Reserved for documentation, so opening it by accident reaches nothing of interest. */
internal const val PRACTICE_LINK = "https://example.com"
