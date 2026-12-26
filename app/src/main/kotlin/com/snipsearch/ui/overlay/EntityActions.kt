package com.snipsearch.ui.overlay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.CalendarContract
import android.widget.Toast
import com.snipsearch.R
import com.snipsearch.extraction.CalendarSelection
import com.snipsearch.extraction.DetectedEntity
import com.snipsearch.extraction.EntityAndQrDetector
import com.snipsearch.extraction.EntityKind

internal fun DetectedEntity.externalIntent(): Intent? = when (kind) {
    EntityKind.ADDRESS -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=${Uri.encode(value)}"))
    EntityKind.EMAIL -> Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", value, null))
    EntityKind.PHONE -> Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", value, null))
    EntityKind.DATE_TIME -> CalendarSelection.parse(value)?.let { event ->
        Intent(Intent.ACTION_INSERT)
            .setDataAndType(CalendarContract.Events.CONTENT_URI, "vnd.android.cursor.dir/event")
            .putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, event.start)
            .putExtra(CalendarContract.EXTRA_EVENT_END_TIME, event.end)
            .putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, event.allDay)
    }
    else -> null
}

/** Resolve once per kind with synthetic values. No selected text crosses a process boundary. */
internal fun Context.availableActions(entities: List<DetectedEntity>): List<DetectedEntity> {
    val available = mutableMapOf<String, Boolean>()
    return entities.filter { entity ->
        val kind = entity.kind
        val probe = when (kind) {
            EntityKind.URL -> {
                val scheme = EntityAndQrDetector.webUrl(entity.value)?.substringBefore(':') ?: return@filter false
                Intent(Intent.ACTION_VIEW, Uri.parse("$scheme://example.invalid/")).addCategory(Intent.CATEGORY_BROWSABLE)
            }
            EntityKind.EMAIL -> DetectedEntity(kind, "test@example.invalid").externalIntent()
            EntityKind.PHONE -> DetectedEntity(kind, "5550100").externalIntent()
            EntityKind.ADDRESS -> DetectedEntity(kind, "Main Street").externalIntent()
            EntityKind.DATE_TIME -> DetectedEntity(kind, "2000-01-01").externalIntent()
            else -> null // Local copy or SnipSearch's own flight search.
        }
        probe == null || available.getOrPut(probe.scheme.orEmpty()) {
            packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY).any {
                it.activityInfo.exported && it.activityInfo.packageName != packageName
            }
        }
    }
}

internal fun Context.actOn(
    entity: DetectedEntity,
    onExternalAction: () -> Unit,
    onCopied: (Boolean) -> Unit,
    onFlight: (String) -> Unit,
) {
    when (entity.kind) {
        EntityKind.URL -> {
            val url = EntityAndQrDetector.webUrl(entity.value) ?: return
            if (BrowserLinkLauncher.open(this, Uri.parse(url))) onExternalAction()
        }
        EntityKind.FLIGHT -> onFlight(entity.value)
        EntityKind.COUPON, EntityKind.TRACKING -> onCopied(copyText(entity.value))
        EntityKind.QR_CODE, EntityKind.BARCODE -> onCopied(copyText(entity.value, sensitive = isSensitiveCodePayload(entity)))
        else -> {
            val intent = entity.externalIntent() ?: return
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                onExternalAction()
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(this, R.string.overlay_no_action_app, Toast.LENGTH_SHORT).show()
            } catch (_: SecurityException) {
                Toast.makeText(this, R.string.overlay_no_action_app, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
