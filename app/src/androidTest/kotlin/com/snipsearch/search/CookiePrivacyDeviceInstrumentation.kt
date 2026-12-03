package com.snipsearch.search

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebView
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** androidTest-only native-jar checks. No remote page or captured content is loaded. */
class CookiePrivacyDeviceInstrumentation : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }

    override fun onStart() {
        super.onStart()
        var passed = true
        fun verify(name: String, test: () -> Boolean) {
            val ok = try { test() } catch (_: Exception) { false }
            passed = passed && ok
            sendStatus(0, Bundle().apply { putString("check", name); putBoolean("passed", ok) })
        }
        val prefs = PrivacyPreferences(targetContext)
        val originalStrict = prefs.strict
        val originalMinutes = prefs.idleMinutes
        val cookies = main { CookieSessionManager.get(targetContext) }
        var session: CookieSessionManager.Session? = null
        var web: WebView? = null
        try {
            main { prefs.strict = false; prefs.idleMinutes = 30; cookies.refreshPolicy() }
            verify("initial_native_clear") { completion { cookies.clearSession(it) } }
            fun register(): CookieSessionManager.Session = main {
                val view = WebView(targetContext).also {
                    it.settings.allowContentAccess = false
                    it.settings.allowFileAccess = false
                    it.settings.blockNetworkLoads = true
                    web = it
                }
                cookies.register(
                    block = { view.settings.blockNetworkLoads = true; view.stopLoading() },
                    clearCache = { view.clearCache(true) },
                    unblock = { view.settings.blockNetworkLoads = false },
                ).also { session = it }
            }
            var current = register()
            verify("scoped_native_consent_seed") {
                completion { ready -> current.authorize(ORIGIN, onDenied = { ready(false) }) { web?.settings?.blockNetworkLoads = false; ready(true) } } &&
                    main {
                        current.allowed && web?.settings?.blockNetworkLoads == false &&
                            CookieManager.getInstance().getCookie(ORIGIN).orEmpty().contains("SOCS=CAESHAg") &&
                            CookieManager.getInstance().getCookie("https://lens.google.com").orEmpty().contains("SOCS=") &&
                            !CookieManager.getInstance().getCookie("https://example.net").orEmpty().contains("SOCS=")
                    }
            }
            verify("smart_native_retention") {
                val seeded = completion { done ->
                    CookieManager.getInstance().setCookie(ORIGIN, "snipsearch_synthetic=1; Path=/; Secure; SameSite=Lax", done)
                }
                main { current.close(); web?.destroy(); web = null }
                current = register()
                seeded && completion { ready -> current.authorize(ORIGIN, onDenied = { ready(false) }) { web?.settings?.blockNetworkLoads = false; ready(true) } } &&
                    main { CookieManager.getInstance().getCookie(ORIGIN).orEmpty().contains("snipsearch_synthetic=1") }
            }
            verify("manual_native_clear_and_gate") {
                completion { cookies.clearSession(it) } && main {
                    !current.allowed && web?.settings?.blockNetworkLoads == true &&
                        CookieManager.getInstance().getCookie(ORIGIN).isNullOrEmpty()
                }
            }
            main { current.close(); web?.destroy(); web = null; prefs.strict = true; cookies.refreshPolicy() }
            check(awaitIdle(cookies))
            current = register()
            verify("strict_native_clear_on_close") {
                val authorized = completion { ready -> current.authorize(ORIGIN, onDenied = { ready(false) }) { web?.settings?.blockNetworkLoads = false; ready(true) } }
                val hadCookie = main { CookieManager.getInstance().getCookie(ORIGIN).orEmpty().contains("SOCS=") }
                main { current.close() }
                authorized && hadCookie && awaitIdle(cookies) && main {
                    !current.allowed && web?.settings?.blockNetworkLoads == true &&
                        CookieManager.getInstance().getCookie(ORIGIN).isNullOrEmpty()
                }
            }
        } catch (_: Exception) {
            passed = false
        } finally {
            main {
                session?.close()
                web?.destroy()
                prefs.strict = originalStrict
                prefs.idleMinutes = originalMinutes
                cookies.refreshPolicy()
            }
            verify("restore_preferences_and_clear") { completion { cookies.clearSession(it) } }
        }
        finish(if (passed) Activity.RESULT_OK else Activity.RESULT_CANCELED,
            Bundle().apply { putBoolean("passed", passed) })
    }

    private fun completion(action: ((Boolean) -> Unit) -> Unit): Boolean {
        val signal = CountDownLatch(1)
        var success = false
        main { action { ok -> success = ok; signal.countDown() } }
        return signal.await(10, TimeUnit.SECONDS) && success
    }

    private fun awaitIdle(cookies: CookieSessionManager): Boolean {
        val signal = CountDownLatch(1)
        val deadline = SystemClock.uptimeMillis() + 10_000L
        var idle = false
        val handler = Handler(Looper.getMainLooper())
        val poll = object : Runnable {
            override fun run() {
                if (!cookies.busy) { idle = true; signal.countDown() }
                else if (SystemClock.uptimeMillis() >= deadline) signal.countDown()
                else handler.postDelayed(this, 25L)
            }
        }
        handler.post(poll)
        return signal.await(11, TimeUnit.SECONDS) && idle
    }

    private fun <T> main(action: () -> T): T {
        val result = AtomicReference<Result<T>>()
        runOnMainSync { result.set(runCatching(action)) }
        return result.get().getOrThrow()
    }

    private companion object { const val ORIGIN = "https://www.google.com" }
}
