package com.snipsearch.ui.overlay

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.widget.Toast
import com.snipsearch.R

/** Custom Tabs wire protocol, with no service binding, prefetch, or extra dependency. */
internal object BrowserLinkLauncher {
    internal const val SESSION = "android.support.customtabs.extra.SESSION"
    internal val browserProbe: Uri = Uri.parse("https://example.invalid/")

    internal fun defaultBrowserPackage(context: Context): String? {
        // Resolve a generic web URL, so a result URL's app-link handler cannot override the browser.
        val probe = Intent(Intent.ACTION_VIEW, browserProbe).addCategory(Intent.CATEGORY_BROWSABLE)
        val manager = context.packageManager
        val resolved = manager.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo
        // An unresolved default may return Android's chooser, which must never be package-pinned.
        val browser = resolved?.takeIf { chosen ->
            manager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY).any {
                it.activityInfo?.packageName == chosen.packageName && it.activityInfo?.name == chosen.name
            }
        }
        return browser?.takeIf { it.exported && it.packageName != "android" && it.packageName != context.packageName }?.packageName
    }

    /** Optional artwork only. Resolving or loading it must never prevent a browser handoff. */
    fun defaultBrowserIcon(context: Context): Drawable? {
        return try {
            val name = defaultBrowserPackage(context) ?: return null
            val manager = context.packageManager
            manager.getApplicationIcon(name).takeUnless(manager::isDefaultApplicationIcon)
        } catch (_: PackageManager.NameNotFoundException) {
            null // The browser may have been removed after resolution.
        } catch (_: RuntimeException) {
            null // Package visibility or the browser's icon resources may be unavailable.
        }
    }

    internal fun intent(context: Context, uri: Uri): Intent? {
        if (uri.scheme != "https" && uri.scheme != "http") return null
        return Intent(Intent.ACTION_VIEW, uri).addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .apply {
                setPackage(defaultBrowserPackage(context))
                // A present, null session binder requests a Custom Tab without creating a session.
                putExtras(Bundle().apply { putBinder(SESSION, null) })
            }
    }

    /** Search whose network request must run under the external browser's app permissions. */
    fun openSearch(context: Context, uri: Uri): Boolean {
        if (uri.scheme != "https" && uri.scheme != "http") return false
        val intent = Intent(Intent.ACTION_VIEW, uri)
            .addCategory(Intent.CATEGORY_BROWSABLE)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { context.startActivity(intent); return true }
        catch (_: ActivityNotFoundException) { }
        catch (_: SecurityException) { }
        Toast.makeText(context, R.string.overlay_no_action_app, Toast.LENGTH_SHORT).show()
        return false
    }

    fun open(context: Context, uri: Uri): Boolean {
        val tab = intent(context, uri) ?: return false
        try { context.startActivity(tab); return true }
        catch (_: ActivityNotFoundException) { /* Fall back to a regular tab in the same browser. */ }
        catch (_: SecurityException) { /* Some browsers may refuse the Custom Tab intent. */ }
        try {
            context.startActivity(Intent(tab).apply { removeExtra(SESSION) })
            return true
        } catch (_: ActivityNotFoundException) { /* No browser can open the link. */ }
        catch (_: SecurityException) { /* Keep the pane usable if the browser refuses the launch. */ }
        Toast.makeText(context, R.string.overlay_no_action_app, Toast.LENGTH_SHORT).show()
        return false
    }
}
