package com.snipsearch.ui.overlay

import android.graphics.Bitmap
import android.os.Looper
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.snipsearch.R
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.search.ScreenTranslator
import com.snipsearch.search.TranslationProvider
import com.snipsearch.search.TranslationRequest
import com.snipsearch.search.TranslationResult
import com.snipsearch.ui.theme.SnipTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode
import java.time.Duration
import kotlin.math.roundToInt

/** Drives the real pointer-input paths of a mounted crop box and language bar with framework touch events. */
@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AdjustableCropBoxGestureTest {
    private var unclaimedDowns = 0
    private class Mounted(
        val view: View,
        val viewport: CropViewport,
        val density: Float,
        val region: () -> PixelRegion,
        val changes: () -> Int,
        val close: () -> Unit,
    )

    private fun frames() = repeat(6) {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(16))
    }

    private fun descendants(view: View): List<View> = listOf(view) +
        if (view is ViewGroup) (0 until view.childCount).flatMap { descendants(view.getChildAt(it)) } else emptyList()

    /**
     * Mounts a crop box over a letterboxed image, with the box given in canvas dp. With [layered],
     * the box's gestures run first in a text layer's modifier chain, as in the overlay, and
     * [unclaimedDowns] counts the touches they leave to that layer.
     */
    private fun mount(image: IntSize, layered: Boolean = false, boxDp: (Float) -> PixelRegion): Mounted {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        val activity = controller.get()
        val density = activity.resources.displayMetrics.density
        var canvas by mutableStateOf(IntSize.Zero)
        var region by mutableStateOf<PixelRegion?>(null)
        var changes = 0
        activity.setContent {
            Box(Modifier.fillMaxSize().onSizeChanged { canvas = it }) {
                val current = region
                // As in ImageViewport, the viewport is remembered per size so the gesture is not restarted.
                val viewport = remember(canvas) { CropViewport(image, canvas) }
                if (canvas != IntSize.Zero && current != null) {
                    if (layered) {
                        AdjustableCropBox(current, viewport, {}, Modifier.fillMaxSize(), handleGestures = false)
                        Canvas(
                            Modifier.fillMaxSize()
                                .pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); unclaimedDowns++ } }
                                .then(rememberCropBoxGestures(current, viewport) { region = it; changes++ }),
                        ) {}
                    } else {
                        AdjustableCropBox(current, viewport, { region = it; changes++ }, Modifier.fillMaxSize())
                    }
                }
            }
        }
        frames()
        val viewport = CropViewport(image, canvas)
        region = boxDp(density / viewport.scale)
        frames()
        val view = descendants(activity.window.decorView).filterIsInstance<ComposeView>().single()
        return Mounted(view, viewport, density, { requireNotNull(region) }, { changes }) {
            controller.pause().stop().destroy()
        }
    }

    /** Presses at [from], moves through [path] in small steps, and releases at the last point. */
    private fun drag(m: Mounted, from: Offset, path: List<Offset> = emptyList()) = drag(m.view, from, path)

    private fun drag(view: View, from: Offset, path: List<Offset>) {
        // Real uptime stamps: frames() advances the sandbox clock between events.
        val down = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset) {
            val event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
            frames()
        }
        send(MotionEvent.ACTION_DOWN, from)
        var last = from
        for (target in path) {
            val steps = 12
            for (i in 1..steps) send(MotionEvent.ACTION_MOVE, last + (target - last) * (i / steps.toFloat()))
            last = target
        }
        send(MotionEvent.ACTION_UP, last)
    }

    /**
     * Presses [button], holds until its choices open, slides to [to] and lifts. The layer may not
     * recompose in a stalled Robolectric frame clock, so [fallback] places the choices when it didn't.
     */
    private fun hold(view: View, host: HoldChoicesHost, button: Offset, fallback: List<Rect>, to: () -> Offset) {
        val down = android.os.SystemClock.uptimeMillis()
        fun send(action: Int, at: Offset) {
            val event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, at.x, at.y, 0)
            view.dispatchTouchEvent(event)
            event.recycle()
            frames()
        }
        send(MotionEvent.ACTION_DOWN, button)
        // Compose times a long press on the real clock, in two steps that each resume on the looper.
        repeat(30) {
            if (host.open == null) {
                Thread.sleep(40)
                frames()
            }
        }
        val open = requireNotNull(host.open) { "choices open" }
        if (open.rects.isEmpty()) open.rects = fallback
        val target = to()
        for (i in 1..6) send(MotionEvent.ACTION_MOVE, button + (target - button) * (i / 6f))
        send(MotionEvent.ACTION_UP, target)
        assertEquals("choices close", null, host.open)
    }

    /** Sends one multi-pointer event; [pointers] lists (pointer id, position) in index order. */
    private fun touch(m: Mounted, down: Long, action: Int, pointers: List<Pair<Int, Offset>>) {
        val props = pointers.map { (id, _) ->
            MotionEvent.PointerProperties().apply { this.id = id; toolType = MotionEvent.TOOL_TYPE_FINGER }
        }.toTypedArray()
        val coords = pointers.map { (_, at) ->
            MotionEvent.PointerCoords().apply { x = at.x; y = at.y; pressure = 1f; size = 1f }
        }.toTypedArray()
        val event = MotionEvent.obtain(down, android.os.SystemClock.uptimeMillis(), action, pointers.size, props, coords,
            0, 0, 1f, 1f, 0, 0, android.view.InputDevice.SOURCE_TOUCHSCREEN, 0)
        m.view.dispatchTouchEvent(event)
        event.recycle()
        frames()
    }

    private fun indexed(action: Int, index: Int) = action or (index shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)

    /** Finger 0 presses at [a], optionally moves by [firstMove], hands off to finger 1 at [b], which moves by [secondMove]. */
    private fun handoff(m: Mounted, a: Offset, firstMove: Offset, b: Offset, secondMove: Offset) {
        val down = android.os.SystemClock.uptimeMillis()
        touch(m, down, MotionEvent.ACTION_DOWN, listOf(0 to a))
        for (i in 1..12) touch(m, down, MotionEvent.ACTION_MOVE, listOf(0 to a + firstMove * (i / 12f)))
        val a2 = a + firstMove
        touch(m, down, indexed(MotionEvent.ACTION_POINTER_DOWN, 1), listOf(0 to a2, 1 to b))
        touch(m, down, indexed(MotionEvent.ACTION_POINTER_UP, 0), listOf(0 to a2, 1 to b))
        for (i in 1..12) touch(m, down, MotionEvent.ACTION_MOVE, listOf(1 to b + secondMove * (i / 12f)))
        touch(m, down, MotionEvent.ACTION_UP, listOf(1 to b + secondMove))
    }

    private fun secondFingerTakingOverBeforeOrAfterSlopContinuesWithoutAJump() {
        val m = mount(IntSize(200, 300)) { px -> PixelRegion((40 * px).roundToInt(), (60 * px).roundToInt(), (160 * px).roundToInt(), (180 * px).roundToInt()) }
        try {
            val d = m.density
            val scale = m.viewport.scale
            // Before slop: finger 1 lands far from finger 0's press. Only its own travel may move the box.
            val original = m.region()
            val a = m.viewport.toCanvas(original).center
            handoff(m, a, Offset.Zero, a + Offset(60 * d, 40 * d), Offset(24 * d, 0f))
            val moved = m.region()
            assertEquals(original.width, moved.width)
            assertTrue("no vertical jump: $original -> $moved", kotlin.math.abs(moved.top - original.top) <= 1)
            assertTrue("no jump past the second finger's travel: $original -> $moved",
                moved.left - original.left in 1..((24 * d / scale).roundToInt() + 1))
            // After slop: finger 0's exact displacement, then finger 1's own travel, add up.
            val start = m.region()
            val c = m.viewport.toCanvas(start).center
            handoff(m, c, Offset(30 * d, 0f), c + Offset(-50 * d, 20 * d), Offset(0f, 25 * d))
            assertNear(shifted(start, 30 * d, 25 * d, scale), m.region(), "post-slop handoff")
        } finally { m.close() }
    }

    private fun shifted(region: PixelRegion, dx: Float, dy: Float, scale: Float) = PixelRegion(
        region.left + (dx / scale).roundToInt(), region.top + (dy / scale).roundToInt(),
        region.right + (dx / scale).roundToInt(), region.bottom + (dy / scale).roundToInt(),
    )

    /**
     * One test drives every scenario in sequence. Compose's main frame clock is process-wide, and a
     * fresh Robolectric sandbox restarts uptime, which would stall gesture resumption in a later test.
     */
    @Test fun mountedOverlayGestures() {
        interiorDragMovesWithExactFingerOffsetReversesAndClampsWithoutDrift()
        minimumAndSmallBoxesStillMoveFromTheirCoreWhileExteriorCornersResize()
        tapsAndOutsideDragsLeaveTheSelectionUnchanged()
        visualSearchCopiesThePixelsOfTheMovedSelection()
        secondFingerTakingOverBeforeOrAfterSlopContinuesWithoutAJump()
        theBoxClaimsItsOwnTouchesAndLeavesTheRestToTheLayerBelow()
        theLanguageBarDragsByItsButtonsAndLeavesOtherTouchesToTheScreen()
        aTextSelectionStaysUntilSomethingReplacesOrClearsIt()
        holdingAButtonPicksWhereTheFingerLifts()
        dragStartedElsewherePassesOverCornerButtonWhileDirectTapClicksIt()
    }

    private fun aTextSelectionStaysUntilSomethingReplacesOrClearsIt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val d = activity.resources.displayMetrics.density
            fun word(left: Int, top: Int) = PixelRegion((left * d).roundToInt(), (top * d).roundToInt(), ((left + 60) * d).roundToInt(), ((top + 18) * d).roundToInt())
            val words = listOf(word(40, 60), word(110, 60), word(40, 90), word(110, 90)).mapIndexed { i, box -> SelectableWord(i / 2, 0..3, box, false) }
            var selection by mutableStateOf<IntRange?>(null)
            var image by mutableStateOf<PixelRegion?>(null)
            val drags = mutableListOf<Boolean>()
            var canvas by mutableStateOf(IntSize.Zero)
            activity.setContent {
                Box(Modifier.fillMaxSize().onSizeChanged { canvas = it }) {
                    val viewport = remember(canvas) { CropViewport(IntSize(canvas.width.coerceAtLeast(1), canvas.height.coerceAtLeast(1)), canvas) }
                    if (canvas != IntSize.Zero) {
                        SelectableTextLayer(
                            words, viewport, viewport.imageBounds, selection, { selection = it }, Modifier.fillMaxSize(),
                            onSuggestCrop = { image = it }, imageSelected = image != null, onClearImage = { image = null },
                            onDragging = { drags += it },
                        )
                    }
                }
            }
            frames()
            val view = descendants(activity.window.decorView).filterIsInstance<ComposeView>().single()
            val blank = Offset(80 * d, 260 * d)
            drag(view, Offset(70 * d, 69 * d), emptyList())
            assertEquals(0..0, selection)
            // A steep stroke over nothing could be text or an image, so it changes nothing.
            drag(view, blank, listOf(blank + Offset(90 * d, 110 * d)))
            assertEquals(0..0, selection)
            assertEquals(null, image)
            assertEquals(listOf(true, false), drags)
            // The first blank tap only clears; the next one starts an image selection; the next clears that.
            drag(view, blank, emptyList())
            assertEquals(null, selection)
            assertEquals(null, image)
            drag(view, blank, emptyList())
            assertNotNull(image)
            drag(view, blank, emptyList())
            assertEquals(null, image)
        } finally { controller.pause().stop().destroy() }
    }

    private fun holdingAButtonPicksWhereTheFingerLifts() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val d = activity.resources.displayMetrics.density
            val picked = mutableListOf<String>()
            val host = HoldChoicesHost()
            activity.setContent {
                SnipTheme {
                    CompositionLocalProvider(LocalHoldChoices provides host) {
                        Box(Modifier.fillMaxSize()) {
                            HoldButton(
                                { picked += "tap" }, listOf("a", "b", "c").map { HoldChoice(it, it, {}) { picked += it } },
                                Modifier.padding(start = 140.dp, top = 240.dp),
                            ) {}
                            HoldChoicesLayer(host)
                        }
                    }
                }
            }
            frames()
            val view = descendants(activity.window.decorView).filterIsInstance<ComposeView>().single()
            val button = Offset(164 * d, 264 * d)
            drag(view, button, emptyList())
            assertEquals(listOf("tap"), picked)

            fun hold(to: () -> Offset) = hold(
                view, host, button, List(3) { i -> Rect(button + Offset(-120 * d, (i - 1) * 80 * d - 35 * d), Size(80 * d, 70 * d)) }, to,
            )
            hold { requireNotNull(host.open).rects[1].center }
            assertEquals(listOf("tap", "b"), picked)
            // Lifting on the button, or away from every choice, picks nothing and is no tap either.
            hold { button + Offset(6 * d, 6 * d) }
            hold { button + Offset(0f, 170 * d) }
            assertEquals(listOf("tap", "b"), picked)
        } finally { controller.pause().stop().destroy() }
    }

    private fun dragStartedElsewherePassesOverCornerButtonWhileDirectTapClicksIt() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val d = activity.resources.displayMetrics.density
            fun word(left: Int, top: Int) = PixelRegion((left * d).roundToInt(), (top * d).roundToInt(), ((left + 56) * d).roundToInt(), ((top + 20) * d).roundToInt())
            // Word 0 sits directly underneath a top-left corner button; word 1 sits below it.
            val words = listOf(word(16, 16), word(16, 120)).mapIndexed { i, box -> SelectableWord(i, 0..3, box, false) }
            var selection by mutableStateOf<IntRange?>(null)
            var cornerClicks = 0
            val drags = mutableListOf<Boolean>()
            var canvas by mutableStateOf(IntSize.Zero)
            activity.setContent {
                SnipTheme {
                    Box(Modifier.fillMaxSize().onSizeChanged { canvas = it }) {
                        val viewport = remember(canvas) { CropViewport(IntSize(canvas.width.coerceAtLeast(1), canvas.height.coerceAtLeast(1)), canvas) }
                        if (canvas != IntSize.Zero) {
                            SelectableTextLayer(
                                words, viewport, viewport.imageBounds, selection, { selection = it }, Modifier.fillMaxSize(),
                                onDragging = { drags += it },
                            )
                        }
                        HoldButton(
                            onClick = { cornerClicks++ },
                            choices = emptyList(),
                            modifier = Modifier.padding(start = 16.dp, top = 16.dp),
                        ) {}
                    }
                }
            }
            frames()
            val view = descendants(activity.window.decorView).filterIsInstance<ComposeView>().single()
            // Drag from word 1 up across the corner button onto word 0: selects both words, reports drag, does not click corner.
            drag(view, Offset(40 * d, 130 * d), listOf(Offset(40 * d, 26 * d)))
            assertEquals(0..1, selection)
            assertEquals(0, cornerClicks)
            assertEquals(listOf(true, false), drags)
            // Tapping the corner button directly still invokes it.
            drag(view, Offset(40 * d, 40 * d), emptyList())
            assertEquals(1, cornerClicks)
        } finally { controller.pause().stop().destroy() }
    }

    private fun theLanguageBarDragsByItsButtonsAndLeavesOtherTouchesToTheScreen() {
        unclaimedDowns = 0
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup().visible()
        try {
            val activity = controller.get()
            val translator = object : ScreenTranslator {
                override fun submit(request: TranslationRequest, callback: (TranslationResult) -> Unit) =
                    callback(TranslationResult.Success(request.texts))
                override fun close() = Unit
            }
            val provider = TranslationProvider("fake", R.string.translate_screen, false, listOf("en"), listOf("de")) { _, _ -> translator }
            val state = ScreenTranslation(activity, CoroutineScope(Dispatchers.Unconfined), listOf(provider)) { false }
            state.open(listOf(TranslationBlock("Travel notes", PixelRegion(20, 40, 180, 70))))
            val host = HoldChoicesHost()
            activity.setContent {
                SnipTheme {
                    CompositionLocalProvider(LocalHoldChoices provides host) {
                        Box(Modifier.fillMaxSize().pointerInput(Unit) { awaitEachGesture { awaitFirstDown(); unclaimedDowns++ } }) {
                            TranslationControls(state)
                            HoldChoicesLayer(host)
                        }
                    }
                }
            }
            frames()
            val view = descendants(activity.window.decorView).filterIsInstance<ComposeView>().single()
            val d = activity.resources.displayMetrics.density
            val away = Offset(80 * d, view.height / 3f)
            drag(view, away, listOf(away + Offset(0f, 40 * d)))
            assertEquals(1, unclaimedDowns)
            assertEquals(1f, state.controlsPosition)
            // The source language button, at the left of the bar's bottom row.
            val button = Offset(80 * d, view.height - 48 * d)
            // Held first, the finger belongs to the choices: the bar stays, and lifting on one picks it.
            val above = Rect(button - Offset(50 * d, 110 * d), Size(100 * d, 48 * d))
            hold(view, host, button, listOf(above)) { button + Offset(0f, 8 * d) }
            assertEquals("auto", state.source)
            hold(view, host, button, listOf(above)) { requireNotNull(host.open).rects[0].center }
            assertEquals("en", state.source)
            assertEquals(1f, state.controlsPosition)
            drag(view, button, listOf(button - Offset(0f, 120 * d)))
            assertEquals(1, unclaimedDowns)
            assertTrue("moved to ${state.controlsPosition}", state.controlsPosition in 0.01f..0.99f)
        } finally { controller.pause().stop().destroy() }
    }

    private fun theBoxClaimsItsOwnTouchesAndLeavesTheRestToTheLayerBelow() {
        unclaimedDowns = 0
        val m = mount(IntSize(200, 300), layered = true) { px ->
            PixelRegion((40 * px).roundToInt(), (60 * px).roundToInt(), (160 * px).roundToInt(), (180 * px).roundToInt())
        }
        try {
            val d = m.density
            val original = m.region()
            val box = m.viewport.toCanvas(original)
            // Moving the box and pulling a corner are the box's; neither reaches the layer below.
            drag(m, box.center, listOf(box.center + Offset(20 * d, 0f)))
            val moved = m.region()
            assertNotEquals(original, moved)
            val corner = m.viewport.toCanvas(moved).let { Offset(it.right, it.bottom) }
            drag(m, corner, listOf(corner + Offset(40 * d, 40 * d)))
            assertNotEquals(moved, m.region())
            assertEquals(0, unclaimedDowns)
            // A tap and a stroke away from the box go to the layer below and leave the box alone.
            val kept = m.region()
            val away = Offset(m.viewport.toCanvas(kept).left - 60 * d, m.viewport.toCanvas(kept).bottom + 80 * d)
            drag(m, away)
            drag(m, away, listOf(away + Offset(0f, 40 * d)))
            assertEquals(2, unclaimedDowns)
            assertEquals(kept, m.region())
        } finally { m.close() }
    }

    private fun interiorDragMovesWithExactFingerOffsetReversesAndClampsWithoutDrift() {
        val m = mount(IntSize(200, 300)) { px -> PixelRegion((40 * px).roundToInt(), (60 * px).roundToInt(), (160 * px).roundToInt(), (180 * px).roundToInt()) }
        try {
            val original = m.region()
            val box = m.viewport.toCanvas(original)
            val grab = box.center
            val d = m.density
            // Full displacement after slop: no lag by the touch-slop distance.
            drag(m, grab, listOf(grab + Offset(30 * d, -20 * d)))
            assertNear(shifted(original, 30 * d, -20 * d, m.viewport.scale), m.region())
            // A second drag that goes past the image edge and comes back to its start leaves the box unchanged.
            val moved = m.region()
            val again = m.viewport.toCanvas(moved).center
            drag(m, again, listOf(again + Offset(5_000f, 0f), again))
            assertEquals(moved, m.region())
            // Dragging back by the opposite displacement restores the original box exactly.
            drag(m, again, listOf(again - Offset(30 * d, -20 * d)))
            assertEquals(original, m.region())
            // Past the right edge the box is clamped with its size kept.
            drag(m, grab, listOf(grab + Offset(5_000f, 0f)))
            assertEquals(m.viewport.image.width, m.region().right)
            assertEquals(original.width, m.region().width)
            assertEquals(original.top, m.region().top)
        } finally { m.close() }
    }

    private fun minimumAndSmallBoxesStillMoveFromTheirCoreWhileExteriorCornersResize() {
        for (sizeDp in listOf(24, 40, 64, 72)) {
            val m = mount(IntSize(200, 300)) { px ->
                PixelRegion((60 * px).roundToInt(), (80 * px).roundToInt(), ((60 + sizeDp) * px).roundToInt(), ((80 + sizeDp) * px).roundToInt())
            }
            try {
                val d = m.density
                val original = m.region()
                val box = m.viewport.toCanvas(original)
                drag(m, box.center, listOf(box.center + Offset(20 * d, 16 * d)))
                assertNear(shifted(original, 20 * d, 16 * d, m.viewport.scale), m.region(), "$sizeDp dp")
                assertEquals("$sizeDp dp", original.width, m.region().width)
                // Just outside the bottom-right corner, the generous exterior target still resizes.
                val moved = m.region()
                val corner = m.viewport.toCanvas(moved).bottomRight + Offset(10 * d, 10 * d)
                drag(m, corner, listOf(corner + Offset(24 * d, 24 * d)))
                assertEquals("$sizeDp dp", moved.left, m.region().left)
                assertEquals("$sizeDp dp", moved.top, m.region().top)
                assertTrue("$sizeDp dp", m.region().width > moved.width && m.region().height > moved.height)
            } finally { m.close() }
        }
    }

    private fun tapsAndOutsideDragsLeaveTheSelectionUnchanged() {
        val m = mount(IntSize(200, 300)) { px -> PixelRegion((40 * px).roundToInt(), (60 * px).roundToInt(), (120 * px).roundToInt(), (140 * px).roundToInt()) }
        try {
            val original = m.region()
            val box = m.viewport.toCanvas(original)
            drag(m, box.center)
            drag(m, Offset(box.right + 80 * m.density, box.bottom + 80 * m.density), listOf(Offset(box.right + 160 * m.density, box.bottom + 160 * m.density)))
            assertEquals(original, m.region())
            assertEquals(0, m.changes())
        } finally { m.close() }
    }

    private fun visualSearchCopiesThePixelsOfTheMovedSelection() {
        val source = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888)
        // Every pixel encodes its own coordinates, so a copy reveals exactly which region it came from.
        for (y in 0 until 300) for (x in 0 until 200) source.setPixel(x, y, android.graphics.Color.rgb(x, y % 256, y / 256 * 128))
        val m = mount(IntSize(200, 300)) { px -> PixelRegion((40 * px).roundToInt(), (60 * px).roundToInt(), (120 * px).roundToInt(), (140 * px).roundToInt()) }
        try {
            val original = m.region()
            val grab = m.viewport.toCanvas(original).center
            drag(m, grab, listOf(grab + Offset(24 * m.density, 32 * m.density)))
            val moved = m.region()
            assertNotEquals(original, moved)
            val crop = assertNotNullCopy(source, moved)
            try {
                for ((x, y) in listOf(0 to 0, crop.width - 1 to 0, 0 to crop.height - 1, crop.width / 2 to crop.height / 2)) {
                    assertEquals("($x,$y)", source.getPixel(moved.left + x, moved.top + y), crop.getPixel(x, y))
                }
                assertNotEquals(source.getPixel(original.left, original.top), crop.getPixel(0, 0))
            } finally { crop.recycle() }
        } finally { m.close(); source.recycle() }
    }

    /** Float pointer steps may land one image pixel either side of a rounding boundary. */
    private fun assertNear(expected: PixelRegion, actual: PixelRegion, label: String = "") {
        val ok = kotlin.math.abs(expected.left - actual.left) <= 1 && kotlin.math.abs(expected.top - actual.top) <= 1 &&
            actual.width == expected.width && actual.height == expected.height
        assertTrue("$label expected ~$expected but was $actual", ok)
    }

    private fun assertNotNullCopy(source: Bitmap, region: PixelRegion): Bitmap =
        copyCrop(source, region).also { assertNotNull(it) }!!.also {
            assertEquals(region.width, it.width)
            assertEquals(region.height, it.height)
        }
}
