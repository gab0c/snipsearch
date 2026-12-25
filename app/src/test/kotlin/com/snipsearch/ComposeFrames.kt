package com.snipsearch

import android.os.Looper
import org.robolectric.Shadows.shadowOf
import java.time.Duration

/**
 * Call after every test that shows a Compose screen, once its activity is destroyed. Closing the
 * screen schedules one more frame. Robolectric drops it with the test's looper, but Compose keeps
 * waiting for it, and no screen in a later test of the same process recomposes again.
 */
internal fun runLastComposeFrame() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(100))
