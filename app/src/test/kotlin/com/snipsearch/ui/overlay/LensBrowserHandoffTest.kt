package com.snipsearch.ui.overlay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import android.os.Looper
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.LooperMode
import java.io.FileNotFoundException
import java.time.Duration

internal fun resolveLensBrowser(context: Context) {
    val probe = Intent(Intent.ACTION_VIEW, BrowserLinkLauncher.browserProbe).addCategory(Intent.CATEGORY_BROWSABLE)
    val resolved = ResolveInfo().apply {
        activityInfo = ActivityInfo().apply {
            packageName = "example.browser"
            name = "example.browser.Main"
            exported = true
            applicationInfo = ApplicationInfo().apply { packageName = "example.browser" }
        }
    }
    shadowOf(context.packageManager).setResolveInfosForIntent(probe, listOf(resolved))
}

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
@LooperMode(LooperMode.Mode.PAUSED)
class LensBrowserHandoffTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val browser = "example.browser"

    @After fun cleanUp() = LensBrowserHandoff.clear()

    private fun launch(bytes: ByteArray): Uri {
        resolveLensBrowser(app)
        assertTrue(LensBrowserHandoff.launch(app, bytes))
        return shadowOf(app).nextStartedActivity.data!!
    }

    @Test fun onlyTheExactGrantAndBrowserCanReadUntilTheTenSecondDeadline() {
        val bytes = byteArrayOf(1, 2, 3)
        val uri = launch(bytes)
        assertNull(LensBrowserHandoff.size(uri, null))
        assertNull(LensBrowserHandoff.size(uri, "other.browser"))
        assertNull(LensBrowserHandoff.size(Uri.parse("$uri?other"), browser))
        assertThrows(FileNotFoundException::class.java) { LensBrowserHandoff.open(uri, "other.browser") }
        assertThrows(FileNotFoundException::class.java) { LensBrowserProvider().openFile(uri, "rw") }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(9999))
        assertNotNull(LensBrowserHandoff.size(uri, browser))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(1))
        assertArrayEquals(ByteArray(3), bytes)
        assertNull(LensBrowserHandoff.size(uri, browser))
        assertThrows(FileNotFoundException::class.java) { LensBrowserHandoff.open(uri, browser) }
    }

    @Test fun replacementScrubsImmediatelyAndOldTimerCannotClearTheNewCrop() {
        val first = byteArrayOf(1, 2, 3)
        val old = launch(first)
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(2))
        val next = byteArrayOf(4, 5)
        val fresh = launch(next)
        assertNotEquals(old, fresh)
        assertArrayEquals(ByteArray(3), first)
        assertNull(LensBrowserHandoff.size(old, browser))
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(8))
        assertNotNull(LensBrowserHandoff.size(fresh, browser))
        assertArrayEquals(byteArrayOf(4, 5), next)
    }

    @Test fun browserRefusalScrubsTheCropAndDoesNotFallBackToAnImplicitIntent() {
        resolveLensBrowser(app)
        val attempts = mutableListOf<Intent>()
        val context = object : ContextWrapper(app) {
            override fun startActivity(intent: Intent) {
                attempts += intent
                throw ActivityNotFoundException()
            }
        }
        val bytes = byteArrayOf(1, 2, 3)
        assertFalse(LensBrowserHandoff.launch(context, bytes))
        assertArrayEquals(ByteArray(3), bytes)
        val failed = attempts.single()
        assertEquals(browser, failed.`package`)
        assertNull(LensBrowserHandoff.size(failed.data!!, browser))
    }
}
