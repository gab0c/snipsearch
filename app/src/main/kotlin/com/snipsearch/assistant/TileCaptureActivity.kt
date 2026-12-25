package com.snipsearch.assistant

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS
import android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.annotation.VisibleForTesting
import com.snipsearch.ui.settings.AssistantNotReadyHelp
import com.snipsearch.ui.settings.SetupActivity
import com.snipsearch.ui.settings.isAssistantRoleHeld
import com.snipsearch.ui.settings.openAssistantSettingsOrExplain
import com.snipsearch.ui.theme.SnipTheme

/**
 * Puts SnipSearch in the foreground long enough for a tile capture.
 *
 * Android 17 strips [android.service.voice.VoiceInteractionSession.SHOW_WITH_SCREENSHOT]
 * from a session the assistant starts itself unless that app's UID is already the
 * foreground UID (or a hotword fired in the last 30 seconds). The session window
 * does not satisfy the check. The Quick Settings tile starts this translucent
 * activity from the user's tap. [TileCaptureGate] holds the request until the
 * shade has collapsed, so the screenshot shows the app underneath. The activity
 * then shows the session with capture flags and finishes, so the previous screen
 * is what comes back when the session hides. When Android has not started the assistant
 * service there is no session to show; the activity then stays to say so and offer setup.
 *
 * The manifest gives this activity an empty `taskAffinity`. Without it, a
 * `FLAG_ACTIVITY_NEW_TASK` launch joins an existing SnipSearch task and brings that
 * task's activities (such as settings) to the front, and Android withholds assist
 * data about the assistant's own app.
 */
class TileCaptureActivity : ComponentActivity() {
    private val gate = TileCaptureGate()
    private val handler = Handler(Looper.getMainLooper())
    private val deadline = Runnable { apply(gate.onDeadline()) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        overrideActivityTransition(OVERRIDE_TRANSITION_OPEN, 0, 0)
        overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, 0)
    }

    override fun onResume() {
        super.onResume()
        apply(gate.onResume())
        if (hasWindowFocus()) {
            apply(gate.onWindowFocusChanged(true))
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        apply(gate.onWindowFocusChanged(hasFocus))
    }

    override fun onPause() {
        apply(gate.onPause())
        super.onPause()
    }

    override fun onDestroy() {
        handler.removeCallbacks(deadline)
        super.onDestroy()
    }

    private fun apply(step: TileCaptureGate.Step) {
        when (step) {
            TileCaptureGate.Step.NONE -> Unit
            TileCaptureGate.Step.AWAIT_FOCUS -> schedule(TileCaptureGate.FOCUS_TIMEOUT_MS)
            TileCaptureGate.Step.SETTLE -> {
                // Keep the window eligible for focus until the shade closes. Then exclude it
                // from system-bar policy and release focus while remaining visible to Android
                // for showSession()'s foreground check.
                window.attributes = window.attributes.apply {
                    alpha = 0f
                    flags = flags or FLAG_NOT_FOCUSABLE
                }
                schedule(TileCaptureGate.SETTLE_MS)
            }
            TileCaptureGate.Step.SHOW -> {
                handler.removeCallbacks(deadline)
                if (showOverlay()) finish() else showNotReady()
            }
            TileCaptureGate.Step.ABANDON -> {
                handler.removeCallbacks(deadline)
                finish()
            }
        }
    }

    private fun showNotReady() {
        window.attributes = window.attributes.apply {
            alpha = 1f
            flags = flags and FLAG_NOT_FOCUSABLE.inv()
        }
        // This theme draws black system bars; let the card's backdrop run under them instead.
        val bars = SystemBarStyle.dark(Color.TRANSPARENT)
        window.addFlags(FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        enableEdgeToEdge(bars, bars)
        val roleHeld = isAssistantRoleHeld()
        setContent {
            SnipTheme {
                AssistantNotReadyHelp(
                    roleHeld = roleHeld,
                    onSetUp = {
                        if (roleHeld) openAssistantSettingsOrExplain()
                        else startActivity(Intent(this, SetupActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    },
                    onClose = ::finish,
                )
            }
        }
    }

    private fun schedule(delayMs: Long) {
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, delayMs)
    }

    companion object {
        @VisibleForTesting
        internal var showOverlay: () -> Boolean = SnipVoiceInteractionService::showOverlayFromTile
    }
}
