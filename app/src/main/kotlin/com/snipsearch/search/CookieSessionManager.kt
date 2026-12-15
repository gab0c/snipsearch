package com.snipsearch.search

import android.content.Context
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import java.net.URI

/** Nonsecret settings and expiry metadata only; never stores URLs, queries, or pixels. */
class PrivacyPreferences(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("snipsearch_settings", Context.MODE_PRIVATE)
    var strict: Boolean
        get() = try { prefs.getBoolean("privacy_strict", false) } catch (_: ClassCastException) { false }
        set(value) { prefs.edit().putBoolean("privacy_strict", value).apply() }
    var idleMinutes: Int
        get() = try { prefs.getInt("privacy_idle_minutes", 30).coerceIn(1, 1440) } catch (_: ClassCastException) { 30 }
        set(value) { prefs.edit().putInt("privacy_idle_minutes", value.coerceIn(1, 1440)).apply() }
    internal var lastUse: Long
        get() = try { prefs.getLong("privacy_last_use", 0) } catch (_: ClassCastException) { 0 }
        set(value) { prefs.edit().putLong("privacy_last_use", value).apply() }
}

/** Process-wide coordinator. All entry points and backend callbacks run on the main thread.
 * Register each WebView, call authorize ONLY following an explicit action, and close on hide.
 * A global clear revokes every WebView. Strict hide pauses other authorized views through the
 * cleanup barrier and reopens their gates only after cleanup and seeding, without repeating uploads or navigation.
 */
class CookieSessionManager internal constructor(
    private val backend: Backend,
    private val strict: () -> Boolean,
    private val ttlMillis: () -> Long,
    private val readLastUse: () -> Long,
    private val writeLastUse: (Long) -> Unit,
    private val now: () -> Long = System::currentTimeMillis,
) {
    internal interface Backend {
        fun remove(done: () -> Unit)
        fun seed(origin: String, done: (Boolean) -> Unit)
        fun clearStorage()
    }
    private val clients = linkedSetOf<Session>()
    private val queue = ArrayDeque<(() -> Unit) -> Unit>()
    private var running = false
    private var transactionDepth = 0
    private var epoch = 0L
    private var mode = strict()
    private var idleLimit = ttlMillis()
    private var initialized = false
    private var lastCleanupAt = 0L
    private var cleanups = 0
    /** Wipes queued but not yet started; a later hide is already covered by such a wipe. */
    private var queuedWipes = 0
    var busy by mutableStateOf(false); private set
    var clearFailed by mutableStateOf(false); private set

    private var cleanupHealthy = true

    inner class Session internal constructor(
        private val block: () -> Unit,
        private val clearCache: () -> Unit,
        private val unblock: () -> Unit,
        private val onRevoke: () -> Unit,
        internal val preparationOnly: Boolean,
    ) {
        private var generation = 0L
        /** Advanced only by request changes (authorize, cancel, revoke, deny, close), not by suspends. */
        private var requestTicket = 0L
        private var origin: String? = null
        private var ready: (() -> Unit)? = null
        private var denied: (() -> Unit)? = null
        private var closed = false
        internal val hasRequest: Boolean get() = !closed && origin != null
        @Volatile var allowed: Boolean = false; private set

        private fun pause(): Boolean {
            allowed = false
            return runCatching { block() }.isSuccess
        }

        fun authorize(origin: String, onDenied: () -> Unit = {}, ready: () -> Unit) {
            if (closed) return
            // Supersede the previous request before any owner callback can run: its pending seed is
            // invalidated and its denial callback replaced, so a failed wipe below denies only this
            // request, exactly once, through deny(). The ticket only detects supersession.
            val ticket = ++requestTicket
            generation++
            this.origin = null
            this.ready = null
            this.denied = onDenied
            fun superseded() = closed || ticket != requestTicket
            try {
                // The policy refresh and first-use wipe run owner callbacks. If one cancels, revokes,
                // denies or replaces this request, it must not seed, grant, renew or linger.
                refreshPolicy(this)
                if (superseded()) return
                val time = now()
                val last = maxOf(readLastUse(), lastCleanupAt)
                val expired = last <= 0 || time < last || time - last >= idleLimit
                if (!initialized || !cleanupHealthy || expired) {
                    initialized = true
                    if (cleanups == 0 && (mode || expired || !cleanupHealthy)) cleanup(false, this, housekeeping = true)
                }
                if (superseded()) return
            } catch (failure: RuntimeException) {
                // Close the previous grant as well as the failed request, only if it still owns this session.
                if (!superseded()) revokeRequest()
                throw failure
            }
            this.origin = canonicalGoogleOrigin(origin) ?: origin
            this.ready = ready
            prepare()
        }

        private fun prepare() {
            if (closed) return
            val target = origin ?: return
            val before = generation
            if (!pause()) { deny(); return }
            // A block callback may synchronously close or cancel this request.
            if (closed || generation != before || origin != target) return
            val token = ++generation
            val version = epoch
            enqueue { done ->
                if (closed || token != generation || version != epoch) { done(); return@enqueue }
                if (!cleanupHealthy && cleanups == 0) { deny(); done(); return@enqueue }
                var completed = false
                fun finish(ok: Boolean) {
                    if (completed) return
                    completed = true
                    try {
                        if (closed || token != generation || version != epoch) return
                        if (!ok) { deny(); return }
                        allowed = true
                        val load = ready
                        ready = null
                        try { if (load != null) load() else unblock() }
                        catch (_: RuntimeException) { deny() }
                        if (!closed && token == generation && version == epoch && allowed) writeLastUse(now())
                    } finally { done() }
                }
                try {
                    if (approvedGoogleOrigin(target)) backend.seed(target, ::finish) else finish(true)
                } catch (_: RuntimeException) { finish(false) }
            }
        }

        /** Explicit user interaction renews a live jar; never resurrects expired/revoked authority. */
        fun noteInteraction() {
            if (closed || !allowed) return
            val time = now()
            val last = maxOf(readLastUse(), lastCleanupAt)
            if (last <= 0 || time < last || time - last >= idleLimit) {
                cleanup(false)
            } else writeLastUse(time)
        }

        /** Cancels only this request; does not recursively invoke its owner's revocation callback. */
        fun revokeRequest() {
            if (closed) return
            requestTicket++
            generation++
            origin = null
            ready = null
            denied = null
            pause()
        }

        internal fun deny() {
            if (closed) return
            val callback = denied
            revokeRequest()
            runCatching { callback?.invoke() }
        }

        internal fun revoke() {
            if (closed) return
            requestTicket++
            generation++
            origin = null
            ready = null
            denied = null
            allowed = false
            // The owner tears down first, so an interrupted upload reads as revoked, not failed.
            runCatching { onRevoke() }
            if (!closed) pause()
        }

        /** Clears the cache of a view about to be revoked without raising its interruption callback. */
        internal fun suspendForRevoke() {
            if (closed) return
            generation++
            allowed = false
            runCatching { clearCache() }
        }

        internal fun suspendRequest() {
            if (closed) return
            generation++
            if (!pause()) { deny(); return }
            if (!closed && runCatching { clearCache() }.isFailure) deny()
        }
        internal fun resumeRequest() { if (!closed) prepare() }

        fun close() {
            if (closed) return
            val wasActive = allowed
            closed = true
            requestTicket++
            generation++
            origin = null
            ready = null
            denied = null
            allowed = false
            clients.remove(this)
            runCatching { block() }
            // A preparation observer never owns cookies or a WebView cache.
            if (preparationOnly) return
            if (mode || strict()) {
                runCatching { clearCache() }
                // Inside a cleanup, its queued removal already follows this revocation.
                if (transactionDepth == 0) onHide()
                return
            }
            val time = now()
            val last = readLastUse()
            // Closing an already-expired view must not renew its cookie lifetime.
            if (wasActive && last > 0 && time >= last && time - last < idleLimit) writeLastUse(time)
        }
    }

    fun register(
        block: () -> Unit,
        clearCache: () -> Unit,
        unblock: () -> Unit = {},
        onRevoke: () -> Unit = {},
        preparationOnly: Boolean = false,
    ): Session {
        val session = Session(block, clearCache, unblock, onRevoke, preparationOnly)
        clients.add(session)
        try { block() } catch (failure: RuntimeException) {
            clients.remove(session)
            throw failure
        }
        return session
    }

    fun clearSession(onComplete: (Boolean) -> Unit = {}) { cleanup(false, onComplete = onComplete) }
    fun onHide() { if ((mode || strict()) && queuedWipes == 0) cleanup(true) }
    fun refreshPolicy() = refreshPolicy(requester = null)

    /** A [requester] starting an explicit request under the new policy is wiped with, not revoked. */
    private fun refreshPolicy(requester: Session?) {
        val current = strict()
        val nextLimit = ttlMillis()
        val time = now()
        val last = maxOf(readLastUse(), lastCleanupAt)
        val expiredUnderOldLimit = last <= 0 || time < last || time - last >= idleLimit
        val expiredUnderNewLimit = last <= 0 || time < last || time - last >= nextLimit
        val ttlChanged = nextLimit != idleLimit
        idleLimit = nextLimit
        if (current != mode || (ttlChanged && (expiredUnderOldLimit || expiredUnderNewLimit))) {
            mode = current
            cleanup(false, requester)
        }
    }

    private fun cleanup(resume: Boolean, preservingRequester: Session? = null, housekeeping: Boolean = false, onComplete: (Boolean) -> Unit = {}) {
        transactionDepth++
        // Any wipe, including one for a policy change, serves as the first-use wipe.
        initialized = true
        try {
            epoch++
            cleanups++
            clearFailed = false
            val snapshot = clients.toList()
            // Queue the wipe before any owner callback runs: a request those callbacks start
            // (reentrant authorize, strict resume) is queued behind it and cannot seed or load first.
            queuedWipes++
            enqueue { done ->
                queuedWipes--
                var completed = false
                fun finish(removed: Boolean) {
                    if (completed) return
                    completed = true
                    var success = removed
                    try { if (success) backend.clearStorage() }
                    catch (_: RuntimeException) { success = false }
                    finally {
                        cleanups--
                        lastCleanupAt = if (success) now() else 0L
                        cleanupHealthy = success
                        clearFailed = !success
                        if (!success) {
                            epoch++
                            clients.toList().forEach { it.deny() }
                        }
                        done()
                        runCatching { onComplete(success) }
                    }
                }
                try { backend.remove { finish(true) } }
                catch (_: RuntimeException) { finish(false) }
            }
            // Cache callbacks run before external revocation callbacks, which may destroy views.
            val revoked = if (resume) emptyList() else snapshot.filter {
                it !== preservingRequester && (!housekeeping || !it.preparationOnly)
            }
            snapshot.forEach { if (it in revoked) it.suspendForRevoke() else it.suspendRequest() }
            if (!resume) snapshot.filter { it !== preservingRequester }.forEach {
                if (it in revoked) it.revoke() else it.revokeRequest()
            }
            runCatching { writeLastUse(0) }
            if (resume) snapshot.forEach { it.resumeRequest() }
        } finally { transactionDepth--; drain() }
    }

    private fun enqueue(job: (() -> Unit) -> Unit) { queue.addLast(job); busy = true; drain() }
    private fun drain() {
        if (running || transactionDepth > 0) return
        val job = queue.removeFirstOrNull() ?: run { busy = false; return }
        running = true
        var completed = false
        fun done() {
            if (completed) return
            completed = true
            running = false
            drain()
        }
        try { job(::done) }
        catch (_: RuntimeException) {
            cleanupHealthy = false
            epoch++
            clients.toList().forEach { it.deny() }
            done()
        }
    }

    companion object {
        @Volatile private var instance: CookieSessionManager? = null
        fun get(context: Context): CookieSessionManager {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance ?: run {
                val prefs = PrivacyPreferences(context)
                CookieSessionManager(object : Backend {
                    override fun remove(done: () -> Unit) { CookieManager.getInstance().removeAllCookies { done() } }
                    override fun seed(origin: String, done: (Boolean) -> Unit) {
                        // The exact allowlist is checked before this scoped parent-domain seed.
                        CookieManager.getInstance().setCookie(origin, GOOGLE_OPTOUT_CONSENT_COOKIE, done)
                    }
                    override fun clearStorage() {
                        CookieManager.getInstance().flush()
                        WebStorage.getInstance().deleteAllData()
                    }
                }, { prefs.strict }, { prefs.idleMinutes * 60_000L }, { prefs.lastUse }, { prefs.lastUse = it })
                    .also { instance = it }
            }
        }
        // Intended reject-additional-cookies compatibility preset; not an official Google API.
        // Provenance/limitations: docs/privacy-sessions.md. Never substitute an accept-all value.
        internal const val GOOGLE_OPTOUT_CONSENT_COOKIE = "SOCS=CAESHAgBEhJnd3NfMjAyMzA4MTAtMF9SQzIaAmVuIAEaBgiAo_CmBg; Domain=.google.com; Path=/; Secure; SameSite=Lax"

        internal fun approvedGoogleOrigin(origin: String): Boolean = canonicalGoogleOrigin(origin) != null
        internal fun canonicalGoogleOrigin(origin: String): String? = try {
            val uri = URI(origin)
            val host = uri.host?.lowercase(java.util.Locale.ROOT)
            if (uri.scheme.equals("https", ignoreCase = true) && uri.rawUserInfo == null &&
                (uri.port == -1 || uri.port == 443) &&
                host in setOf("google.com", "www.google.com", "lens.google.com", "translate.google.com", "consent.google.com", "sorry.google.com") &&
                (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null && uri.rawFragment == null
            ) "https://$host" else null
        } catch (_: Exception) { null }
    }
}
