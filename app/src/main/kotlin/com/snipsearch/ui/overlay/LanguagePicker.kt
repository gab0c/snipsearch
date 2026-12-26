package com.snipsearch.ui.overlay

import android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import com.snipsearch.R
import com.snipsearch.search.languageName
import java.text.Collator

/**
 * Every language to translate [from] or to, with the likely ones first and a search field above them.
 * It fills a phone and is a centered panel where there is room. Picking a language closes it.
 */
@Composable
internal fun LanguagePicker(
    from: Boolean, current: String, options: List<String>, menu: LanguageMenu, counts: Map<String, Int>,
    dismiss: () -> Unit, select: (String) -> Unit,
) = Dialog(dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
    BoxWithConstraints(
        Modifier.fillMaxSize().pointerInput(dismiss) { detectTapGestures { dismiss() } },
        contentAlignment = Alignment.TopCenter,
    ) {
        val docked = maxWidth >= 600.dp
        val insets = WindowInsets.safeDrawing
        val density = LocalDensity.current
        val short by remember(constraints, insets, density) {
            derivedStateOf {
                constraints.maxHeight - insets.getTop(density) - insets.getBottom(density) < with(density) { 240.dp.roundToPx() }
            }
        }
        val colors = MaterialTheme.colorScheme
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            val light = !docked && colors.surface.luminance() > 0.5f
            window?.insetsController?.setSystemBarsAppearance(if (light) APPEARANCE_LIGHT_STATUS_BARS else 0, APPEARANCE_LIGHT_STATUS_BARS)
        }
        Surface(
            // Taps inside must not reach the backdrop.
            (if (docked) Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = if (short) 0.dp else 16.dp).widthIn(max = 560.dp) else Modifier)
                .fillMaxSize().pointerInput(Unit) { detectTapGestures { } },
            shape = if (docked) MaterialTheme.shapes.extraLarge else RectangleShape,
        ) {
            var query by remember { mutableStateOf("") }
            val byName = remember(options) { options.sortedWith(compareBy(Collator.getInstance()) { languageName(it) }) }
            FieldAndList(short, if (docked) Modifier else Modifier.safeDrawingPadding(), field = {
                SearchField(query, { query = it }, stringResource(if (from) R.string.translate_from else R.string.translate_to), dismiss)
            }) {
                if (query.isNotBlank()) {
                    val found = remember(byName, query) { findLanguages(query, byName) }
                    if (found.isEmpty()) {
                        Text(
                            stringResource(R.string.translate_no_match),
                            Modifier.padding(horizontal = 16.dp, vertical = 12.dp).semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                    // A new search starts at its best match.
                    key(query) {
                        LazyColumn(state = rememberLazyListState()) { languages(found, current, counts, select) }
                    }
                } else {
                    if (from) LanguageOption(stringResource(R.string.translate_detect_language), current == "auto", null) { select("auto") }
                    LazyColumn {
                        section(R.string.translate_on_screen, menu.onScreen, current, counts, select)
                        section(R.string.translate_suggested, menu.suggested, current, counts, select)
                        section(R.string.translate_all_languages, byName - (menu.onScreen + menu.suggested).toSet(), current, counts, select)
                    }
                }
            }
        }
    }
}

/** The field over the list or, where a keyboard leaves too [short] a window for both, beside it. The field keeps its focus. */
@Composable
private fun FieldAndList(short: Boolean, modifier: Modifier, field: @Composable () -> Unit, list: @Composable () -> Unit) = Layout(
    { Box { field() }; Column { list() } }, modifier,
) { (first, second), constraints ->
    val loose = constraints.copy(minWidth = 0, minHeight = 0)
    val top = first.measure(if (short) loose.copy(maxWidth = loose.maxWidth / 2) else loose)
    val x = if (short) top.width else 0
    val y = if (short) 0 else top.height
    val rest = second.measure(loose.copy(maxWidth = loose.maxWidth - x, maxHeight = (loose.maxHeight - y).coerceAtLeast(0)))
    layout(constraints.maxWidth, constraints.maxHeight) {
        top.placeRelative(0, 0)
        rest.placeRelative(x, y)
    }
}

private fun LazyListScope.section(title: Int, tags: List<String>, current: String, counts: Map<String, Int>, select: (String) -> Unit) {
    if (tags.isEmpty()) return
    item {
        Text(
            stringResource(title),
            Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp).semantics { heading() },
            color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall,
        )
    }
    languages(tags, current, counts, select)
}

private fun LazyListScope.languages(tags: List<String>, current: String, counts: Map<String, Int>, select: (String) -> Unit) =
    items(tags, key = { it }) { tag -> LanguageOption(languageName(tag), tag == current, counts[tag]) { select(tag) } }

@Composable
private fun SearchField(query: String, onQuery: (String) -> Unit, hint: String, back: () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val fill = MaterialTheme.colorScheme.surfaceContainerHigh
    TextField(
        query, onQuery,
        Modifier.fillMaxWidth().padding(12.dp),
        textStyle = MaterialTheme.typography.bodyLarge,
        placeholder = { Text(hint) },
        leadingIcon = {
            IconButton(back) { Icon(painterResource(R.drawable.ic_arrow_back), stringResource(R.string.page_back)) }
        },
        trailingIcon = if (query.isEmpty()) null else {
            {
                IconButton({ onQuery("") }) {
                    Icon(painterResource(R.drawable.ic_cancel_translation), stringResource(R.string.translate_clear_search), Modifier.size(20.dp))
                }
            }
        },
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Done),
        keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
        singleLine = true,
        shape = CircleShape,
        colors = TextFieldDefaults.colors(
            focusedContainerColor = fill, unfocusedContainerColor = fill,
            focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
        ),
    )
}

@Composable
private fun LanguageOption(name: String, current: Boolean, count: Int?, pick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().selectable(current, role = Role.RadioButton, onClick = pick)
            .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            if (count != null) {
                Text(
                    pluralStringResource(R.plurals.translate_blocks, count, count),
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
        if (current) Icon(painterResource(R.drawable.ic_check), null, tint = MaterialTheme.colorScheme.primary)
    }
}
