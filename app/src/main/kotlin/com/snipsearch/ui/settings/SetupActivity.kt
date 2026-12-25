package com.snipsearch.ui.settings

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.ui.theme.FADE_MILLIS
import com.snipsearch.storage.SetupStore
import com.snipsearch.ui.theme.SnipTheme

/**
 * The setup slideshow. Settings opens it on the first launch only, so a user who skips it is not
 * asked again; a card and a row in Settings, and the tile while it cannot capture, open it on request.
 */
class SetupActivity : ComponentActivity() {
    internal var assistantEnabled by mutableStateOf(false)
        private set

    internal var guide by mutableStateOf(OpenGuide(SetupTrigger.Tile))
        private set

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        SetupStore(this).setupShown = true
        // Read the role before the first frame so the first slide never shows a stale status.
        refreshSetupStatus()
        setContent {
            SnipTheme {
                Surface(Modifier.fillMaxSize()) {
                    SetupSlideshow(
                        roleHeld = assistantEnabled,
                        guide = guide,
                        onOpenAssistantSettings = ::openAssistantSettingsOrExplain,
                        onFinish = ::finish,
                        onPractice = {
                            startActivity(Intent(this, PracticeActivity::class.java))
                            finish()
                        },
                    )
                }
            }
        }
    }

    private fun refreshSetupStatus() {
        assistantEnabled = isAssistantRoleHeld()
        guide = readOpenGuide()
    }

    override fun onResume() {
        super.onResume()
        refreshSetupStatus()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        // The assistant settings page can be closed without pausing this activity.
        if (hasFocus) refreshSetupStatus()
    }
}

@Composable
private fun SetupSlideshow(
    roleHeld: Boolean,
    guide: OpenGuide,
    onOpenAssistantSettings: () -> Unit,
    onFinish: () -> Unit,
    onPractice: () -> Unit,
) {
    val slides = SetupSlide.entries
    // The requested slide is the saved state. The pager scrolls to each request, even back to a
    // slide it has partly left, and once it comes to rest, its slide becomes the request.
    var page by rememberSaveable { mutableIntStateOf(0) }
    val pager = remember { PagerState(currentPage = page) { slides.size } }
    LaunchedEffect(page) { pager.animateScrollToPage(page) }
    LaunchedEffect(pager) {
        snapshotFlow { pager.isScrollInProgress to pager.settledPage }
            .collect { (scrolling, settled) -> if (!scrolling) page = settled }
    }
    val go = { to: Int -> page = to.coerceIn(0, slides.lastIndex) }
    BackHandler(enabled = page > 0) { go(page - 1) }
    val last = page == slides.lastIndex
    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        HorizontalPager(pager, Modifier.weight(1f).fillMaxWidth()) { index ->
            SetupSlideContent(
                slides[index], index, slides.size, roleHeld, guide, onOpenAssistantSettings, onPractice,
                active = index == pager.settledPage,
            )
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { if (page == 0) onFinish() else go(page - 1) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) { Text(stringResource(if (page == 0) R.string.setup_skip else R.string.setup_back)) }
            PageDots(page, slides.size, Modifier.weight(1f))
            Button(
                onClick = { if (page == slides.lastIndex) onFinish() else go(page + 1) },
                modifier = Modifier.defaultMinSize(minWidth = 48.dp, minHeight = 48.dp),
            ) { Text(stringResource(if (last) R.string.setup_done else R.string.setup_next)) }
        }
    }
}

/** Decorative: each slide already states its step. */
@Composable
private fun PageDots(current: Int, count: Int, modifier: Modifier = Modifier) {
    Row(
        modifier.clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
    ) {
        repeat(count) { index ->
            val color by animateColorAsState(
                if (index == current) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant,
                tween(FADE_MILLIS), label = "pageDot",
            )
            Box(Modifier.size(8.dp).background(color, CircleShape))
        }
    }
}
