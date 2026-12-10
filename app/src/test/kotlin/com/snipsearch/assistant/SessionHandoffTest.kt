package com.snipsearch.assistant

import android.content.ActivityNotFoundException
import android.content.ContextWrapper
import android.content.Intent
import android.os.Bundle
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class SessionHandoffTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun externalLaunchReachesNormalActivityLayerBeforeAssistantYields() {
        val events = mutableListOf<String>()
        val intent = Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://example.org"))
        val options = Bundle().apply { putBoolean("example", true) }
        val base = object : ContextWrapper(app) {
            override fun startActivity(actual: Intent, actualOptions: Bundle?) {
                assertSame(intent, actual)
                if (events.isEmpty()) assertSame(options, actualOptions) else assertNull(actualOptions)
                events += "launch"
            }
        }
        val context = SessionActivityContext(base) { events += "yield" }
        context.startActivity(intent, options)
        assertEquals(listOf("launch", "yield"), events)
        context.startActivity(intent)
        assertEquals(listOf("launch", "yield", "launch", "yield"), events)
    }

    @Test fun failedLaunchDoesNotDismissOverlayAndFallbackCanStillSucceed() {
        var launches = 0
        var yields = 0
        val base = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent, options: Bundle?) {
                launches++
                if (launches == 1) throw ActivityNotFoundException()
            }
        }
        val context = SessionActivityContext(base) { yields++ }
        try { context.startActivity(Intent(Intent.ACTION_VIEW)); fail("Expected refused launch") }
        catch (_: ActivityNotFoundException) { }
        assertEquals(0, yields)
        context.startActivity(Intent(Intent.ACTION_VIEW))
        assertEquals(1, yields)
    }
}
