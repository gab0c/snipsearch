package com.snipsearch.ui.overlay

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.content.pm.ResolveInfo
import android.provider.CalendarContract
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class EntityActionsTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Test fun addressRequiresAnExportedHandlerAndEncodesTheQueryOnlyOnTap() {
        val address = DetectedEntity(EntityKind.ADDRESS, "12 A&B Road")
        val candidates = listOf(address, DetectedEntity(EntityKind.PHONE, "5550123"))
        assertTrue(app.availableActions(candidates).isEmpty())
        val probe = address.copy(value = "Main Street").externalIntent()!!
        val info = ResolveInfo().apply {
            activityInfo = ActivityInfo().apply {
                packageName = "test.maps"
                name = "test.maps.Main"
                exported = true
                applicationInfo = ApplicationInfo().apply { packageName = "test.maps" }
            }
        }
        shadowOf(app.packageManager).setResolveInfosForIntent(probe, listOf(info))
        assertEquals(listOf(address), app.availableActions(candidates))
        assertNull(shadowOf(app).nextStartedActivity)
        app.actOn(address, {}, {}, {})
        val intent = shadowOf(app).nextStartedActivity
        assertEquals(Intent.ACTION_VIEW, intent.action)
        assertEquals("geo:0,0?q=12%20A%26B%20Road", intent.dataString)
    }

    @Test fun calendarOffersAnInsertDraftAndPhoneNeverPlacesACall() {
        val event = DetectedEntity(EntityKind.DATE_TIME, "2027-01-01").externalIntent()!!
        assertEquals(Intent.ACTION_INSERT, event.action)
        assertEquals(CalendarContract.Events.CONTENT_URI, event.data)
        assertTrue(event.getBooleanExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, false))
        assertEquals(Intent.ACTION_DIAL, DetectedEntity(EntityKind.PHONE, "5550123").externalIntent()?.action)
        assertEquals(Intent.ACTION_SENDTO, DetectedEntity(EntityKind.EMAIL, "one@example.org").externalIntent()?.action)
    }

    @Test fun uppercaseLinksUseCustomTabsAndKeepTheOriginalForCopy() {
        val link = DetectedEntity(EntityKind.URL, "HTTPS://example.org/Path")
        app.actOn(link, {}, {}, {})
        val intent = shadowOf(app).nextStartedActivity
        assertTrue(intent.hasExtra(BrowserLinkLauncher.SESSION))
        assertEquals("https://example.org/Path", intent.dataString)
        assertEquals("HTTPS://example.org/Path", link.value)
    }

    @Test fun maskedCodesCopyAsSensitiveWhileOrdinaryTextDoesNot() {
        val clipboard = app.getSystemService(android.content.ClipboardManager::class.java)
        app.actOn(DetectedEntity(EntityKind.QR_CODE, "WIFI:T:WPA;S:Cafe;P:pass123;;"), {}, {}, {})
        assertEquals(
            true,
            clipboard.primaryClipDescription?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false),
        )
        assertEquals("WIFI:T:WPA;S:Cafe;P:pass123;;", clipboard.primaryClip?.getItemAt(0)?.text?.toString())

        app.actOn(DetectedEntity(EntityKind.QR_CODE, "Meeting Room B"), {}, {}, {})
        assertEquals(
            false,
            clipboard.primaryClipDescription?.extras?.getBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, false),
        )
        assertEquals("Meeting Room B", clipboard.primaryClip?.getItemAt(0)?.text?.toString())
    }
}
