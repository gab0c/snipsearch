package com.snipsearch.ui.overlay

import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import com.snipsearch.extraction.PixelRegion
import com.snipsearch.extraction.ScreenCode
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ScreenCodeFadeTest {
    @Test
    fun aNewSymbolFadesWithoutReplayingTheChipThatChangedIndex() {
        val clock = BroadcastFrameClock()
        runBlocking(clock) {
            val first = ScreenCode(DetectedEntity(EntityKind.QR_CODE, "repeat"), PixelRegion(0, 0, 20, 20))
            val second = first.copy(bounds = PixelRegion(100, 100, 120, 120))
            var codes by mutableStateOf(listOf(first))
            val opacity = mutableMapOf<ScreenCode, State<Float>>()
            val recomposer = Recomposer(coroutineContext)
            val composition = Composition(NoNodes(), recomposer)
            launch { recomposer.runRecomposeAndApplyChanges() }
            var now = 0L
            suspend fun frames(count: Int) = repeat(count) {
                Snapshot.sendApplyNotifications()
                yield()
                now += 16_000_000L
                clock.sendFrame(now)
                yield()
            }
            try {
                var withoutMotion = 0f
                composition.setContent {
                    FadingCodeChips(listOf(first), animate = false) { _, fade ->
                        SideEffect { withoutMotion = fade.value }
                    }
                    FadingCodeChips(codes, animate = true) { code, fade ->
                        SideEffect { opacity[code] = fade }
                    }
                }
                assertEquals(1f, withoutMotion)
                assertEquals(0f, opacity.getValue(first).value)
                frames(15)
                val settled = opacity.getValue(first)
                assertEquals(1f, settled.value)
                codes = listOf(second, first.copy())
                frames(4)
                assertSame(settled, opacity.getValue(first))
                assertEquals(1f, settled.value)
                val entering = opacity.getValue(second)
                assertTrue("new chip opacity ${entering.value}", entering.value > 0f && entering.value < 1f)
                codes = listOf(first, second)
                frames(11)
                assertSame(entering, opacity.getValue(second))
                assertEquals(1f, entering.value)
                codes = listOf(first)
                frames(4)
                assertSame(settled, opacity.getValue(first))
                assertEquals(1f, settled.value)
            } finally {
                composition.dispose()
                recomposer.cancel()
            }
        }
    }

    // Compose the real keyed effects with a deterministic frame clock and no Android views.
    private class NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }
}
