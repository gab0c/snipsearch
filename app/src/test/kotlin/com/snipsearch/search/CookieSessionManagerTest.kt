package com.snipsearch.search

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.ConscryptMode

@RunWith(RobolectricTestRunner::class)
@ConscryptMode(ConscryptMode.Mode.OFF)
class CookieSessionManagerTest {
    private class Harness {
        var strict = false
        var time = 100_000L
        var last = time
        var ttl = 60_000L
        var storageClears = 0
        var seedAccepted = true
        val operations = mutableListOf<String>()
        val callbacks = ArrayDeque<() -> Unit>()
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { operations += "remove"; callbacks.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) { operations += "seed:$origin"; callbacks.addLast { done(seedAccepted) } }
            override fun clearStorage() { storageClears++ }
        }, { strict }, { ttl }, { last }, { last = it }, { time })
        fun finish() { callbacks.removeFirst()() }
        fun drain() { while (callbacks.isNotEmpty()) finish() }
    }
    @Test fun registrationNeverSeedsOrLoads() {
        val h = Harness()
        var blocks = 0
        val session = h.manager.register({ blocks++ }, {})
        assertFalse(session.allowed)
        assertEquals(1, blocks)
        assertTrue(h.operations.isEmpty())
    }
    @Test fun clearDuringSeedDoesNotResurrectCookiesOrLoadStaleRequest() {
        val h = Harness()
        var loads = 0
        val session = h.manager.register({}, {})
        session.authorize("https://www.google.com") { loads++ }
        h.manager.clearSession()
        assertFalse(session.allowed)
        h.finish() // old seed callback must not authorize
        assertEquals(listOf("seed:https://www.google.com", "remove"), h.operations)
        h.finish()
        assertEquals(0, loads)
        assertFalse(h.manager.busy)
        assertEquals(1, h.storageClears)
    }
    @Test fun newExplicitSearchWaitsForClearAndSeed() {
        val h = Harness()
        var loads = 0
        val a = h.manager.register({}, {})
        a.authorize("https://www.google.com") { fail("stale") }
        h.manager.clearSession()
        val b = h.manager.register({}, {})
        b.authorize("https://www.google.com") { loads++ }
        assertEquals(0, loads)
        h.drain()
        assertEquals(1, loads)
        assertTrue(b.allowed)
        assertEquals("seed:https://www.google.com", h.operations.last())
    }
    @Test fun strictHideBarrierPrecedesNewSessionAndLateSeedCannotLoad() {
        val h = Harness().apply { strict = true }
        val a = h.manager.register({}, {})
        a.authorize("https://www.google.com") { fail("closed") }
        a.close()
        var loads = 0
        val b = h.manager.register({}, {})
        b.authorize("https://www.google.com") { loads++ }
        h.drain()
        assertEquals(1, loads)
        assertTrue(b.allowed)
        assertTrue(h.storageClears >= 1)
    }
    @Test fun modeToggleRevokesAllViewsAndClearsTheirCaches() {
        val h = Harness()
        var caches = 0
        val a = h.manager.register({}, { caches++ })
        val b = h.manager.register({}, { caches++ })
        a.authorize("https://example.org") {}
        b.authorize("https://example.org") {}
        assertTrue(a.allowed && b.allowed)
        h.strict = true
        h.manager.refreshPolicy()
        assertFalse(a.allowed || b.allowed)
        assertEquals(2, caches)
        h.drain()
        h.strict = false
        h.manager.refreshPolicy()
        h.drain()
        assertEquals(2, h.storageClears)
    }
    @Test fun strictOldViewHidePausesAndRestoresNewerExplicitRequestAfterCleanup() {
        val h = Harness().apply { strict = true }
        var caches = 0
        val a = h.manager.register({}, {})
        val b = h.manager.register({}, { caches++ })
        var loads = 0
        b.authorize("https://www.google.com") { loads++ }
        h.drain()
        caches = 0
        a.close()
        assertFalse(b.allowed)
        assertEquals(1, caches)
        h.drain()
        assertTrue(b.allowed)
        assertEquals(1, loads)
        assertEquals("seed:https://www.google.com", h.operations.last())
    }
    @Test fun smartTtlSurvivesRestartAndClockRollbackExpires() {
        for (last in listOf(0L, 1L, 200_000L)) {
            val h = Harness().apply { this.last = last }
            val session = h.manager.register({}, {})
            var loads = 0
            session.authorize("https://example.org") { loads++ }
            assertEquals(listOf("remove"), h.operations)
            assertEquals(0, loads)
            h.drain()
            assertEquals(1, loads)
        }
        val h = Harness()
        h.manager.register({}, {}).authorize("https://example.org") {}
        assertTrue(h.operations.isEmpty())
    }
    @Test fun closeDuringSeedAndRepeatedAuthorizationUseLatestOnly() {
        val h = Harness()
        val a = h.manager.register({}, {})
        a.authorize("https://www.google.com") { fail("superseded") }
        var loads = 0
        a.authorize("https://www.google.com") { loads++ }
        h.drain()
        assertEquals(1, loads)
        a.authorize("https://www.google.com") { fail("closed") }
        a.close()
        h.drain()
        assertFalse(a.allowed)
    }
    @Test fun concurrentExplicitRequestsShareStartupCleanupWithoutRevokingEachOther() {
        val h = Harness().apply { last = 0 }
        val a = h.manager.register({}, {})
        val b = h.manager.register({}, {})
        var loads = 0
        a.authorize("https://www.google.com") { loads++ }
        b.authorize("https://www.google.com") { loads++ }
        h.finish() // startup cleanup; first seed now pending
        assertEquals(listOf("remove", "seed:https://www.google.com"), h.operations)
        val c = h.manager.register({}, {})
        c.authorize("https://www.google.com") { loads++ }
        h.drain()
        assertEquals(3, loads)
        assertTrue(a.allowed && b.allowed && c.allowed)
        assertEquals(1, h.storageClears)
    }

    @Test fun manualClearRevokesAllAndDoesNotReload() {
        val h = Harness()
        val a = h.manager.register({}, {})
        val b = h.manager.register({}, {})
        var loads = 0
        a.authorize("https://example.org") { loads++ }
        b.authorize("https://example.org") { loads++ }
        h.manager.clearSession()
        h.drain()
        assertFalse(a.allowed || b.allowed)
        assertEquals(2, loads)
    }
    @Test fun refusedConsentSeedNeverEnablesNetwork() {
        val h = Harness().apply { seedAccepted = false }
        val session = h.manager.register({}, {})
        session.authorize("https://www.google.com") { fail("seed refused") }
        h.drain()
        assertFalse(session.allowed)
        assertFalse(h.manager.busy)
    }
    @Test fun strictHideWithoutWebViewStillClearsGlobalStorage() {
        val h = Harness().apply { strict = true }
        h.manager.onHide()
        assertTrue(h.manager.busy)
        h.drain()
        assertEquals(1, h.storageClears)
        assertEquals(0L, h.last)
    }

    @Test fun consentIsExactHttpsOriginOnly() {
        assertTrue(CookieSessionManager.approvedGoogleOrigin("https://www.google.com"))
        assertTrue(CookieSessionManager.approvedGoogleOrigin("https://lens.google.com"))
        for (origin in listOf("http://www.google.com", "https://www.google.com:443", "https://www.google.com.evil.test", "https://evil@www.google.com", "https://www.google.com/search", "https://www.google.com?x=1")) {
            assertFalse(origin, CookieSessionManager.approvedGoogleOrigin(origin))
        }
    }
}
