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
        get() = prefs.getBoolean("privacy_strict", false)
        set(value) { prefs.edit().putBoolean("privacy_strict", value).apply() }
    var idleMinutes: Int
        get() = prefs.getInt("privacy_idle_minutes", 30).coerceIn(1, 1440)
        set(value) { prefs.edit().putInt("privacy_idle_minutes", value.coerceIn(1, 1440)).apply() }
    var confirmBeforeUpload: Boolean
        get() = prefs.getBoolean("confirm_before_upload", true)
        set(value) { prefs.edit().putBoolean("confirm_before_upload", value).apply() }
    internal var lastUse: Long
        get() = prefs.getLong("privacy_last_use", 0)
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
    private var epoch = 0L
    private var mode = strict()
    private var initialized = false
    private var cleanups = 0
    var busy by mutableStateOf(false); private set

    inner class Session internal constructor(
        private val block: () -> Unit,
        private val clearCache: () -> Unit,
        private val unblock: () -> Unit,
        private val onRevoke: () -> Unit = {},
    ) {
        private var generation = 0L
        private var origin: String? = null
        private var ready: (() -> Unit)? = null
        private var closed = false
        internal val hasRequest: Boolean get() = origin != null
        @Volatile var allowed: Boolean = false; private set
        private fun pause() { allowed = false; block() }
        fun authorize(origin: String, ready: () -> Unit) {
            if (closed) return
            refreshPolicy()
            val time = now()
            val last = readLastUse()
            if (!initialized || (clients.none { it.hasRequest } && (last <= 0 || time < last || time - last >= ttlMillis()))) {
                initialized = true
                if (cleanups == 0 && (mode || last <= 0 || time < last || time - last >= ttlMillis())) cleanup(false, preservingRequester = this)
            }
            this.origin = origin
            this.ready = ready
            prepare()
        }
        private fun prepare() {
            val targetOrigin = origin ?: return
            pause()
            val token = ++generation
            val version = epoch
            enqueue { done ->
                if (closed || token != generation || version != epoch) { done(); return@enqueue }
                fun finish(ok: Boolean) {
                    if (ok && !closed && token == generation && version == epoch) {
                        allowed = true
                        writeLastUse(now())
                        val load = ready
                        ready = null
                        try { if (load != null) load() else unblock() } finally { done() }
                        return
                    }
                    done()
                }
                if (approvedGoogleOrigin(targetOrigin)) backend.seed(targetOrigin, ::finish) else finish(true)
            }
        }
        internal fun revoke() { generation++; origin = null; ready = null; pause(); onRevoke() }
        internal fun suspendRequest() { generation++; pause(); clearCache() }
        internal fun resumeRequest() { prepare() }
        fun close() {
            if (closed) return
            val wasActive = allowed
            closed = true
            revoke()
            clients.remove(this)
            if (wasActive) writeLastUse(now())
            if (mode || strict()) { clearCache(); onHide() }
        }
    }

    fun register(
        block: () -> Unit,
        clearCache: () -> Unit,
        unblock: () -> Unit = {},
        onRevoke: () -> Unit = {},
    ): Session = Session(block, clearCache, unblock, onRevoke).also { clients.add(it); block() }
    fun clearSession() { cleanup(false) }
    /** Hide without a constructed WebView still enforces strict process-wide cleanup. */
    fun onHide() { if (mode || strict()) cleanup(true) }
    fun refreshPolicy() {
        val current = strict()
        if (current != mode) { mode = current; cleanup(false) }
    }
    private fun cleanup(resume: Boolean, preservingRequester: Session? = null) {
        epoch++
        cleanups++
        clients.toList().forEach {
            if (resume || it === preservingRequester) it.suspendRequest() else { it.revoke(); it.suspendRequest() }
        }
        writeLastUse(0)
        enqueue { done -> backend.remove { backend.clearStorage(); cleanups--; done() } }
        if (resume) clients.toList().forEach { it.resumeRequest() }
    }
    private fun enqueue(job: (() -> Unit) -> Unit) { queue.addLast(job); busy = true; drain() }
    private fun drain() {
        if (running) return
        val job = queue.removeFirstOrNull() ?: run { busy = false; return }
        running = true
        job { running = false; drain() }
    }

    companion object {
        @Volatile private var instance: CookieSessionManager? = null
        fun get(context: Context): CookieSessionManager {
            check(Looper.myLooper() == Looper.getMainLooper())
            return instance ?: run {
                val prefs = PrivacyPreferences(context)
                CookieSessionManager(object : Backend {
                    override fun remove(done: () -> Unit) { CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); done() } }
                    override fun seed(origin: String, done: (Boolean) -> Unit) {
                        // Host-only, Secure cookie: never set on arbitrary provider/custom origins.
                        CookieManager.getInstance().setCookie(origin, "SOCS=CAI; Path=/; Secure; SameSite=Lax", done)
                    }
                    override fun clearStorage() { WebStorage.getInstance().deleteAllData() }
                }, { prefs.strict }, { prefs.idleMinutes * 60_000L }, { prefs.lastUse }, { prefs.lastUse = it })
                    .also { instance = it }
            }
        }
        internal fun approvedGoogleOrigin(origin: String): Boolean = try {
            val uri = URI(origin)
            uri.scheme == "https" && uri.rawUserInfo == null && uri.port == -1 &&
                uri.host in setOf("google.com", "www.google.com", "lens.google.com", "consent.google.com", "accounts.google.com", "sorry.google.com") &&
                (uri.rawPath.isNullOrEmpty() || uri.rawPath == "/") && uri.rawQuery == null && uri.rawFragment == null
        } catch (_: Exception) { false }
    }
}
