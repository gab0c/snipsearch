package com.snipsearch.ui.overlay

import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.icu.text.Bidi
import android.graphics.Paint
import android.graphics.Rect
import android.view.Display
import android.view.WindowManager.LayoutParams.FLAG_BLUR_BEHIND
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateIntOffsetAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.Button
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect as ComposeRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.roundToIntSize
import androidx.core.graphics.createBitmap
import com.snipsearch.R
import com.snipsearch.ui.theme.FADE_MILLIS
import com.snipsearch.ui.theme.appear
import com.snipsearch.extraction.AssistStructureParser
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrTextCorrection
import com.snipsearch.extraction.OcrTiming
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.search.SearchProviderConfig
import com.snipsearch.search.TranslationProviders
import com.snipsearch.storage.ProviderSelectionStore
import com.snipsearch.extraction.ocr.OcrCoordinator
import com.snipsearch.extraction.ocr.OcrScanSnapshot
import com.snipsearch.extraction.ocr.SessionOcrRunner
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Mount for each assistant invocation, within the session's MaterialTheme. The session owns
 * [screenshot] and must release it on hide. It stays on screen for the whole overlay, so returning
 * from image results brings back the full screen. Remove this composable on hide to clear the
 * crop and extraction state. Pass null while waiting for capture.
 * Handle protected or unavailable captures and system Back in the session. Supply a new
 * [assistStructures] list when additional assist data arrives.
 *
 * [screenshotScreenBounds] can describe a scaled or offset capture in AssistStructure coordinates.
 * By default the bitmap covers a display starting at (0, 0) with the same pixel dimensions.
 *
 * [onClose] serves the Close button, so the session can fade the overlay out first; it defaults
 * to [onDismiss]. [emphasis] scales the dim and border glow, from 0 to 1, and is read at draw time.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun OverlayScreen(
    screenshot: Bitmap?,
    assistStructures: List<AssistStructure>,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    displayId: Int = Display.DEFAULT_DISPLAY,
    screenshotScreenBounds: PixelRegion? = null,
    ocrRunner: SessionOcrRunner? = null,
    fullScreenScanId: Long = 0L,
    timing: OcrTiming? = null,
    onSearchResultsVisibilityChanged: (Boolean) -> Unit = {},
    onClose: () -> Unit = onDismiss,
    emphasis: () -> Float = { 1f },
) {
    val sessionContext = LocalContext.current
    val appContext = sessionContext.applicationContext
    val ownedRunner = remember(appContext, ocrRunner) {
        if (ocrRunner == null) SessionOcrRunner(OcrCoordinator(appContext)) else null
    }
    DisposableEffect(ownedRunner) {
        onDispose { ownedRunner?.onSessionDestroy() }
    }
    val activeRunner = ocrRunner ?: requireNotNull(ownedRunner)

    // An image selection, drawn, tapped or suggested; null while selecting text.
    var imageSelection by remember(screenshot) { mutableStateOf<PixelRegion?>(null) }
    // The copy of the crop that Search sent, shown in place while the image results are open.
    var locked by remember { mutableStateOf<LockedCrop?>(null) }
    var localFullScanId by remember(screenshot) { mutableLongStateOf(0L) }
    // An image selection interrupts full-screen OCR; returning to text mode starts it again.
    var ocrInterrupted by remember(screenshot) { mutableStateOf(false) }
    var resumedFullScanId by remember(screenshot) { mutableLongStateOf(0L) }
    var pendingAnnouncement by remember(screenshot) { mutableStateOf("") }
    var announcementCount by remember(screenshot) { mutableIntStateOf(0) }
    var actionAnnouncement by remember(screenshot) { mutableStateOf("") }
    val announce: (String) -> Unit = {
        pendingAnnouncement = it
        announcementCount++
    }
    LaunchedEffect(screenshot, announcementCount) {
        if (announcementCount == 0) return@LaunchedEffect
        if (actionAnnouncement == pendingAnnouncement) {
            actionAnnouncement = ""
            delay(150)
        }
        actionAnnouncement = pendingAnnouncement
    }
    val copiedMessage = stringResource(R.string.overlay_copied)
    val copyFailedMessage = stringResource(R.string.overlay_copy_failed)
    val messages = remember(screenshot) { OverlayMessages() }
    val showMessage: (String) -> Unit = {
        messages.show(it)
        announce(it)
    }
    val reportCopied: (Boolean) -> Unit = { copied ->
        if (copied) {
            CopiedImageStore.copies.incrementAndGet()
            messages.clear()
            announce(copiedMessage)
        } else {
            showMessage(copyFailedMessage)
        }
    }
    val preview = remember(screenshot) { ClipboardPreviewSpace() }
    LaunchedEffect(preview.copies) {
        if (!preview.showing) return@LaunchedEffect
        delay(clipboardPreviewMillis(sessionContext))
        preview.showing = false
    }
    // The toolbar is out of the way while a finger moves a handle or the crop, or draws.
    var dragging by remember(screenshot) { mutableStateOf(false) }
    var toolbarBounds by remember { mutableStateOf<ComposeRect?>(null) }
    var translateBounds by remember { mutableStateOf<ComposeRect?>(null) }
    // The image selection a stroke waiting for OCR took down, to bring back if it means nothing.
    var suspendedImage by remember(screenshot) { mutableStateOf<PixelRegion?>(null) }
    val copyScope = rememberCoroutineScope()
    val overlayView = LocalView.current
    LaunchedEffect(Unit) { CopiedImageStore.expireIfDue() }
    val clipLabel = stringResource(R.string.overlay_clip_label)
    val search = rememberTextSearchSession(onHandoff = onDismiss)
    val visual = remember(sessionContext) { VisualSearchSession(sessionContext, onDismiss = onDismiss) }
    val translation = remember(screenshot, sessionContext) {
        ScreenTranslation(sessionContext, copyScope, TranslationProviders.available(sessionContext))
    }
    DisposableEffect(translation) { onDispose { translation.close() } }
    val searchResultsVisible = search.isOpen || visual.isOpen || translation.verification != null
    LaunchedEffect(searchResultsVisible) {
        onSearchResultsVisibilityChanged(searchResultsVisible)
        if (searchResultsVisible) messages.clear()
    }
    // Outlives the screenshot: a locked crop keeps reading codes the full scan found.
    val codeScans = remember { ScreenCodeScans() }
    DisposableEffect(codeScans) {
        onDispose { codeScans.close() }
    }

    DisposableEffect(visual) {
        onDispose {
            visual.close()
            locked?.bitmap?.scrubAndRecycle()
            locked = null
        }
    }

    val holdChoices = remember { HoldChoicesHost() }
    // The defaults only change in Settings, which closes the overlay.
    val providers = remember(sessionContext) { ProviderSelectionStore(sessionContext) }
    val imageEngine = remember(providers) { SearchEngine.of(providers.visualProvider) }
    val imageEngines = remember(providers) { providers.supportedVisualProviders.map(SearchEngine::of) }

    val crop = locked
    if (crop != null) BlurBehindLockedCrop()
    val source = crop?.bitmap ?: screenshot
    val originalSize = crop?.originalSize ?: screenshot?.let { IntSize(it.width, it.height) }
    // The first touch anywhere ducks the ambient glow out for the rest of this overlay.
    var touched by remember { mutableStateOf(false) }

    // The live status bar draws over the overlay. Its strip shows the paused app beneath instead
    // of the capture, so frozen and live status bar icons never overlap.
    val liveStatusBar = WindowInsets.statusBars.getTop(LocalDensity.current)
    CompositionLocalProvider(LocalHoldChoices provides holdChoices) { Box(
        modifier
            .fillMaxSize()
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                    touched = true
                }
            }
            .semantics { isTraversalGroup = true },
    ) {
        if (source != null && originalSize != null) {
            val fullImage = PixelRegion(0, 0, originalSize.width, originalSize.height)
            val activeRegion = crop?.region ?: fullImage
            val screen = screenshotScreenBounds?.takeIf { it.width > 0 && it.height > 0 } ?: fullImage

            if (crop == null) {
                LaunchedEffect(screenshot, fullScreenScanId) {
                    if (screenshot != null && !screenshot.isRecycled &&
                        fullScreenScanId == 0L && localFullScanId == 0L
                    ) {
                        val id = activeRunner.nextScanId()
                        localFullScanId = id
                        activeRunner.startScan(id, screenshot, timing)
                    }
                }
            }

            val effectiveFullScanId = when {
                resumedFullScanId != 0L -> resumedFullScanId
                fullScreenScanId != 0L -> fullScreenScanId
                else -> localFullScanId
            }
            val scanState by activeRunner.state.collectAsState()
            val matchesScan = effectiveFullScanId != 0L && scanState.scanId == effectiveFullScanId
            val fullOcrDone = !ocrInterrupted && effectiveFullScanId != 0L &&
                scanState.scanId == effectiveFullScanId &&
                (scanState.status == OcrScanSnapshot.Status.COMPLETE || scanState.status == OcrScanSnapshot.Status.FAILED)
            if (crop == null) {
                // Look for codes on the whole screen once OCR no longer needs the CPU.
                LaunchedEffect(fullOcrDone, screenshot) {
                    if (fullOcrDone && screenshot != null && !screenshot.isRecycled) {
                        codeScans.startFullScan(screenshot)
                    }
                }
                val interruptState = OcrInterruptState(
                    imageMode = imageSelection != null,
                    hasSelection = imageSelection != null,
                    fullOcrDone = fullOcrDone,
                    fullCodeScanIdle = codeScans.fullScan == ScreenCodeScans.Status.IDLE,
                    screenshotUsable = screenshot != null && !screenshot.isRecycled,
                    interrupted = ocrInterrupted,
                )
                // Leaving the image selection makes its unfinished code scan moot.
                LaunchedEffect(imageSelection != null) {
                    if (imageSelection == null) codeScans.cancelRegionScan()
                }
                // Keyed on every input the decision reads, so no transition goes unevaluated.
                LaunchedEffect(interruptState) {
                    when (ocrInterruptAction(interruptState)) {
                        OcrInterruptAction.INTERRUPT -> {
                            activeRunner.cancelActiveScan()
                            ocrInterrupted = true
                        }
                        OcrInterruptAction.RESUME -> if (screenshot != null) {
                            val id = activeRunner.nextScanId()
                            resumedFullScanId = id
                            ocrInterrupted = false
                            activeRunner.startScan(id, screenshot, timing = null)
                        }
                        OcrInterruptAction.NONE -> Unit
                    }
                }
            }
            val ocrLines = if (matchesScan) scanState.lines else emptyList()
            val ocrComplete = matchesScan &&
                (scanState.status == OcrScanSnapshot.Status.COMPLETE || scanState.status == OcrScanSnapshot.Status.FAILED)
            LaunchedEffect(ocrComplete) { if (ocrComplete) search.warm() }
            val noTextMessage = stringResource(R.string.overlay_no_text)
            var noTextShown by remember(screenshot) { mutableStateOf(false) }
            val noText = { empty: Boolean ->
                // Once per screen. The screenshot's own description tells screen readers.
                if (empty && !noTextShown && imageSelection == null && crop == null) {
                    noTextShown = true
                    messages.show(noTextMessage)
                }
            }
            val textMode = imageSelection == null
            val ocrLoading = textMode && !ocrComplete && !visual.isOpen

            val cropViewportDescription = if (crop == null && imageSelection != null && !search.isOpen && !visual.isOpen && !translation.isOpen) {
                stringResource(R.string.overlay_screenshot_crop_mode)
            } else {
                null
            }
            val translated by animateFloatAsState(
                if (translation.success != null) 1f else 0f, tween(FADE_MILLIS), label = "translation",
            )
            ImageViewport(
                source,
                originalSize,
                activeRegion,
                Modifier.fillMaxSize(),
                screenshotDescription = cropViewportDescription,
                dimAlpha = { emphasis() * (1f - translated) },
                uncoveredTop = liveStatusBar,
            ) { viewport ->
                if (translation.isOpen) {
                    translation.success?.let { reply ->
                        val blocks = translation.blocks.orEmpty()
                        val labels = remember(source, blocks, reply.texts) { translatedLabels(source, blocks, reply.texts) }
                        TranslatedTextLayer(
                            viewport, labels, blocks, reply.texts,
                            Modifier.graphicsLayer { alpha = translated },
                        )
                        // The translated words are selectable like the original text: Search and Copy act on them.
                        TextSelection(
                            bitmap = source,
                            region = fullImage,
                            structures = assistStructures,
                            displayId = displayId,
                            screen = screen,
                            viewport = viewport,
                            ocrLines = ocrLines,
                            ocrComplete = ocrComplete,
                            translation = null,
                            uncoveredTop = liveStatusBar,
                            links = emptyList(),
                            timing = null,
                            search = search,
                            onDismiss = onDismiss,
                            onAnnounce = announce,
                            onCopied = reportCopied,
                            translated = labels,
                            // The bar is hidden behind search results, so a tap there must not move it.
                            onEmptyTap = { if (!search.isOpen) translation.moveControls() },
                            preview = preview,
                            dragging = dragging,
                            onDragging = { dragging = it },
                            onToolbarPlaced = { toolbarBounds = it },
                        )
                    }
                } else if (crop == null) {
                    val region = imageSelection
                    val codes = region?.let(codeScans::codesIn)
                    if (region != null) {
                        val needsScan = selectionNeedsCodeScan(
                            codesKnown = codes != null,
                            fullCodeScanIdle = codeScans.fullScan == ScreenCodeScans.Status.IDLE,
                            ocrInterrupted = ocrInterrupted,
                            fullOcrDone = fullOcrDone,
                        )
                        LaunchedEffect(region, needsScan) {
                            // A resize back to a cached area starts no scan, so stop the old one here.
                            codeScans.cancelRegionScan(keep = region)
                            if (needsScan) {
                                // Let a crop-box drag settle before scanning.
                                delay(100)
                                if (!source.isRecycled) codeScans.scanRegion(source, region)
                            }
                        }
                        // Drawn below the text layer, so a new stroke and the code chips stay visible.
                        AdjustableCropBox(
                            region,
                            viewport,
                            { imageSelection = it },
                            Modifier.fillMaxSize().appear().semantics { traversalIndex = 4f },
                            handleGestures = false,
                            onClear = { imageSelection = null },
                            onAnnounce = announce,
                        )
                    }
                    TextSelection(
                        bitmap = source,
                        region = fullImage,
                        structures = assistStructures,
                        displayId = displayId,
                        screen = screen,
                        viewport = viewport,
                        ocrLines = ocrLines,
                        ocrComplete = ocrComplete,
                        translation = translation.takeUnless { service ->
                            // A crop's corner handles stay reachable under the button.
                            region != null && translateBounds?.let { button ->
                                viewport.toCanvas(region).inflate(with(LocalDensity.current) { CROP_HANDLE_REACH_DP.dp.toPx() }).overlaps(button)
                            } == true
                        },
                        // Kept while the button is hidden, to tell when it can come back.
                        onTranslatePlaced = { if (it != null) translateBounds = it },
                        uncoveredTop = liveStatusBar,
                        codeObstacles = { listOfNotNull(toolbarBounds, translateBounds) },
                        links = if (search.isOpen) emptyList() else codeScans.visibleCodes(region),
                        // A resumed scan would log time spent in image mode as OCR latency.
                        timing = timing.takeIf { resumedFullScanId == 0L },
                        search = search,
                        onDismiss = onDismiss,
                        onAnnounce = announce,
                        onCopied = reportCopied,
                        onSuggestCrop = if (!search.isOpen) {
                            { suggested ->
                                suspendedImage = null
                                imageSelection = suggested
                            }
                        } else {
                            null
                        },
                        // A touch outside the crop box starts over: a tap clears it, and text or a new
                        // lasso replaces it. A stroke that waits for OCR hides it, because OCR only
                        // runs without one, and brings it back if the stroke turns out to mean nothing.
                        onTextSelected = {
                            imageSelection = null
                            suspendedImage = null
                        },
                        imageRegion = region,
                        onClearImage = {
                            imageSelection = null
                            suspendedImage = null
                        },
                        onQueued = { tap ->
                            suspendedImage = if (tap) null else imageSelection ?: suspendedImage
                            imageSelection = null
                        },
                        onUnclear = {
                            suspendedImage?.let { imageSelection = it }
                            suspendedImage = null
                        },
                        priorityGestures = if (region != null) {
                            rememberCropBoxGestures(region, viewport, { dragging = it }) { imageSelection = it }
                        } else {
                            Modifier
                        },
                        preview = preview,
                        dragging = dragging,
                        onDragging = { dragging = it },
                        onToolbarPlaced = { toolbarBounds = it },
                        onNoText = noText,
                    )
                    if (region != null && !search.isOpen && !dragging) {
                        val cropFailedMessage = stringResource(R.string.overlay_crop_failed)
                        val imageCopyFailedMessage = stringResource(R.string.overlay_copy_image_failed)
                        ImageSelectionActions(
                            region = region,
                            viewport = viewport,
                            entities = codes.orEmpty().toEntities(),
                            engine = imageEngine,
                            engines = imageEngines,
                            onSearch = { engine ->
                                if (locked == null && !source.isRecycled) {
                                    // Only this copy goes to the search. The screenshot stays for
                                    // Back to crop, with the codes and OCR text found on it.
                                    val bitmap = copyCrop(source, region)
                                    if (bitmap == null) {
                                        showMessage(cropFailedMessage)
                                    } else {
                                        locked = LockedCrop(bitmap, originalSize, region)
                                        visual.begin(bitmap, engine.provider as? SearchProviderConfig.BrowserFormVisualProvider)
                                    }
                                }
                            },
                            onCopy = {
                                val copy = CopiedImageStore.copies.incrementAndGet()
                                val pixels = if (source.isRecycled) null else copyCrop(source, region)
                                if (pixels == null) {
                                    showMessage(imageCopyFailedMessage)
                                } else {
                                    // Atomic: the copy owns the pixels and scrubs them even if the overlay closes.
                                    copyScope.launch(start = CoroutineStart.ATOMIC) {
                                        when (copyImageToClipboard(appContext, pixels, clipLabel, { overlayView.hasWindowFocus() }) { CopiedImageStore.copies.get() == copy }) {
                                            ImageCopy.COPIED -> {
                                                preview.copied(region)
                                                reportCopied(true)
                                            }
                                            ImageCopy.FAILED -> showMessage(imageCopyFailedMessage)
                                            ImageCopy.SUPERSEDED -> Unit
                                        }
                                    }
                                }
                            },
                            onExternalAction = onDismiss,
                            onCopied = { copied ->
                                if (copied) preview.copied(region)
                                reportCopied(copied)
                            },
                            preview = preview,
                            modifier = Modifier
                                // Canvas coordinates are physical, also in right-to-left layouts.
                                .align(AbsoluteAlignment.TopLeft)
                                .onPlacedInRoot { toolbarBounds = it }
                                .semantics {
                                    isTraversalGroup = true
                                    traversalIndex = 5f
                                },
                        )
                    }
                }
            }
            AmbientGlow(touched, emphasis, Modifier.fillMaxSize())
            BorderGlow(
                ocrLoading,
                Modifier.fillMaxSize().graphicsLayer { alpha = emphasis() },
                widthFactor = { OverlayMotion.borderWidth(emphasis()) },
            )
        }
        if (visual.isOpen) {
            VisualSearchPane(
                visual,
                // The back arrow, a Back press or swiping the reduced sheet away returns to the whole
                // screen with the same area selected: adjust it, select another area, or select text.
                onBack = {
                    visual.cancel()
                    locked?.let { committed ->
                        imageSelection = committed.region
                        committed.bitmap.scrubAndRecycle()
                    }
                    locked = null
                },
                onHandoff = onDismiss,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
        if (search.isOpen) TextSearchPane(search, onDismiss, Modifier.align(Alignment.BottomCenter))
        if (translation.isOpen && !search.isOpen) TranslationControls(translation)
        if (!searchResultsVisible) {
            val cornerAlpha by animateFloatAsState(
                if (dragging) CORNER_DRAG_ALPHA else 1f, tween(FADE_MILLIS), label = "closeButton",
            )
            CloseButton(
                onClose,
                Modifier
                    .align(Alignment.TopStart)
                    .safeDrawingPadding()
                    .padding(horizontal = TOP_CONTROL_SIDE_MARGIN, vertical = TOP_CONTROL_TOP_MARGIN)
                    .appear()
                    .graphicsLayer { alpha = cornerAlpha }
                    .semantics { traversalIndex = 0f },
            )
        }
        if (!search.isOpen && !visual.isOpen) {
            LiveAnnouncement(actionAnnouncement, Modifier.align(Alignment.TopCenter).safeDrawingPadding())
        }
        if (!searchResultsVisible) OverlayMessage(messages, { toolbarBounds }, Modifier.fillMaxSize().safeDrawingPadding())
        HoldChoicesLayer(holdChoices)
    } }
}

@Composable
internal fun BoxScope.TextSelection(
    bitmap: Bitmap,
    region: PixelRegion,
    structures: List<AssistStructure>,
    displayId: Int,
    screen: PixelRegion,
    viewport: CropViewport,
    ocrLines: List<OcrLine>,
    ocrComplete: Boolean,
    translation: ScreenTranslation?,
    uncoveredTop: Int,
    links: List<ScreenCode>,
    timing: OcrTiming?,
    search: TextSearchSession,
    onDismiss: () -> Unit,
    onAnnounce: (String) -> Unit,
    onCopied: (Boolean) -> Unit,
    onSuggestCrop: ((PixelRegion) -> Unit)? = null,
    onTextSelected: () -> Unit = {},
    imageRegion: PixelRegion? = null,
    onClearImage: () -> Unit = {},
    onQueued: (tap: Boolean) -> Unit = {},
    onUnclear: () -> Unit = {},
    priorityGestures: Modifier = Modifier,
    translated: List<TranslatedLabel>? = null,
    onEmptyTap: () -> Unit = {},
    preview: ClipboardPreviewSpace = remember { ClipboardPreviewSpace() },
    dragging: Boolean = false,
    onDragging: (Boolean) -> Unit = {},
    onToolbarPlaced: (ComposeRect?) -> Unit = {},
    onTranslatePlaced: (ComposeRect?) -> Unit = {},
    onNoText: (Boolean) -> Unit = {},
    codeObstacles: () -> List<ComposeRect> = { emptyList() },
) {
    val context = LocalContext.current
    val textEngine = remember(context) { SearchEngine.of(ProviderSelectionStore(context).textProvider) }
    val imageBounds = viewport.imageBounds
    val screenCrop = region.mapBetween(imageBounds, screen)
    var assist by remember(bitmap, structures, screenCrop, displayId) {
        mutableStateOf<List<AssistTextBlock>?>(if (structures.isEmpty()) emptyList() else null)
    }

    LaunchedEffect(bitmap, structures, screenCrop, displayId) {
        assist = withContext(Dispatchers.Default) {
            AssistStructureParser.extract(structures, screenCrop, displayId)
        }
    }

    val lines = remember(ocrLines, ocrComplete) { if (!ocrComplete) null else ocrLines }
    val resolvedOptions = remember(lines, assist, region, imageBounds, screen, translated) {
        resolveOverlayTextOptions(lines, assist, region, imageBounds, screen)?.let { options ->
            if (translated == null) options
            else withTranslatedText(options, translated) { it.translated(region.left, region.top).mapBetween(imageBounds, screen) }
        }
    }
    LaunchedEffect(timing, resolvedOptions?.words?.isNotEmpty(), lines?.isNotEmpty()) {
        val currentOptions = resolvedOptions ?: return@LaunchedEffect
        if (timing == null || currentOptions.words.isEmpty()) return@LaunchedEffect
        withFrameNanos { }
        val fromOcr = lines?.isNotEmpty() == true
        val label = if (fromOcr) "ocr_final" else "assist"
        timing.logFirstSelectableFrame(label, currentOptions.words.size)
        if (fromOcr) {
            timing.logFirstOcrSelectableFrame("ocr_final", currentOptions.words.size)
        }
    }
    var selection by remember(resolvedOptions?.words?.map { it.bounds }) { mutableStateOf<IntRange?>(null) }
    var activeHandle by remember(resolvedOptions?.words?.map { it.bounds }) { mutableStateOf(SelectionHandle.END) }
    val selected = if (resolvedOptions == null) "" else selectedText(resolvedOptions.blocks, resolvedOptions.words, selection)
    val pending = resolvedOptions == null
    val words = resolvedOptions?.words.orEmpty()
    // The clock is recognized too, but the live status bar covers it.
    val anyVisible = words.any { viewport.toCanvas(it.bounds.mapBetween(screen, viewport.imageBounds)).bottom > uncoveredTop }
    LaunchedEffect(resolvedOptions, imageRegion != null) { if (resolvedOptions != null) onNoText(!anyVisible) }

    val screenshotDescription = when {
        pending -> stringResource(R.string.overlay_screenshot_scanning)
        anyVisible -> pluralStringResource(R.plurals.overlay_screenshot_ready, words.size, words.size)
        else -> stringResource(R.string.overlay_screenshot_no_text)
    }
    val clearSelectionLabel = stringResource(R.string.overlay_clear_selection)
    val selectImageLabel = stringResource(R.string.overlay_select_image_action)
    val selectionClearedMessage = stringResource(R.string.overlay_selection_cleared)

    val layerSemantics = if (search.isOpen) {
        Modifier
    } else {
        val actions = buildList {
            if (selection != null) {
                add(
                    CustomAccessibilityAction(clearSelectionLabel) {
                        selection = null
                        onAnnounce(selectionClearedMessage)
                        true
                    },
                )
            }
            if (onSuggestCrop != null) {
                add(
                    CustomAccessibilityAction(selectImageLabel) {
                        selection = null
                        onSuggestCrop(defaultCropRegion(viewport.image))
                        true
                    },
                )
            }
        }
        Modifier.semantics {
            traversalIndex = 1f
            contentDescription = screenshotDescription
            liveRegion = LiveRegionMode.Polite
            if (actions.isNotEmpty()) customActions = actions
        }
    }

    if (pending || words.isNotEmpty() || onSuggestCrop != null || !search.isOpen) {
        SelectableTextLayer(
            words = words,
            viewport = viewport,
            screen = screen,
            selection = selection,
            onSelect = {
                selection = it
                if (it != null) onTextSelected()
            },
            modifier = Modifier.fillMaxSize().then(layerSemantics),
            pending = pending,
            onActiveHandle = { activeHandle = it },
            onSuggestCrop = onSuggestCrop,
            imageSelected = imageRegion != null,
            onClearImage = onClearImage,
            onQueued = onQueued,
            onUnclear = onUnclear,
            priorityGestures = priorityGestures,
            onEmptyTap = onEmptyTap,
            onDragging = onDragging,
        )
    }
    ScreenCodeLinkLayer(
        links,
        viewport,
        onDismiss,
        Modifier.fillMaxSize().semantics { traversalIndex = 3f },
        onCopied = { copied ->
            if (copied) preview.copied(selection ?: imageRegion)
            onCopied(copied)
        },
        avoid = codeObstacles,
    )
    // Translation uses only visible OCR lines. Assist-only fallback bounds can be displaced.
    if (translation != null && !search.isOpen && ocrComplete && ocrLines.isNotEmpty() && anyVisible) {
        val visibleBlocks = {
            val visible = ocrLines.filter { it.words.isNotEmpty() && viewport.toCanvas(it.bounds).top >= uncoveredTop }
            // Each row's ink keeps a paragraph apart from a differently colored byline or button below it.
            val blocks = if (bitmap.isRecycled) null else bitmap.withSoftwarePixels { pixels ->
                translationBlocks(visible) { rowInk(pixels, it) }
            }
            blocks ?: translationBlocks(visible)
        }
        val cornerAlpha by animateFloatAsState(
            if (dragging) CORNER_DRAG_ALPHA else 1f, tween(FADE_MILLIS), label = "translateButton",
        )
        TranslateButton(
            translation.name,
            services = translation.providers.filter { it.id != translation.provider.id }.map { provider ->
                TranslateService(provider.name, if (provider.remote) R.drawable.ic_translate else R.drawable.ic_on_device) {
                    translation.openWith(provider, visibleBlocks())
                }
            },
            onClick = { translation.open(visibleBlocks()) },
            modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().appear()
                .padding(horizontal = TOP_CONTROL_SIDE_MARGIN, vertical = TOP_CONTROL_TOP_MARGIN)
                .graphicsLayer { alpha = cornerAlpha }
                .onPlacedInRoot(onTranslatePlaced),
        )
    }
    if (selected.isNotEmpty() && resolvedOptions != null && !search.isOpen && !dragging) {
        val rects = selectableWordCanvasRects(resolvedOptions.words, screen, viewport)
        val endpoint = activeSelectionHandle(resolvedOptions.words, rects, selection, activeHandle)
        val density = LocalDensity.current
        var toolbarSize by remember { mutableStateOf(IntSize.Zero) }
        val gap = with(density) { 8.dp.toPx() }
        val inset = with(density) { 12.dp.toPx() }
        val insets = WindowInsets.safeDrawing
        // Keep the bubble clear of the session Close control.
        val topInset = insets.getTop(density) + with(density) { 60.dp.toPx() }
        val bottomInset = insets.getBottom(density).toFloat()
        // Anchor to the permanent Search/Copy pair, so extra actions never shift them.
        val primaryWidth = with(density) { primaryActionsWidth.roundToPx() }
        // Physical sides, like the canvas: a cutout or navigation bar can sit on either in landscape.
        val leftInset = insets.getLeft(density, LayoutDirection.Ltr).toFloat()
        val rightInset = insets.getRight(density, LayoutDirection.Ltr).toFloat()
        val primary = IntSize(primaryWidth, toolbarSize.height)
        val target = preview.place(
            selection, primary, viewport.canvas, with(density) { clipboardPreviewSize.toSize().roundToIntSize() }, bottomInset,
        ) { selectionToolbarPosition(endpoint, viewport.canvas, primary, gap, inset, topInset, it, leftInset, rightInset) }
        val anchor by animateIntOffsetAsState(target, toolbarMove(preview), label = "textToolbar")
        val availableWidth = with(density) { (viewport.canvas.width - rightInset - target.x - inset).coerceAtLeast(primaryWidth.toFloat()).toDp() }
        val copied = { success: Boolean ->
            if (success) preview.copied(selection)
            onCopied(success)
        }
        SelectionActionsBubble(
            entities = remember(selected) { EntityAndQrDetector.extract(selected) },
            engine = textEngine,
            engines = SearchEngine.text,
            onSearch = { engine -> searchSelection(selected) { search.submit(it, engine.provider) } },
            onCopy = { copied(context.copyText(selected)) },
            copyChoices = CopyChoices(
                asParagraph = { copied(context.copyText(copyAsParagraph(resolvedOptions.blocks, resolvedOptions.words, selection))) },
                withLineBreaks = { copied(context.copyText(copyWithLineBreaks(resolvedOptions.blocks, resolvedOptions.words, selection))) },
            ),
            onExternalAction = onDismiss,
            onCopied = copied,
            modifier = Modifier
                // Canvas coordinates are physical, also in right-to-left layouts.
                .align(AbsoluteAlignment.TopLeft)
                .absoluteOffset { anchor }
                .widthIn(max = availableWidth)
                .onSizeChanged { toolbarSize = it }
                .onPlacedInRoot(onToolbarPlaced)
                .semantics { traversalIndex = 2f },
        )
    }
}

internal data class ResolvedTextOptions(val blocks: List<AssistTextBlock>, val words: List<SelectableWord>)

/**
 * Translates [ocrLines] from crop-local coordinates into [screen] coordinates, applies
 * AssistStructure hints and BiDi directionality, or falls back to Assist blocks when OCR returns
 * empty. Returns `null` while OCR is pending (`ocrLines == null`) or when OCR returned empty and
 * Assist data has not arrived yet (`assist == null`).
 */
internal fun resolveOverlayTextOptions(
    ocrLines: List<OcrLine>?,
    assist: List<AssistTextBlock>?,
    region: PixelRegion,
    imageBounds: PixelRegion,
    screen: PixelRegion,
): ResolvedTextOptions? {
    if (ocrLines == null) return null
    if (ocrLines.isEmpty()) {
        val screenCrop = region.mapBetween(imageBounds, screen)
        return assist?.let { ResolvedTextOptions(it, selectableWords(it, screenCrop)) }
    }
    val mapped = ocrLines.map { line ->
        line.copy(words = line.words.map { word ->
            val bounds = word.bounds.translated(region.left, region.top)
            word.copy(bounds = bounds.mapBetween(imageBounds, screen))
        })
    }
    val corrected = OcrTextCorrection.correct(mapped, assist.orEmpty())
    val words = corrected.flatMapIndexed { lineIndex, line ->
        val bidi = if (hasPossibleRtl(line.text)) {
            Bidi(line.text, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
        } else {
            null
        }
        line.words.map { word ->
            // A number in right-to-left text follows the line, so a selection that ends on it ends at its left.
            val rtl = bidi != null && (bidi.getLevelAt(word.characters.first) % 2 != 0 ||
                bidi.paraLevel % 2 != 0 && line.text.substring(word.characters).none(Char::isLetter))
            SelectableWord(lineIndex, word.characters, word.bounds, rtl)
        }
    }
    return ResolvedTextOptions(corrected.map { AssistTextBlock(it.text, it.bounds) }, words)
}

/** Maps screen-space [SelectableWord] bounds into canvas coordinates for [viewport]. */
internal fun selectableWordCanvasRects(
    words: List<SelectableWord>,
    screen: PixelRegion,
    viewport: CropViewport,
): List<androidx.compose.ui.geometry.Rect> =
    words.map { viewport.toCanvas(it.bounds.mapBetween(screen, viewport.imageBounds)) }

/** Reports where this is in the overlay, and null once it is gone. */
@Composable
private fun Modifier.onPlacedInRoot(report: (ComposeRect?) -> Unit): Modifier {
    val current by rememberUpdatedState(report)
    DisposableEffect(Unit) { onDispose { current(null) } }
    return onGloballyPositioned { current(it.boundsInRoot()) }
}

/** How long Android keeps its clipboard preview up, with a second for its animations. */
private fun clipboardPreviewMillis(context: Context): Long =
    (context.getSystemService(AccessibilityManager::class.java)
        ?.getRecommendedTimeoutMillis(6_000, AccessibilityManager.FLAG_CONTENT_CONTROLS) ?: 6_000) + 1_000L

/** Visually silent polite live region for discrete overlay state changes (OCR ready, copy, selection). */
@Composable
private fun LiveAnnouncement(message: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(1.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
                if (message.isNotEmpty()) contentDescription = message
            },
    )
}

/** The standard 16 dp screen margin, so the corner controls clear the display's rounded corners. */
private val TOP_CONTROL_SIDE_MARGIN = 16.dp

/** Space between the status bar and the corner controls. */
private val TOP_CONTROL_TOP_MARGIN = 12.dp

/** Corner controls fade while a finger drags a selection or handle so text underneath can be read. */
internal const val CORNER_DRAG_ALPHA = 0.2f

/** A round X in the top-left corner, like other full-screen search overlays. */
@Composable
private fun CloseButton(onClose: () -> Unit, modifier: Modifier = Modifier) {
    val closeDesc = stringResource(R.string.overlay_close_description)
    val color = MaterialTheme.colorScheme.onSurface
    Surface(
        modifier,
        shape = CircleShape,
        color = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f),
        contentColor = color,
        shadowElevation = 2.dp,
    ) {
        IconButton(
            onClick = onClose,
            modifier = Modifier
                .size(48.dp)
                .semantics {
                    contentDescription = closeDesc
                    role = Role.Button
                },
        ) {
            Canvas(Modifier.size(18.dp)) {
                val stroke = 2.dp.toPx()
                drawLine(color, Offset.Zero, Offset(size.width, size.height), stroke, StrokeCap.Round)
                drawLine(color, Offset(size.width, 0f), Offset(0f, size.height), stroke, StrokeCap.Round)
            }
        }
    }
}

private val LockedCropBlur = 2.dp

/** While image results are open only the crop is drawn. Let Android blur the app below the translucent window. */
@Composable
private fun BlurBehindLockedCrop() {
    val window = LocalActivity.current?.window ?: return
    val radius = with(LocalDensity.current) { LockedCropBlur.roundToPx() }
    DisposableEffect(window, radius) {
        val previous = window.attributes.blurBehindRadius
        val wasEnabled = window.attributes.flags and FLAG_BLUR_BEHIND != 0
        window.attributes = window.attributes.apply {
            blurBehindRadius = radius
            flags = flags or FLAG_BLUR_BEHIND
        }
        onDispose {
            window.attributes = window.attributes.apply {
                blurBehindRadius = previous
                if (!wasEnabled) flags = flags and FLAG_BLUR_BEHIND.inv()
            }
        }
    }
}

@Composable
private fun ImageViewport(
    bitmap: Bitmap,
    imageSize: IntSize,
    imageRegion: PixelRegion,
    modifier: Modifier = Modifier,
    screenshotDescription: String? = null,
    dimAlpha: () -> Float = { 1f },
    uncoveredTop: Int = 0,
    content: @Composable BoxScope.(CropViewport) -> Unit,
) {
    val image = remember(bitmap) { bitmap.asImageBitmap() }
    var size by remember { mutableStateOf(IntSize.Zero) }
    Box(modifier.clipToBounds().onSizeChanged { size = it }) {
        // Draw from the Canvas dimensions on the first frame. onSizeChanged state
        // reaches composition later and must not gate the captured background.
        Canvas(
            Modifier
                .fillMaxSize()
                .then(
                    if (screenshotDescription != null) {
                        Modifier.semantics {
                            traversalIndex = 1f
                            contentDescription = screenshotDescription
                        }
                    } else {
                        Modifier
                    },
                ),
        ) {
            if (bitmap.isRecycled || this.size.width <= 0f || this.size.height <= 0f) return@Canvas
            val viewport = CropViewport(imageSize, IntSize(this.size.width.roundToInt(), this.size.height.roundToInt()), uncoveredTop)
            drawViewportImage(image, viewport, imageRegion, uncoveredTop)
            if (imageRegion != viewport.imageBounds) drawCropHalo(viewport.toCanvas(imageRegion))
            val minDim = minOf(this.size.width, this.size.height)
            if (minDim > 0f) {
                val scaleX = if (this.size.width >= this.size.height) this.size.width / minDim else 1f
                val scaleY = if (this.size.height > this.size.width) this.size.height / minDim else 1f
                val brush = Brush.radialGradient(
                    0.00f to Color.Black.copy(alpha = DIM_CENTER_ALPHA),
                    0.45f to Color.Black.copy(alpha = DIM_MID_ALPHA),
                    0.72f to Color.Black.copy(alpha = DIM_EDGE_ALPHA),
                    1.00f to Color.Black.copy(alpha = DIM_CORNER_ALPHA),
                    center = center,
                    radius = minDim * 0.72f,
                )
                clipRect {
                    scale(scaleX = scaleX, scaleY = scaleY, pivot = center) {
                        drawRect(brush, alpha = dimAlpha().coerceIn(0f, 1f))
                    }
                }
            }
        }
        if (size.width > 0 && size.height > 0) {
            val viewport = remember(imageSize, size, uncoveredTop) { CropViewport(imageSize, size, uncoveredTop) }
            content(viewport)
        }
    }
}

internal fun DrawScope.drawViewportImage(
    image: ImageBitmap,
    viewport: CropViewport,
    region: PixelRegion,
    uncoveredTop: Int,
) {
    val destination = viewport.toCanvas(region)
    // The full capture needs opaque letterboxing. Once scrubbed, let the translucent
    // activity show the app through the same scrim that surrounded the adjustable crop.
    val backing = if (region == viewport.imageBounds) Color.Black else CropScrim
    clipRect(top = uncoveredTop.toFloat()) {
        drawRect(backing)
        drawImage(
            image,
            dstOffset = IntOffset(destination.left.roundToInt(), destination.top.roundToInt()),
            dstSize = IntSize(
                destination.width.roundToInt().coerceAtLeast(1),
                destination.height.roundToInt().coerceAtLeast(1),
            ),
        )
    }
}

/** Subtle screenshot dimming beneath selection/lasso/cards, slightly brighter at center than edges. */
private const val DIM_CENTER_ALPHA = 0.045f
private const val DIM_MID_ALPHA = 0.055f
private const val DIM_EDGE_ALPHA = 0.085f
private const val DIM_CORNER_ALPHA = 0.11f

private data class LockedCrop(
    val bitmap: Bitmap,
    val originalSize: IntSize,
    val region: PixelRegion,
)

private fun hasPossibleRtl(text: String): Boolean {
    for (i in text.indices) {
        if (text[i] >= '\u0590') return true
    }
    return false
}

internal fun cropOcrLines(lines: List<OcrLine>, region: PixelRegion): List<OcrLine> {
    if (lines.isEmpty() || region.width <= 0 || region.height <= 0) return emptyList()
    return lines.mapNotNull { line ->
        val kept = line.words.mapNotNull { word ->
            val bounds = word.bounds
            val overlap = bounds.intersection(region) ?: return@mapNotNull null
            val wordArea = bounds.width.toLong() * bounds.height
            val overlapArea = overlap.width.toLong() * overlap.height
            val centerX = (bounds.left + bounds.right) / 2
            val centerY = (bounds.top + bounds.bottom) / 2
            val centerInside = centerX in region.left until region.right &&
                centerY in region.top until region.bottom
            if (!centerInside && overlapArea * 2 < wordArea) return@mapNotNull null
            val text = line.text.substring(word.characters)
            text to overlap.translated(-region.left, -region.top)
        }
        if (kept.isEmpty()) return@mapNotNull null
        val words = ArrayList<OcrWord>(kept.size)
        val text = buildString {
            kept.forEachIndexed { index, (wordText, translatedBounds) ->
                if (index > 0) append(' ')
                val start = length
                append(wordText)
                words += OcrWord(start until length, translatedBounds)
            }
        }
        OcrLine(text, words)
    }
}

internal fun copyCrop(screenshot: Bitmap, region: PixelRegion): Bitmap? =
    screenshot.withSoftwarePixels { source ->
        val crop = createBitmap(region.width, region.height)
        val from = Rect(region.left, region.top, region.right, region.bottom)
        val to = Rect(0, 0, region.width, region.height)
        android.graphics.Canvas(crop).drawBitmap(source, from, to, Paint())
        crop
    }

internal inline fun <T> Bitmap.withSoftwarePixels(read: (Bitmap) -> T): T? {
    if (config != Bitmap.Config.HARDWARE) return read(this)
    val software = copy(Bitmap.Config.ARGB_8888, true) ?: return null
    try {
        return read(software)
    } finally {
        software.scrubAndRecycle()
    }
}

private fun Bitmap.scrubAndRecycle() {
    if (isMutable) eraseColor(android.graphics.Color.TRANSPARENT)
    recycle()
}
