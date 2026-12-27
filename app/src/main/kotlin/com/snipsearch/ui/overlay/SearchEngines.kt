package com.snipsearch.ui.overlay

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.search.BuiltInProviders
import com.snipsearch.search.SearchProviderConfig

/** The bundled icon and short name a search engine goes by in the overlay. */
internal enum class SearchEngine(val provider: SearchProviderConfig, @param:DrawableRes val icon: Int, val label: String) {
    GOOGLE(BuiltInProviders.GOOGLE, R.drawable.ic_engine_google, "Google"),
    DUCKDUCKGO(BuiltInProviders.DUCKDUCKGO, R.drawable.ic_engine_duckduckgo, "DuckDuckGo"),
    BRAVE(BuiltInProviders.BRAVE, R.drawable.ic_engine_brave, "Brave Search"),
    STARTPAGE(BuiltInProviders.STARTPAGE, R.drawable.ic_engine_startpage, "Startpage"),
    LENS(BuiltInProviders.GOOGLE_LENS, R.drawable.ic_engine_lens, "Google Lens"),
    BING(BuiltInProviders.BING_VISUAL, R.drawable.ic_engine_bing, "Bing"),
    YANDEX(BuiltInProviders.YANDEX_IMAGES, R.drawable.ic_engine_yandex, "Yandex"),
    ;

    companion object {
        fun of(provider: SearchProviderConfig): SearchEngine = entries.first { it.provider.id == provider.id }

        val text get() = BuiltInProviders.textPresets.map { of(it.config) }
    }
}

/**
 * Searches with [engine] on a tap. Holding it offers [others] for this one search; the default
 * changes only in Settings.
 */
@Composable
internal fun SearchButton(engine: SearchEngine, others: List<SearchEngine>, image: Boolean, onSearch: (SearchEngine) -> Unit) {
    val phrase = if (image) R.string.overlay_search_image_with else R.string.overlay_search_with
    HoldButton(
        onClick = { onSearch(engine) },
        label = stringResource(phrase, engine.label),
        choices = others.map { other ->
            HoldChoice(other.label, stringResource(phrase, other.label), { EngineIcon(other) }) { onSearch(other) }
        },
    ) {
        Box(Modifier.size(32.dp)) {
            val color = LocalContentColor.current
            Canvas(Modifier.size(24.dp).align(Alignment.BottomStart)) {
                val stroke = 2.dp.toPx()
                drawCircle(color, size.width * 0.29f, Offset(size.width * 0.4f, size.height * 0.4f), style = Stroke(stroke))
                drawLine(color, Offset(size.width * 0.62f, size.height * 0.62f), Offset(size.width * 0.9f, size.height * 0.9f), stroke, StrokeCap.Round)
            }
            // White behind the mark keeps its own colors readable on a light or dark toolbar.
            Box(Modifier.align(Alignment.TopEnd).background(Color.White, CircleShape).padding(2.dp)) {
                Image(painterResource(engine.icon), null, Modifier.size(12.dp))
            }
        }
    }
}

@Composable
private fun EngineIcon(engine: SearchEngine) {
    // The same white disc as on the button, so a mark also reads on a highlighted tile.
    Box(Modifier.background(Color.White, CircleShape).padding(6.dp)) {
        Image(painterResource(engine.icon), null, Modifier.size(24.dp))
    }
}
