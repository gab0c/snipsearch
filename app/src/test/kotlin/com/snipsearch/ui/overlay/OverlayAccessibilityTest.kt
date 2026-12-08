package com.snipsearch.ui.overlay

import android.app.Activity
import android.content.ClipboardManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.IntSize
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.AssistTextBlock
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.OcrLine
import com.snipsearch.extraction.OcrWord
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.search.ProviderResult
import com.snipsearch.search.SearchQueryBuilder
import com.snipsearch.ui.theme.SnipTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.time.Duration

/**
 * Verifies Compose and View accessibility semantics across overlay controls, live regions,
 * custom actions, touch targets, and font-scale 2.0 sheet layout without relying on recomposition.
 */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class OverlayAccessibilityTest {
    /**
     * One test drives every mounted Compose check in sequence so Robolectric's shared Compose
     * frame clock stays deterministic across the full test suite.
     */
    @Test fun overlayControlsLiveRegionsAndActionsAreAccessible() {
        closeControlHasLabelRoleAndMinimumTouchTarget()
        selectionToolbarLabelsRolesAndCopyConfirmation()
        qrLinkChipExposesCopyCustomActionAndBarcodeCopiesOnTap()
        cropBoxAndCornerHandlesExposeLabelsRolesTargetsAndNudgeActions()
        lassoCanvasExposesDescriptionAndSelectRegionAction()
        selectTextButtonWaitsForOcrAndNeverAutoSearches()
        visualSearchStatusUsesPoliteLiveRegionAndMinimumRetryTarget()
        resultsSheetHeaderFailureAndLoadingSemanticsAndLargeFontLayout()
        sessionNoticeUsesPoliteLiveRegion()
    }

    private fun closeControlHasLabelRoleAndMinimumTouchTarget() = withMountedCompose({
        OverlayScreen(
            screenshot = null,
            assistStructures = emptyList(),
            onScreenshotConsumed = {},
            onDismiss = {},
        )
    }) { activity, nodes ->
        val minPx = (48f * activity.resources.displayMetrics.density).toInt()
        val close = nodes.single { it.description == activity.getString(R.string.overlay_close_description) }
        assertEquals(Role.Button, close.config.getOrNull(SemanticsProperties.Role))
        assertTrue("Close width ${close.boundsInRoot.width} < $minPx", close.boundsInRoot.width >= minPx - 1)
        assertTrue("Close height ${close.boundsInRoot.height} < $minPx", close.boundsInRoot.height >= minPx - 1)
    }

    private fun selectionToolbarLabelsRolesAndCopyConfirmation() {
        var copiedCount = 0
        val entities = listOf(
            DetectedEntity(EntityKind.URL, "https://example.org/docs"),
            DetectedEntity(EntityKind.COUPON, "SAVE20"),
        )
        withMountedCompose({
            SelectionActionsBubble(
                entities = entities,
                onSearch = {},
                onCopy = { copiedCount++ },
                onExternalAction = {},
                onCopied = { copiedCount++ },
            )
        }) { activity, nodes ->
            val minPx = (48f * activity.resources.displayMetrics.density).toInt()
            val expectedLabels = listOf(
                activity.getString(R.string.overlay_search_text),
                activity.getString(R.string.overlay_copy_text),
                activity.getString(R.string.overlay_open_url, "https://example.org/docs"),
                activity.getString(R.string.overlay_copy_coupon, "SAVE20"),
            )
            for (label in expectedLabels) {
                val button = nodes.single { it.description == label }
                assertEquals(label, Role.Button, button.config.getOrNull(SemanticsProperties.Role))
                assertTrue("$label width ${button.boundsInRoot.width}", button.boundsInRoot.width >= minPx - 1)
                assertTrue("$label height ${button.boundsInRoot.height}", button.boundsInRoot.height >= minPx - 1)
            }
            val coupon = nodes.single { it.description == activity.getString(R.string.overlay_copy_coupon, "SAVE20") }
            assertTrue(requireNotNull(coupon.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, copiedCount)
        }
    }

    private fun qrLinkChipExposesCopyCustomActionAndBarcodeCopiesOnTap() {
        val url = "https://example.org/very-long-link-for-accessibility-check"
        val barcode = "0123456789012"
        val viewport = CropViewport(IntSize(1080, 2340), IntSize(1080, 2340))
        val codes = listOf(
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, url), PixelRegion(100, 300, 300, 500)),
            ScreenCode(DetectedEntity(EntityKind.BARCODE, barcode), PixelRegion(100, 700, 300, 900)),
        )
        var copiedCallbacks = 0
        withMountedCompose({
            ScreenCodeLinkLayer(
                codes = codes,
                viewport = viewport,
                onExternalAction = {},
                modifier = Modifier.fillMaxSize(),
                onCopied = { copiedCallbacks++ },
            )
        }) { activity, nodes ->
            val minPx = (48f * activity.resources.displayMetrics.density).toInt()
            val linkNode = nodes.single { it.description == activity.getString(R.string.overlay_code_link_description, url) }
            assertEquals(Role.Button, linkNode.config.getOrNull(SemanticsProperties.Role))
            assertEquals(activity.getString(R.string.overlay_open_link), linkNode.config.getOrNull(SemanticsActions.OnClick)?.label)
            assertEquals(activity.getString(R.string.overlay_copy_link), linkNode.config.getOrNull(SemanticsActions.OnLongClick)?.label)
            assertTrue(linkNode.boundsInRoot.width >= minPx - 1 && linkNode.boundsInRoot.height >= minPx - 1)
            val copyCustom = linkNode.config.getOrNull(SemanticsActions.CustomActions)
                .orEmpty()
                .single { it.label == activity.getString(R.string.overlay_copy_link) }
            assertTrue(copyCustom.action())
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(1, copiedCallbacks)

            val barcodeNode = nodes.single { it.description == activity.getString(R.string.overlay_code_barcode_description, barcode) }
            assertEquals(Role.Button, barcodeNode.config.getOrNull(SemanticsProperties.Role))
            assertTrue(barcodeNode.boundsInRoot.width >= minPx - 1 && barcodeNode.boundsInRoot.height >= minPx - 1)
            assertTrue(requireNotNull(barcodeNode.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(barcode, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(2, copiedCallbacks)
        }
    }

    private fun cropBoxAndCornerHandlesExposeLabelsRolesTargetsAndNudgeActions() {
        val viewport = CropViewport(IntSize(1000, 2000), IntSize(1000, 2000))
        val initial = PixelRegion(200, 400, 700, 1100)
        var latest = initial
        withMountedCompose({
            AdjustableCropBox(
                region = initial,
                viewport = viewport,
                onChange = { latest = it },
                modifier = Modifier.fillMaxSize(),
            )
        }) { activity, nodes ->
            val minPx = (48f * activity.resources.displayMetrics.density).toInt()
            val boxNode = nodes.single { it.description == activity.getString(R.string.overlay_crop_box_description) }
            val moveRight = boxNode.config[SemanticsActions.CustomActions]
                .single { it.label == activity.getString(R.string.overlay_crop_move_right) }
            assertTrue(moveRight.action())
            assertTrue("Box move right updated left", latest.left > initial.left)
            assertEquals(initial.width, latest.width)

            latest = initial
            for (corner in CropCorner.entries) {
                val label = activity.getString(corner.labelRes)
                val handle = nodes.single { it.description == label }
                assertEquals(label, Role.Button, handle.config.getOrNull(SemanticsProperties.Role))
                assertTrue("$label width", handle.boundsInRoot.width >= minPx - 1)
                assertTrue("$label height", handle.boundsInRoot.height >= minPx - 1)
                val actions = handle.config[SemanticsActions.CustomActions]
                assertEquals(4, actions.size)
            }
            val topLeft = nodes.single { it.description == activity.getString(R.string.overlay_crop_handle_top_left) }
            val moveDown = topLeft.config[SemanticsActions.CustomActions]
                .single { it.label == activity.getString(R.string.overlay_crop_move_down) }
            assertTrue(moveDown.action())
            assertTrue("Top-left handle move down increased top", latest.top > initial.top)
        }
    }

    private fun lassoCanvasExposesDescriptionAndSelectRegionAction() {
        val viewport = CropViewport(IntSize(1000, 2000), IntSize(1000, 2000))
        var selected: PixelRegion? = null
        withMountedCompose({
            GestureLassoCanvas(viewport, onSelect = { selected = it }, modifier = Modifier.fillMaxSize())
        }) { activity, nodes ->
            val canvas = nodes.single { it.description == activity.getString(R.string.overlay_lasso_description) }
            val selectAction = canvas.config[SemanticsActions.CustomActions]
                .single { it.label == activity.getString(R.string.overlay_select_image_action) }
            assertTrue(selectAction.action())
            val region = selected
            assertNotNull(region)
            assertTrue(region!!.width > 0 && region.height > 0)
        }
    }

    private fun selectTextButtonWaitsForOcrAndNeverAutoSearches() {
        val bitmap = Bitmap.createBitmap(1000, 2000, Bitmap.Config.ARGB_8888)
        val screen = PixelRegion(0, 0, 1000, 2000)
        val viewport = CropViewport(IntSize(1000, 2000), IntSize(1000, 2000))
        val ocrLines = listOf(
            OcrLine(
                text = "Hello world",
                words = listOf(
                    OcrWord(0 until 5, PixelRegion(100, 200, 250, 260)),
                    OcrWord(6 until 11, PixelRegion(270, 200, 420, 260)),
                ),
            ),
        )
        try {
            withMountedCompose({
                val search = rememberTextSearchSession()
                Box(Modifier.fillMaxSize()) {
                    TextSelection(
                        bitmap = bitmap,
                        region = screen,
                        structures = emptyList(),
                        displayId = 0,
                        screen = screen,
                        viewport = viewport,
                        ocrLines = ocrLines,
                        ocrComplete = false,
                        codes = emptyList(),
                        links = emptyList(),
                        timing = null,
                        search = search,
                        onDismiss = {},
                        onAnnounce = {},
                        onCopied = {},
                        accessibilityEnabled = true,
                    )
                }
            }) { activity, nodes ->
                val screenshot = nodes.single { it.description == activity.getString(R.string.overlay_screenshot_scanning) }
                assertEquals(LiveRegionMode.Polite, screenshot.config.getOrNull(SemanticsProperties.LiveRegion))
                assertFalse(SemanticsActions.OnClick in screenshot.config)
                assertFalse(nodes.any { activity.getString(R.string.overlay_select_text) in it.texts })
            }

            val announcements = mutableListOf<String>()
            var interactions = 0
            lateinit var searchSession: TextSearchSession
            withMountedCompose({
                searchSession = rememberTextSearchSession()
                Box(Modifier.fillMaxSize()) {
                    TextSelection(
                        bitmap = bitmap,
                        region = screen,
                        structures = emptyList(),
                        displayId = 0,
                        screen = screen,
                        viewport = viewport,
                        ocrLines = ocrLines,
                        ocrComplete = true,
                        codes = emptyList(),
                        links = emptyList(),
                        timing = null,
                        search = searchSession,
                        onDismiss = {},
                        onAnnounce = { announcements += it },
                        onCopied = {},
                        onSuggestCrop = {},
                        accessibilityEnabled = true,
                        onUserInteraction = { interactions++ },
                    )
                }
            }) { activity, nodes ->
                val expectedDesc = activity.resources.getQuantityString(R.plurals.overlay_screenshot_ready, 2, 2)
                val screenshot = nodes.single { it.description == expectedDesc }
                assertEquals(LiveRegionMode.Polite, screenshot.config.getOrNull(SemanticsProperties.LiveRegion))
                assertFalse(SemanticsActions.OnClick in screenshot.config)
                val button = nodes.single { activity.getString(R.string.overlay_select_text) in it.texts }
                val minPx = (48f * activity.resources.displayMetrics.density).toInt()
                assertEquals(Role.Button, button.config.getOrNull(SemanticsProperties.Role))
                assertTrue(button.boundsInRoot.width >= minPx - 1 && button.boundsInRoot.height >= minPx - 1)
                assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                assertEquals(1, interactions)
                assertEquals(listOf(activity.resources.getQuantityString(R.plurals.overlay_selected_words, 2, 2)), announcements)
                assertFalse("Selecting text must never auto-search", searchSession.isOpen)
            }
        } finally {
            bitmap.recycle()
        }
    }

    @Test fun oversizedSelectionFallsBackToSearchableText() {
        val bounds = PixelRegion(0, 0, 1, 1)
        val oversizedWord = "x".repeat(SearchQueryBuilder.MAX_QUERY_LENGTH + 1)
        val options = ResolvedTextOptions(
            blocks = listOf(AssistTextBlock("First line", bounds), AssistTextBlock(oversizedWord, bounds)),
            words = listOf(
                SelectableWord(0, 0..4, bounds, false),
                SelectableWord(0, 6..9, bounds, false),
                SelectableWord(1, oversizedWord.indices, bounds, false),
            ),
        )
        assertEquals(0..1, options.searchableSelection { SearchQueryBuilder.normalizeQuery(it) is ProviderResult.Valid })
    }

    private fun visualSearchStatusUsesPoliteLiveRegionAndMinimumRetryTarget() = withMountedCompose({
        VisualSearchStatus(message = "Visual search failed", onRetry = {})
    }) { activity, nodes ->
        val minPx = (48f * activity.resources.displayMetrics.density).toInt()
        val message = nodes.single { it.texts.contains("Visual search failed") }
        assertEquals(LiveRegionMode.Polite, message.config.getOrNull(SemanticsProperties.LiveRegion))
        val retry = nodes.single { it.texts.contains(activity.getString(R.string.visual_retry)) }
        assertEquals(Role.Button, retry.config.getOrNull(SemanticsProperties.Role))
        assertTrue(retry.boundsInRoot.width >= minPx - 1 && retry.boundsInRoot.height >= minPx - 1)
    }

    private fun resultsSheetHeaderFailureAndLoadingSemanticsAndLargeFontLayout() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var loadingState = true
        var failedState = false
        var closed = false
        var dismissed = false
        val session = object : ResultsSheetSession {
            override val isOpen get() = !closed
            override val failed get() = failedState
            override val loading get() = loadingState
            override val target get() = "https://example.org/?q=test"
            override val canClearSession get() = true
            override fun clearSession(onComplete: (Boolean) -> Unit) = onComplete(true)
            override fun noteInteraction() = Unit
            override fun canScrollPageUp() = false
            override fun renderInto(parent: ViewGroup, fallback: View) {
                if (failedState && fallback.parent !== parent) {
                    parent.removeAllViews()
                    (fallback.parent as? ViewGroup)?.removeView(fallback)
                    parent.addView(fallback)
                }
            }
            override fun close() { closed = true }
        }
        val sheet = ResultsSheet(activity, session, onDismiss = { dismissed = true })
        val column = sheet.getChildAt(0) as ViewGroup
        assertEquals(activity.getString(R.string.overlay_results_pane_title), column.accessibilityPaneTitle)
        val header = column.getChildAt(0) as ViewGroup
        val grip = header.getChildAt(0)
        val clear = header.getChildAt(1) as ImageButton
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, grip.importantForAccessibility)
        assertEquals(activity.getString(R.string.privacy_clear_session), clear.contentDescription)
        assertEquals(activity.getString(R.string.privacy_clear_session), clear.tooltipText)
        assertEquals(activity.getString(R.string.overlay_open_browser), (header.getChildAt(2) as TextView).text)

        val reducedInfo = AccessibilityNodeInfo()
        header.onInitializeAccessibilityNodeInfo(reducedInfo)
        assertEquals(Button::class.java.name, reducedInfo.className)
        assertEquals(activity.getString(R.string.overlay_results_state_reduced), reducedInfo.stateDescription)
        assertTrue(reducedInfo.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK &&
                it.label == activity.getString(R.string.overlay_results_action_expand)
        })
        assertTrue(reducedInfo.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_DISMISS &&
                it.label == activity.getString(R.string.overlay_results_action_close)
        })

        sheet.settle(ResultsPaneMode.FULL, animate = false)
        val fullInfo = AccessibilityNodeInfo()
        header.onInitializeAccessibilityNodeInfo(fullInfo)
        assertEquals(activity.getString(R.string.overlay_results_state_full), fullInfo.stateDescription)
        assertTrue(fullInfo.actionList.any {
            it.id == AccessibilityNodeInfo.ACTION_CLICK &&
                it.label == activity.getString(R.string.overlay_results_action_reduce)
        })

        val statusView = column.getChildAt(1) as TextView
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, statusView.accessibilityLiveRegion)
        assertEquals(1f, statusView.alpha, 0f)
        assertEquals(activity.getString(R.string.overlay_results_loading), statusView.text.toString())

        loadingState = false
        sheet.updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
        assertEquals(activity.getString(R.string.overlay_results_loaded), statusView.text.toString())

        failedState = true
        sheet.updateContent(0xff202124.toInt(), 0xffffffff.toInt(), 0xff9ccbff.toInt())
        val failureMessages = arrayListOf<View>()
        sheet.findViewsWithText(failureMessages, activity.getString(R.string.overlay_search_unavailable), View.FIND_VIEWS_WITH_TEXT)
        val failureMessage = failureMessages.single()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, failureMessage.accessibilityLiveRegion)

        // Verify Back to crop does not collide with Clear Session at font scale 2.0 on a narrow 360 dp viewport.
        val largeConfig = Configuration(activity.resources.configuration).apply { fontScale = 2.0f }
        val largeContext = activity.createConfigurationContext(largeConfig)
        val largeSheet = visualResultsSheet(largeContext, VisualSearchSession(largeContext), View(largeContext))
        val widthPx = (360 * largeContext.resources.displayMetrics.density).toInt()
        val heightPx = (640 * largeContext.resources.displayMetrics.density).toInt()
        largeSheet.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        largeSheet.layout(0, 0, widthPx, heightPx)
        val largeHeader = (largeSheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val largeBack = largeHeader.getChildAt(2) as TextView
        val largeClear = largeHeader.getChildAt(1)
        assertEquals(largeContext.getString(R.string.visual_cancel), largeBack.text)
        assertTrue("Back to crop right ${largeBack.right} must not overlap Clear left ${largeClear.left}", largeBack.right <= largeClear.left)
        assertTrue("Header height ${largeHeader.height} must fit Back to crop ${largeBack.bottom}", largeHeader.height >= largeBack.bottom)

        // ACTION_DISMISS closes the sheet for TalkBack users.
        assertTrue(header.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertTrue(closed)
        assertTrue(dismissed)
    }

    private fun sessionNoticeUsesPoliteLiveRegion() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = LayoutInflater.from(activity).inflate(R.layout.session_overlay, FrameLayout(activity), false)
        val notice = root.findViewById<TextView>(R.id.session_notice)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, notice.accessibilityLiveRegion)
    }

    private fun withMountedCompose(
        content: @Composable () -> Unit,
        verify: (ComponentActivity, List<SemanticsNode>) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            activity.setContent { SnipTheme { content() } }
            repeat(8) {
                Snapshot.sendApplyNotifications()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(32))
            }
            val root = descendants(activity.window.decorView).filterIsInstance<ViewRootForTest>().single()
            verify(activity, root.semanticsOwner.getAllSemanticsNodes(true))
        } finally {
            controller.pause().stop().destroy()
        }
    }

    private val SemanticsNode.texts: List<String>
        get() = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }

    private val SemanticsNode.description: String?
        get() = config.getOrNull(SemanticsProperties.ContentDescription)?.singleOrNull()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
        }
    }
}
