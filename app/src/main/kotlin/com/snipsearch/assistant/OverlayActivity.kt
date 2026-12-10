package com.snipsearch.assistant

import android.os.Bundle
import androidx.activity.ComponentActivity
import com.snipsearch.R

/**
 * Shows the assistant session's screens in an ordinary app window.
 *
 * Android stacks the session's own window above the notification shade, so a shade pulled over
 * it opened unseen. The session starts this activity with `startAssistantActivity()` instead.
 * System UI's status bar and shade stay above it, and closing the shade comes back to it.
 *
 * The activity holds no screen content. The session owns the capture, OCR and composition state,
 * and draws into this activity's views while it is attached ([Host]). Each side ends the other:
 * the session [release]s the activity when it hides, and the activity tells the session when it
 * stops, loses the top resumed spot to another activity, or goes away.
 */
class OverlayActivity : ComponentActivity() {
    /** The session side; see [OverlayActivity]. */
    internal interface Host {
        /** Returns false when [launch] is not the session's current launch, so the activity finishes. */
        fun onActivityCreated(activity: OverlayActivity, launch: Int): Boolean

        /** The activity left the screen, or is about to; the session scrubs and hides. */
        fun onActivityLeft(activity: OverlayActivity)
    }

    private var attached: Host? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setRecentsScreenshotEnabled(false)
        setContentView(R.layout.session_overlay)
        val candidate = host
        // A recreated activity has no session behind it.
        if (savedInstanceState == null && candidate != null &&
            candidate.onActivityCreated(this, intent.getIntExtra(EXTRA_LAUNCH, 0))
        ) {
            attached = candidate
        } else {
            finish()
        }
    }

    // Opening an app or System UI screen above this one takes the top resumed spot. The
    // notification shade does not.
    override fun onTopResumedActivityChanged(isTopResumedActivity: Boolean) {
        super.onTopResumedActivityChanged(isTopResumedActivity)
        if (!isTopResumedActivity) leave()
    }

    override fun onStop() {
        super.onStop()
        if (!isChangingConfigurations) leave()
    }

    override fun onDestroy() {
        leave()
        super.onDestroy()
    }

    /** The session is done with this activity. */
    internal fun release() {
        attached = null
        if (!isFinishing) finish()
    }

    private fun leave() {
        val session = attached ?: return
        attached = null
        session.onActivityLeft(this)
    }

    companion object {
        /** The shown session that may attach this activity; set before it is started. */
        internal var host: Host? = null

        /** Which launch this activity belongs to, so an outdated launch cannot attach. */
        internal const val EXTRA_LAUNCH = "com.snipsearch.extra.OVERLAY_LAUNCH"
    }
}
