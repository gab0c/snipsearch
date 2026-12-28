package com.snipsearch.ui.overlay

import android.app.Activity
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.content.res.Configuration
import android.net.Uri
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
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.ui.theme.SnipTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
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
        translateButtonExposesOtherServicesAsCustomActions()
        qrLinkChipWithoutBrowserLeavesLinkInertAndCopyEnabled()
        singleLinkBesideSelectedTextOpensDirectlyWithoutInspectDialog()
        qrLinkChipTwoPartActionsAndMaskedNonLinkCodes()
        theLanguageBarKeepsOneRowAtAnySizeAndNamesLanguagesInFull()
        cropBoxAndCornerHandlesExposeLabelsRolesTargetsAndNudgeActions()
        cropNodesStayOverTheirCornersInRightToLeftLayoutsAndSpeakAtTheEdge()
        resultsSheetHeaderFailureAndLoadingSemanticsAndLargeFontLayout()
        sessionNoticeUsesPoliteLiveRegion()
    }

    private fun closeControlHasLabelRoleAndMinimumTouchTarget() = withMountedCompose({
        OverlayScreen(
            screenshot = null,
            assistStructures = emptyList(),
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
        var searched: SearchEngine? = null
        val entities = listOf(
            DetectedEntity(EntityKind.COUPON, "SAVE20"),
        )
        withMountedCompose({
            SelectionActionsBubble(
                entities = entities,
                engine = SearchEngine.DUCKDUCKGO,
                engines = SearchEngine.text,
                onSearch = { searched = it },
                onCopy = { copiedCount++ },
                onExternalAction = {},
                onCopied = { if (it) copiedCount++ },
            )
        }) { activity, nodes ->
            val minPx = (48f * activity.resources.displayMetrics.density).toInt()
            val expectedLabels = listOf(
                activity.getString(R.string.overlay_search_with, "DuckDuckGo"),
                activity.getString(R.string.overlay_copy_text),
                activity.getString(R.string.overlay_copy_coupon, "SAVE20"),
            )
            for (label in expectedLabels) {
                val button = nodes.single { it.description == label }
                assertEquals(label, Role.Button, button.config.getOrNull(SemanticsProperties.Role))
                assertTrue("$label width ${button.boundsInRoot.width}", button.boundsInRoot.width >= minPx - 1)
                assertTrue("$label height ${button.boundsInRoot.height}", button.boundsInRoot.height >= minPx - 1)
            }
            // The other engines are actions on Search, for screen readers that can't hold and drag.
            val search = nodes.single { it.description == activity.getString(R.string.overlay_search_with, "DuckDuckGo") }
            assertEquals(
                listOf("Google", "Brave Search", "Startpage").map { activity.getString(R.string.overlay_search_with, it) },
                search.config[SemanticsActions.CustomActions].map { it.label },
            )
            assertTrue(search.config[SemanticsActions.CustomActions][2].action())
            assertEquals(SearchEngine.STARTPAGE, searched)
            val coupon = nodes.single { it.description == activity.getString(R.string.overlay_copy_coupon, "SAVE20") }
            assertTrue(requireNotNull(coupon.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, copiedCount)
        }
    }

    private fun translateButtonExposesOtherServicesAsCustomActions() {
        var picked = ""
        val services = listOf(
            TranslateService(R.string.translate_google, R.drawable.ic_translate) { picked = "google" },
        )
        withMountedCompose({
            TranslateButton(R.string.translate_on_device, services, onClick = { picked = "local" }, modifier = Modifier)
        }) { activity, nodes ->
            val button = nodes.single { it.config.getOrNull(SemanticsProperties.Role) == Role.Button }
            val actions = button.config[SemanticsActions.CustomActions]
            assertEquals(
                listOf(activity.getString(R.string.translate_screen_with, activity.getString(R.string.translate_google))),
                actions.map { it.label },
            )
            assertTrue(actions.single().action())
            assertEquals("google", picked)
        }
    }

    private fun theLanguageBarKeepsOneRowAtAnySizeAndNamesLanguagesInFull() {
        val translator = object : ScreenTranslator {
            override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) =
                callback(TranslationResult.Success(request.texts, if (request.source == "auto") mapOf("zh-CN" to 3, "fr" to 1) else emptyMap()))
            override fun close() = Unit
        }
        val provider = TranslationProvider("fake", R.string.translate_screen, remote = false) { _, _ -> translator }
        for ((width, scale) in listOf(320 to 2f, 320 to 1f, 411 to 1.3f)) for (direction in LayoutDirection.entries) {
            lateinit var state: ScreenTranslation
            withMountedCompose({
                val context = LocalContext.current
                state = remember {
                    ScreenTranslation(context, CoroutineScope(Dispatchers.Unconfined), listOf(provider)) { false }.apply {
                        open(listOf(TranslationBlock("Travel notes", PixelRegion(20, 40, 180, 70))))
                    }
                }
                CompositionLocalProvider(
                    LocalLayoutDirection provides direction,
                    LocalDensity provides Density(LocalDensity.current.density, scale),
                ) { Box(Modifier.width(width.dp).fillMaxHeight()) { TranslationControls(state) } }
            }) { activity, nodes ->
                val case = "$width dp, text $scale, $direction"
                val source = nodes.single { it.description == activity.getString(R.string.translate_source_detected, "Chinese (Simplified) and French") }
                val target = nodes.single { it.description == activity.getString(R.string.translate_target, "English") }
                val back = nodes.single { it.description == activity.getString(R.string.translate_exit) }
                val row = listOf(source, target, back).map { it.boundsInWindow }.let { if (direction == LayoutDirection.Ltr) it else it.reversed() }
                assertTrue("$case: $row", row.zipWithNext().all { (left, right) -> left.right <= right.left })
                assertTrue("$case: $row", row.all { it.top < row[0].bottom && it.bottom > row[0].top })
                assertEquals(case, source.boundsInWindow.height, target.boundsInWindow.height, 1f)
                assertTrue(case, row.all { it.width >= 48 * activity.resources.displayMetrics.density - 1 })
                assertEquals(
                    listOf(activity.getString(R.string.translate_from_language, "Chinese (Simplified)"), activity.getString(R.string.translate_from_language, "French")),
                    source.config[SemanticsActions.CustomActions].map { it.label },
                )
                assertTrue(source.config[SemanticsActions.CustomActions][1].action())
                assertEquals("fr", state.source)
            }
        }
    }

    private fun singleLinkBesideSelectedTextOpensDirectlyWithoutInspectDialog() {
        var externalActions = 0
        val url = "http://example.org/docs/guide?ref=1"
        val entities = listOf(DetectedEntity(EntityKind.URL, url))
        withMountedCompose({
            SelectionActionsBubble(
                entities = entities,
                engine = SearchEngine.DUCKDUCKGO,
                engines = SearchEngine.text,
                onSearch = {},
                onCopy = {},
                onExternalAction = { externalActions++ },
                onCopied = {},
            )
        }, beforeMount = ::registerSyntheticBrowser) { activity, nodes ->
            val linkButton = nodes.single {
                it.description == activity.getString(R.string.overlay_open_destination, url)
            }
            assertEquals(Role.Button, linkButton.config.getOrNull(SemanticsProperties.Role))
            assertTrue(requireNotNull(linkButton.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, externalActions)
            assertEquals(url, shadowOf(activity).nextStartedActivity?.dataString)
        }
    }

    private fun qrLinkChipTwoPartActionsAndMaskedNonLinkCodes() {
        val url = "http://example.org/very-long-link-for-accessibility-check?secret=ignored"
        val barcode = "0123456789012"
        val viewport = CropViewport(IntSize(1080, 2340), IntSize(320, 460))
        val codes = listOf(
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, url), PixelRegion(100, 300, 300, 500)),
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, "WIFI:S:Cafe;P:private;;"), PixelRegion(100, 700, 300, 900)),
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, "otpauth://totp/user?secret=private"), PixelRegion(100, 1100, 300, 1300)),
            ScreenCode(DetectedEntity(EntityKind.QR_CODE, "Meeting Room B"), PixelRegion(100, 1500, 300, 1700)),
            ScreenCode(DetectedEntity(EntityKind.BARCODE, barcode), PixelRegion(100, 1900, 300, 2100)),
        )
        var copiedCallbacks = 0
        var externalActions = 0
        withMountedCompose({
            ScreenCodeLinkLayer(
                codes = codes,
                viewport = viewport,
                onExternalAction = { externalActions++ },
                modifier = Modifier.fillMaxSize(),
                onCopied = { if (it) copiedCallbacks++ },
            )
        }, beforeMount = ::registerSyntheticBrowser) { activity, nodes ->
            val minPx = (48f * activity.resources.displayMetrics.density).toInt()
            // Link side opens directly; sibling copy button copies the original URL.
            val linkNode = nodes.single { it.description == activity.getString(R.string.overlay_open_destination, url) }
            assertEquals(Role.Button, linkNode.config.getOrNull(SemanticsProperties.Role))
            assertEquals(activity.getString(R.string.overlay_open_link), linkNode.config.getOrNull(SemanticsActions.OnClick)?.label)
            assertEquals(activity.getString(R.string.overlay_copy_link), linkNode.config.getOrNull(SemanticsActions.OnLongClick)?.label)
            assertTrue(linkNode.boundsInRoot.width >= minPx - 1 && linkNode.boundsInRoot.height >= minPx - 1)
            assertTrue("No HTTP label anywhere on chips", nodes.none { it.config.toString().contains("HTTP") })

            val copyNode = nodes.single { it.description == activity.getString(R.string.overlay_copy_link_to, "example.org") }
            assertEquals(Role.Button, copyNode.config.getOrNull(SemanticsProperties.Role))
            assertTrue(copyNode.boundsInRoot.width >= minPx - 1 && copyNode.boundsInRoot.height >= minPx - 1)
            assertTrue(linkNode.boundsInRoot.right < copyNode.boundsInRoot.left)
            assertTrue(requireNotNull(copyNode.config[SemanticsActions.OnClick].action).invoke())
            val clipboard = activity.getSystemService(ClipboardManager::class.java)
            assertEquals(url, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(false, clipboard?.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false))
            assertEquals(1, copiedCallbacks)

            assertTrue(requireNotNull(linkNode.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, externalActions)
            assertEquals(url, shadowOf(activity).nextStartedActivity?.dataString)

            // Wi-Fi and login codes stay masked (never "Hidden") and copy with EXTRA_IS_SENSITIVE.
            val wifiNode = nodes.single { it.description == activity.getString(R.string.overlay_copy_wifi, "Cafe") }
            assertTrue(requireNotNull(wifiNode.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(true, clipboard?.primaryClipDescription?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false))
            assertEquals(2, copiedCallbacks)

            assertTrue(nodes.any { it.description == activity.getString(R.string.overlay_copy_value, activity.getString(R.string.overlay_login_code)) })
            assertTrue(nodes.any { it.description == activity.getString(R.string.overlay_copy_value, "Meeting Room B") })
            assertTrue(nodes.none { it.config.toString().contains("private") })
            assertTrue(nodes.none { it.config.toString().contains("Hidden") })

            val barcodeNode = nodes.single { it.description == activity.getString(R.string.overlay_copy_barcode_value, barcode) }
            assertEquals(Role.Button, barcodeNode.config.getOrNull(SemanticsProperties.Role))
            assertTrue(barcodeNode.boundsInRoot.width >= minPx - 1 && barcodeNode.boundsInRoot.height >= minPx - 1)
            assertTrue(requireNotNull(barcodeNode.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(barcode, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(3, copiedCallbacks)

            assertTrue(requireNotNull(linkNode.config[SemanticsActions.OnLongClick].action).invoke())
            assertEquals(url, clipboard?.primaryClip?.getItemAt(0)?.text?.toString())
            assertEquals(4, copiedCallbacks)
            assertEquals(1, externalActions)
        }
    }

    private fun qrLinkChipWithoutBrowserLeavesLinkInertAndCopyEnabled() {
        val url = "https://example.org/docs"
        val viewport = CropViewport(IntSize(1080, 2340), IntSize(1080, 2340))
        val codes = listOf(ScreenCode(DetectedEntity(EntityKind.QR_CODE, url), PixelRegion(100, 300, 300, 500)))
        var copiedCallbacks = 0
        withMountedCompose({
            ScreenCodeLinkLayer(
                codes = codes,
                viewport = viewport,
                onExternalAction = {},
                modifier = Modifier.fillMaxSize(),
                onCopied = { if (it) copiedCallbacks++ },
            )
        }) { activity, nodes ->
            // Link label is present for reading but has no OnClick action when no browser exists.
            val inertLink = nodes.single { it.description == url }
            assertEquals(null, inertLink.config.getOrNull(SemanticsActions.OnClick))
            val copyNode = nodes.single { it.description == activity.getString(R.string.overlay_copy_link_to, "example.org") }
            assertTrue(requireNotNull(copyNode.config[SemanticsActions.OnClick].action).invoke())
            assertEquals(1, copiedCallbacks)
        }
    }

    private fun cropBoxAndCornerHandlesExposeLabelsRolesTargetsAndNudgeActions() {
        val viewport = CropViewport(IntSize(1000, 2000), IntSize(1000, 2000))
        val initial = PixelRegion(200, 400, 700, 1100)
        var latest = initial
        var cleared = false
        withMountedCompose({
            AdjustableCropBox(
                region = initial,
                viewport = viewport,
                onChange = { latest = it },
                modifier = Modifier.fillMaxSize(),
                onClear = { cleared = true },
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

            val clear = boxNode.config[SemanticsActions.CustomActions]
                .single { it.label == activity.getString(R.string.overlay_clear_image_selection) }
            assertTrue(clear.action())
            assertTrue("Clearing ends the image selection", cleared)
        }
    }

    private fun cropNodesStayOverTheirCornersInRightToLeftLayoutsAndSpeakAtTheEdge() {
        val viewport = CropViewport(IntSize(1000, 2000), IntSize(1000, 2000))
        val spoken = mutableListOf<String>()
        var changes = 0
        withMountedCompose({
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                AdjustableCropBox(PixelRegion(0, 400, 300, 900), viewport, { changes++ }, Modifier.fillMaxSize(), onAnnounce = spoken::add)
            }
        }) { activity, nodes ->
            val box = nodes.single { it.description == activity.getString(R.string.overlay_crop_box_description) }
            assertEquals(150f, box.boundsInRoot.center.x, 2f)
            val right = nodes.single { it.description == activity.getString(R.string.overlay_crop_handle_bottom_right) }
            assertEquals(300f, right.boundsInRoot.center.x, 2f)
            assertEquals(900f, right.boundsInRoot.center.y, 2f)
            val atLeft = activity.getString(R.string.overlay_crop_at_left)
            assertEquals(
                listOf(activity.getString(R.string.overlay_crop_size, 30, 25), activity.getString(R.string.overlay_crop_position, 0, 20), atLeft).joinToString(". "),
                box.config.getOrNull(SemanticsProperties.StateDescription),
            )
            val moveLeft = box.config[SemanticsActions.CustomActions].single { it.label == activity.getString(R.string.overlay_crop_move_left) }
            assertTrue(moveLeft.action())
            assertEquals(listOf(atLeft), spoken)
            assertEquals(0, changes)
        }
    }

    private fun resultsSheetHeaderFailureAndLoadingSemanticsAndLargeFontLayout() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        var loadingState = true
        var failedState = false
        var closed = false
        val session = object : ResultsSheetSession {
            override val isOpen get() = !closed
            override val failed get() = failedState
            override val loading get() = loadingState
            override val target get() = "https://example.org/?q=test"
            override val browserLabel get() = R.string.overlay_open_browser
            override fun problem(context: android.content.Context) =
                SheetProblem("Synthetic problem", "Check your connection.", listOf(SheetAction(R.string.overlay_retry) {}))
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
        val sheet = ResultsSheet(activity, session, onHandoff = {})
        val column = sheet.getChildAt(0) as ViewGroup
        assertEquals(activity.getString(R.string.overlay_results_pane_title), column.accessibilityPaneTitle)
        val header = column.getChildAt(0) as ViewGroup
        val grip = header.getChildAt(0)
        val clear = header.getChildAt(1) as ImageButton
        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO, grip.importantForAccessibility)
        assertEquals(activity.getString(R.string.privacy_clear_session), clear.contentDescription)
        assertEquals(activity.getString(R.string.privacy_clear_session), clear.tooltipText)
        val browser = header.getChildAt(3) as Button
        assertEquals(activity.getString(R.string.overlay_open_browser), browser.contentDescription)
        assertEquals(browser.contentDescription, browser.tooltipText)
        assertTrue(browser.isFocusable && browser.isClickable)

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
                it.label == activity.getString(R.string.overlay_back_to_selection)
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
        sheet.updateContent(SheetThemeColors.DefaultDark)
        assertEquals(activity.getString(R.string.overlay_results_loaded), statusView.text.toString())

        failedState = true
        sheet.updateContent(SheetThemeColors.DefaultDark)
        val failureLiveRegions = descendants(sheet).filter {
            it.contentDescription?.toString() == "Synthetic problem. Check your connection."
        }.toList()
        val failureRegion = failureLiveRegions.single()
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, failureRegion.accessibilityLiveRegion)
        val retry = arrayListOf<View>().also { sheet.findViewsWithText(it, activity.getString(R.string.overlay_retry), View.FIND_VIEWS_WITH_TEXT) }.single() as Button
        val minPx = (48f * activity.resources.displayMetrics.density).toInt()
        assertTrue(retry.minWidth >= minPx && retry.minHeight >= minPx)

        // Verify Back to crop does not collide with Clear Session at font scale 2.0 on a narrow 360 dp viewport.
        val largeConfig = Configuration(activity.resources.configuration).apply { fontScale = 2.0f }
        val largeContext = activity.createConfigurationContext(largeConfig)
        val largeSheet = visualResultsSheet(largeContext, VisualSearchSession(largeContext), View(largeContext), onBack = {}) {}
        val widthPx = (360 * largeContext.resources.displayMetrics.density).toInt()
        val heightPx = (640 * largeContext.resources.displayMetrics.density).toInt()
        largeSheet.measure(
            View.MeasureSpec.makeMeasureSpec(widthPx, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(heightPx, View.MeasureSpec.EXACTLY),
        )
        largeSheet.layout(0, 0, widthPx, heightPx)
        val largeHeader = (largeSheet.getChildAt(0) as ViewGroup).getChildAt(0) as ViewGroup
        val largeBack = largeHeader.getChildAt(2)
        val largeClear = largeHeader.getChildAt(1)
        assertEquals(largeContext.getString(R.string.visual_cancel), largeBack.contentDescription)
        assertTrue("Back to crop right ${largeBack.right} must not overlap Clear left ${largeClear.left}", largeBack.right <= largeClear.left)
        assertTrue("Header height ${largeHeader.height} must fit Back to crop ${largeBack.bottom}", largeHeader.height >= largeBack.bottom)

        // ACTION_DISMISS closes the sheet for TalkBack users.
        assertTrue(header.performAccessibilityAction(AccessibilityNodeInfo.ACTION_DISMISS, null))
        assertTrue(closed)
    }

    private fun sessionNoticeUsesPoliteLiveRegion() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val root = LayoutInflater.from(activity).inflate(R.layout.session_overlay, FrameLayout(activity), false)
        val notice = root.findViewById<TextView>(R.id.session_notice)
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, notice.accessibilityLiveRegion)
    }

    private fun registerSyntheticBrowser(activity: ComponentActivity) {
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "example.browser"
                name = "example.browser.Main"
                exported = true
                applicationInfo = ApplicationInfo().apply { packageName = "example.browser" }
            }
        }
        for (scheme in listOf("http", "https")) {
            val probe = Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)
            shadowOf(activity.packageManager).setResolveInfosForIntent(probe, listOf(info))
        }
    }

    private fun withMountedCompose(
        content: @Composable () -> Unit,
        beforeMount: (ComponentActivity) -> Unit = {},
        verify: (ComponentActivity, List<SemanticsNode>) -> Unit,
    ) {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        try {
            beforeMount(activity)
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
