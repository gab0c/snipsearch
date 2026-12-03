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
        var removeThrows = false
        var seedThrows = false
        var storageThrows = false
        var beforePolicyRead: () -> Unit = {}
        /** Completes backend calls inside the call, as a cached native CookieManager can. */
        var sync = false
        val operations = mutableListOf<String>()
        val writes = mutableListOf<Long>()
        val callbacks = ArrayDeque<() -> Unit>()
        val manager = CookieSessionManager(object : CookieSessionManager.Backend {
            override fun remove(done: () -> Unit) { if (removeThrows) throw IllegalStateException(); operations += "remove"; if (sync) done() else callbacks.addLast(done) }
            override fun seed(origin: String, done: (Boolean) -> Unit) { if (seedThrows) throw IllegalStateException(); operations += "seed:$origin"; if (sync) done(seedAccepted) else callbacks.addLast { done(seedAccepted) } }
            override fun clearStorage() { if (storageThrows) throw IllegalStateException(); storageClears++ }
        }, { beforePolicyRead(); strict }, { ttl }, { last }, { last = it; writes += it }, { time })
        fun finish() { callbacks.removeFirst()() }
        fun drain() { while (callbacks.isNotEmpty()) finish() }
    }
    @Test fun expiredJarRevokesAuthorizedPeerBeforeNewRequestLoads() {
        val h = Harness()
        var revoked = 0
        val peer = h.manager.register({}, {}, onRevoke = { revoked++ })
        peer.authorize("https://www.google.com") {}
        h.drain()
        assertTrue(peer.allowed)
        h.time += h.ttl
        var loads = 0
        val next = h.manager.register({}, {})
        next.authorize("https://www.google.com") { loads++ }
        assertEquals(1, revoked)
        assertFalse(peer.allowed)
        assertFalse(next.allowed)
        assertEquals("remove", h.operations.last())
        assertEquals(0, loads)
        h.finish()
        assertEquals(0, loads)
        h.drain()
        assertEquals(1, loads)
        assertTrue(next.allowed)
    }

    @Test fun shorteningTtlExpiresALiveJarOnPolicyRefresh() {
        val h = Harness()
        h.ttl = 60 * 60_000L
        var revoked = 0
        val peer = h.manager.register({}, {}, onRevoke = { revoked++ })
        peer.authorize("https://www.google.com") {}
        h.drain()
        assertTrue(peer.allowed)
        h.time += 5 * 60_000L
        // Still live under both limits: no cleanup.
        h.ttl = 10 * 60_000L
        h.manager.refreshPolicy()
        assertEquals(0, revoked)
        assertTrue(peer.allowed)
        // Live under the old limit but expired under the shorter new one: clear now.
        h.ttl = 60_000L
        h.manager.refreshPolicy()
        assertEquals(1, revoked)
        assertFalse(peer.allowed)
        assertEquals("remove", h.operations.last())
        assertEquals(0L, h.last)
        h.drain()
        assertEquals(1, h.storageClears)
    }

    @Test fun strictRevocationNeitherNestsHideNorReloadsSupersededOrigin() {
        for (sync in listOf(true, false)) {
            val h = Harness()
            h.strict = true
            h.sync = sync
            var oldLoads = 0
            var newLoads = 0
            val requester = h.manager.register({}, {})
            requester.authorize("https://www.google.com") { oldLoads++ }
            h.drain()
            assertEquals(1, oldLoads)
            // A text view whose revocation closes its session, which would otherwise strict-hide.
            lateinit var peer: CookieSessionManager.Session
            var peerRevokes = 0
            peer = h.manager.register({}, {}, onRevoke = { peerRevokes++; peer.close() })
            peer.authorize("https://www.google.com") {}
            h.drain()
            h.operations.clear()
            val clearsBefore = h.storageClears
            h.time += h.ttl
            requester.authorize("https://lens.google.com") { newLoads++ }
            h.drain()
            assertEquals("revokes sync=$sync", 1, peerRevokes)
            assertEquals("sync=$sync", listOf("remove", "seed:https://lens.google.com"), h.operations)
            assertEquals("old loads sync=$sync", 1, oldLoads)
            assertEquals("new loads sync=$sync", 1, newLoads)
            assertEquals("clears sync=$sync", clearsBefore + 1, h.storageClears)
            assertTrue(requester.allowed)
            assertFalse(h.manager.busy)
        }
    }

    @Test fun authorizationStartedByARevocationCallbackWaitsForTheWipe() {
        for (sync in listOf(true, false)) {
            val h = Harness()
            h.sync = sync
            val old = h.manager.register({}, {})
            old.authorize("https://www.google.com") {}
            h.drain()
            h.operations.clear()
            var loads = 0
            var loadedAfterWipe = false
            val removesBefore = h.storageClears
            // An owner reacting to revocation immediately starts a new explicit request.
            h.manager.register({}, {}, onRevoke = {
                h.manager.register({}, {}).authorize("https://lens.google.com") {
                    loads++
                    loadedAfterWipe = h.storageClears > removesBefore
                }
            }).authorize("https://www.google.com") {}
            h.drain()
            h.operations.clear()
            h.manager.clearSession()
            if (!sync) {
                assertEquals(listOf("remove"), h.operations)
                h.finish()
                assertEquals(0, loads)
            }
            h.drain()
            assertEquals("sync=$sync", listOf("remove", "seed:https://lens.google.com"), h.operations)
            assertEquals("sync=$sync", 1, loads)
            assertTrue("sync=$sync", loadedAfterWipe)
        }
    }

    @Test fun strictHidesShareAWipeThatHasNotStartedButNotOneAlreadyRunning() {
        val h = Harness()
        h.strict = true
        val busy = h.manager.register({}, {})
        busy.authorize("https://www.google.com") {}
        h.drain()
        h.operations.clear()
        val clearsBefore = h.storageClears
        // One overlay hide closes several owners, e.g. text, a bridge and a housekeeping session.
        h.manager.register({}, {}).close() // Starts a wipe at once; it waits for the backend.
        h.manager.register({}, {}).close() // That wipe may predate this view's cookies: queue another.
        h.manager.onHide() // Covered by the queued wipe, which has not started yet.
        h.manager.register({}, {}).close()
        assertEquals(listOf("remove"), h.operations)
        h.drain()
        assertEquals(listOf("remove", "remove", "seed:https://www.google.com"), h.operations)
        assertEquals(clearsBefore + 2, h.storageClears)
        assertTrue(busy.allowed)
        // A hide after the wipes have finished is not covered and wipes again.
        h.manager.onHide()
        h.drain()
        assertEquals(clearsBefore + 3, h.storageClears)
    }

    @Test fun aPolicyChangeWipeAlsoServesAsTheFirstUseWipe() {
        for (sync in listOf(true, false)) {
            val h = Harness()
            h.sync = sync
            val session = h.manager.register({}, {})
            h.strict = true // Changed after the manager read its policy, before first use.
            var loads = 0
            session.authorize("https://www.google.com") { loads++ }
            h.drain()
            assertEquals("sync=$sync", listOf("remove", "seed:https://www.google.com"), h.operations)
            assertEquals(1, loads)
            assertEquals(1, h.storageClears)
        }
    }

    @Test fun cancelOrReplacementDuringAuthorizationWipesStopsTheOuterRequest() {
        for (sync in listOf(true, false)) for (expiredJar in listOf(false, true)) for (replace in listOf(false, true)) {
            val h = Harness()
            h.sync = sync
            var outerLoads = 0
            var replacementLoads = 0
            var denials = 0
            lateinit var session: CookieSessionManager.Session
            // Another owner reacts to its revocation by cancelling or replacing this request
            // without closing it.
            h.manager.register({}, {}, onRevoke = {
                if (replace) session.authorize("https://lens.google.com") { replacementLoads++ } else session.revokeRequest()
            })
            session = h.manager.register({}, {})
            h.writes.clear()
            // The wipe inside authorize is either a policy change or the expired-jar first-use wipe.
            if (expiredJar) h.last = 0 else h.strict = true
            session.authorize("https://www.google.com", onDenied = { denials++ }) { outerLoads++ }
            h.drain()
            val label = "sync=$sync expired=$expiredJar replace=$replace"
            assertEquals(label, 0, outerLoads)
            assertEquals(label, 0, denials)
            assertFalse(label, h.operations.contains("seed:https://www.google.com"))
            if (replace) {
                assertEquals(label, listOf("remove", "seed:https://lens.google.com"), h.operations)
                assertEquals(label, 1, replacementLoads)
                assertTrue(label, session.allowed)
            } else {
                assertEquals(label, listOf("remove"), h.operations)
                assertFalse(label, session.allowed)
                assertFalse(label, session.hasRequest)
                // No TTL renewal for a request that was cancelled before it was granted.
                assertTrue(label, h.writes.all { it == 0L })
            }
        }
    }

    @Test fun denialDuringTheFirstUseWipeIsReportedOnceAndNothingIsSeeded() {
        for (sync in listOf(true, false)) {
            val h = Harness()
            h.sync = sync
            h.removeThrows = true
            h.last = 0 // Expired: authorize wipes first, and that wipe fails.
            var loads = 0
            var denials = 0
            val session = h.manager.register({}, {})
            session.authorize("https://www.google.com", onDenied = { denials++ }) { loads++ }
            h.drain()
            assertEquals("sync=$sync", 1, denials)
            assertEquals(0, loads)
            assertTrue(h.operations.none { it.startsWith("seed:") })
            assertFalse(session.allowed)
            assertFalse(session.hasRequest)
        }
    }

    @Test fun aFailedWipeAfterCancelOrReplacementDeniesOnlyTheCurrentOwnerOnce() {
        for (sync in listOf(true, false)) for (expiredJar in listOf(false, true)) for (replace in listOf(false, true)) {
            val h = Harness()
            h.sync = sync
            var outerDenials = 0
            var outerLoads = 0
            var replacementDenials = 0
            var replacementLoads = 0
            lateinit var session: CookieSessionManager.Session
            var reacts = true // The other owner reacts to its first revocation only.
            h.manager.register({}, {}, onRevoke = {
                if (reacts) {
                    reacts = false
                    if (replace) session.authorize("https://lens.google.com", onDenied = { replacementDenials++ }) { replacementLoads++ }
                    else session.revokeRequest()
                }
            })
            session = h.manager.register({}, {})
            h.storageThrows = true // The wipe inside authorize fails, now or when its callback arrives.
            if (expiredJar) h.last = 0 else h.strict = true
            session.authorize("https://www.google.com", onDenied = { outerDenials++ }) { outerLoads++ }
            h.drain()
            val label = "sync=$sync expired=$expiredJar replace=$replace"
            assertEquals(label, 0, outerDenials)
            assertEquals(label, 0, outerLoads)
            assertEquals(label, if (replace) 1 else 0, replacementDenials)
            assertEquals(label, 0, replacementLoads)
            assertTrue(label, h.operations.none { it.startsWith("seed:") })
            assertFalse(label, session.allowed)
            assertTrue(label, h.manager.clearFailed)
            // Recovery: the next explicit request wipes again and proceeds.
            h.storageThrows = false
            var recovered = 0
            session.authorize("https://www.google.com", onDenied = { fail(label) }) { recovered++ }
            h.drain()
            assertEquals(label, 1, recovered)
            assertTrue(label, session.allowed)
        }
    }

    @Test fun aNewRequestOwnsTheDenialEvenIfThePreviousCallbackRevokes() {
        for (sync in listOf(true, false)) {
            val h = Harness()
            h.sync = sync
            var previousDenials = 0
            var currentDenials = 0
            var currentLoads = 0
            lateinit var session: CookieSessionManager.Session
            session = h.manager.register({}, {})
            // A granted earlier request whose stale denial callback would revoke reentrantly.
            session.authorize("https://www.google.com", onDenied = { previousDenials++; session.revokeRequest() }) {}
            h.drain()
            assertTrue(session.allowed)
            h.storageThrows = true
            h.strict = true // The new request's own policy refresh wipes, and that wipe fails.
            session.authorize("https://lens.google.com", onDenied = { currentDenials++ }) { currentLoads++ }
            h.drain()
            assertEquals("sync=$sync", 0, previousDenials)
            assertEquals("sync=$sync", 1, currentDenials)
            assertEquals("sync=$sync", 0, currentLoads)
            assertFalse(session.allowed)
            assertFalse(session.hasRequest)
        }
    }

    @Test fun aPolicyReadFailureRevokesThePriorGrantAndLeavesNoDenialCallbackBehind() {
        val h = Harness()
        var thrownDenials = 0
        var blocked = true
        val session = h.manager.register(block = { blocked = true }, clearCache = {})
        session.authorize("https://www.google.com") { blocked = false }
        h.drain()
        assertTrue(session.allowed)
        assertFalse(blocked)
        h.beforePolicyRead = { error("Policy unavailable") }
        assertThrows(IllegalStateException::class.java) {
            session.authorize("https://www.google.com", onDenied = { thrownDenials++ }) {}
        }
        h.beforePolicyRead = {}
        assertFalse(session.allowed)
        assertTrue(blocked)
        assertFalse(session.hasRequest)
        // A later failed wipe must not reach the abandoned request's callback.
        h.storageThrows = true
        h.manager.clearSession()
        h.drain()
        assertEquals(0, thrownDenials)
        h.storageThrows = false
        var loads = 0
        session.authorize("https://www.google.com") { loads++ }
        h.drain()
        assertEquals(1, loads)
    }

    @Test fun aThrowingPolicyReadLeavesAReentrantReplacementIntact() {
        for (sync in listOf(true, false)) {
            val h = Harness().apply { this.sync = sync }
            val session = h.manager.register({}, {})
            var replacementLoads = 0
            h.beforePolicyRead = {
                h.beforePolicyRead = {}
                session.authorize("https://lens.google.com", onDenied = { fail("Replacement denied") }) {
                    replacementLoads++
                }
                error("Outer policy read failed")
            }

            assertThrows(IllegalStateException::class.java) {
                session.authorize("https://www.google.com") { fail("Superseded request loaded") }
            }
            h.drain()
            assertEquals(listOf("seed:https://lens.google.com"), h.operations)
            assertEquals(1, replacementLoads)
            assertTrue(session.allowed)
        }
    }

    @Test fun strictCloseOutsideCleanupStillHidesWithoutRenewingLastUse() {
        val h = Harness()
        h.strict = true
        val view = h.manager.register({}, {})
        view.authorize("https://www.google.com") {}
        h.drain()
        val other = h.manager.register({}, {})
        other.authorize("https://www.google.com") {}
        h.drain()
        h.operations.clear()
        h.writes.clear()
        h.time += 1_000L
        view.close()
        assertEquals(listOf("remove"), h.operations)
        assertFalse(other.allowed)
        // Strict close only zeroes the timestamp; it never renews a jar it is about to clear.
        assertEquals(listOf(0L), h.writes)
        h.drain()
        assertTrue(other.allowed)
        assertEquals(listOf("remove", "seed:https://www.google.com"), h.operations)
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
        for (origin in listOf("http://www.google.com", "https://www.google.com:444", "https://www.google.com.evil.test", "https://evil@www.google.com", "https://www.google.com/search", "https://www.google.com?x=1")) {
            assertFalse(origin, CookieSessionManager.approvedGoogleOrigin(origin))
        }
    }
    @Test fun denialAndCancelRemoveArmedRequestWithoutTimestampOrReplay() {
        val h = Harness().apply { seedAccepted = false }
        var denied = 0
        var loads = 0
        val session = h.manager.register({}, {})
        session.authorize("https://lens.google.com", onDenied = { denied++ }) { loads++ }
        h.drain()
        assertEquals(1, denied)
        assertFalse(session.hasRequest)
        h.strict = true
        h.manager.onHide()
        h.drain()
        assertEquals(0, loads)
        assertEquals(1, h.operations.count { it.startsWith("seed:") })
        h.seedAccepted = true
        h.manager.refreshPolicy()
        h.drain()
        h.last = h.time
        session.authorize("https://lens.google.com") { loads++ }
        session.revokeRequest()
        h.time += 1000
        h.drain()
        assertFalse(session.allowed)
        assertFalse(session.hasRequest)
        assertEquals(h.time - 1000, h.last)
    }

    @Test fun expiredSameSessionAndExpiredCloseDoNotRenewTtl() {
        val h = Harness()
        val session = h.manager.register({}, {})
        var loads = 0
        session.authorize("https://example.org") { loads++ }
        h.time += h.ttl + 1
        session.authorize("https://example.org") { loads++ }
        assertEquals(1, loads)
        assertEquals("remove", h.operations.last())
        h.drain()
        assertEquals(2, loads)
        val last = h.last
        h.time += h.ttl + 1
        session.close()
        assertEquals(last, h.last)
        h.manager.register({}, {}).authorize("https://example.org") { loads++ }
        assertEquals("remove", h.operations.last())
        h.drain()
        assertEquals(3, loads)
    }

    @Test fun backendExceptionsUnwindAndNextExplicitActionCanRecover() {
        for (kind in listOf("remove", "storage", "seed")) {
            val h = Harness()
            h.removeThrows = kind == "remove"
            h.storageThrows = kind == "storage"
            h.seedThrows = kind == "seed"
            if (kind != "seed") h.last = 0
            val session = h.manager.register({}, {})
            var denied = 0
            var loads = 0
            session.authorize("https://www.google.com", onDenied = { denied++ }) { loads++ }
            h.drain()
            assertFalse(kind, h.manager.busy)
            assertFalse(kind, session.allowed)
            assertEquals(kind, 1, denied)
            h.removeThrows = false; h.storageThrows = false; h.seedThrows = false
            session.authorize("https://www.google.com") { loads++ }
            h.drain()
            assertTrue(kind, session.allowed)
            assertFalse(kind, h.manager.busy)
            assertEquals(kind, 1, loads)
        }
    }

    @Test fun reentrantRevocationCannotCallDestroyedViewOrResumeEarly() {
        val h = Harness()
        var bClosed = false
        var callsAfterClose = 0
        lateinit var b: CookieSessionManager.Session
        val a = h.manager.register({}, {}, onRevoke = { b.close(); bClosed = true })
        b = h.manager.register({ if (bClosed) callsAfterClose++ }, { if (bClosed) callsAfterClose++ })
        a.authorize("https://example.org") {}
        b.authorize("https://example.org") {}
        h.manager.clearSession()
        h.drain()
        assertTrue(bClosed)
        assertEquals(0, callsAfterClose)
        assertFalse(a.allowed || b.allowed)
        assertFalse(h.manager.busy)
    }

    @Test fun cancelDuringReadyAndDuringBlockCannotRenewOrLoad() {
        val h = Harness()
        val session = h.manager.register({}, {})
        h.time += 100
        session.authorize("https://example.org") { session.revokeRequest() }
        assertEquals(h.time - 100, h.last)
        var cancelInBlock = false
        lateinit var b: CookieSessionManager.Session
        b = h.manager.register({ if (cancelInBlock) { cancelInBlock = false; b.revokeRequest() } }, {})
        cancelInBlock = true
        b.authorize("https://example.org") { fail("cancelled by block") }
        assertFalse(b.allowed)
        assertFalse(b.hasRequest)
        assertFalse(h.manager.busy)
    }

    @Test fun duplicateBackendCompletionCannotUnwindNewerJob() {
        val h = Harness()
        var loads = 0
        val a = h.manager.register({}, {})
        a.authorize("https://www.google.com") { loads++ }
        val old = h.callbacks.removeFirst()
        old()
        a.authorize("https://www.google.com") { loads++ }
        assertTrue(h.manager.busy)
        old()
        assertTrue(h.manager.busy)
        h.drain()
        assertEquals(2, loads)
        assertFalse(h.manager.busy)
    }

    @Test fun canonicalDefaultPortIsScopedButAccountsAndUserinfoAreNot() {
        assertEquals("https://lens.google.com", CookieSessionManager.canonicalGoogleOrigin("HTTPS://LENS.GOOGLE.COM:443"))
        assertFalse(CookieSessionManager.approvedGoogleOrigin("https://accounts.google.com"))
        assertFalse(CookieSessionManager.approvedGoogleOrigin("https://lens.google.com.evil.test"))
    }

    @Test fun activeInteractionRenewsIdleTimeButExpiredOrRevokedRequestsCannot() {
        val h = Harness()
        var revoked = 0
        val session = h.manager.register({}, {}, onRevoke = { revoked++ })
        session.authorize("https://example.org") {}
        h.time += h.ttl / 2
        session.noteInteraction()
        assertEquals(h.time, h.last)
        h.time += h.ttl
        session.noteInteraction()
        assertEquals(1, revoked)
        assertFalse(session.allowed)
        assertEquals(0L, h.last)
        h.drain()
        session.noteInteraction()
        assertEquals(0L, h.last)
    }

    @Test fun raisingTtlCannotReviveJarExpiredUnderPreviousLimit() {
        val h = Harness()
        var revoked = 0
        val peer = h.manager.register({}, {}, onRevoke = { revoked++ })
        peer.authorize("https://example.org") {}
        h.time += h.ttl * 2
        h.ttl *= 4
        h.manager.refreshPolicy()
        assertEquals(1, revoked)
        assertFalse(peer.allowed)
        assertTrue(h.manager.busy)
        assertEquals(0L, h.last)
        h.drain()
        var loads = 0
        h.manager.register({}, {}).authorize("https://example.org") { loads++ }
        assertEquals(1, loads)
        assertTrue(h.operations.contains("remove"))
    }

    @Test fun manualClearReportsCompletionAndFailureAfterAsyncBarrier() {
        val h = Harness()
        val results = mutableListOf<Boolean>()
        h.manager.clearSession { results += it }
        assertTrue(results.isEmpty())
        h.drain()
        assertEquals(listOf(true), results)
        h.storageThrows = true
        h.manager.clearSession { results += it }
        h.drain()
        assertEquals(listOf(true, false), results)
        assertTrue(h.manager.clearFailed)
    }

    @Test fun consentPresetPreservesIntendedOptOutStateAndSessionScope() {
        val header = CookieSessionManager.GOOGLE_OPTOUT_CONSENT_COOKIE
        val parts = header.split("; ")
        val bytes = java.util.Base64.getUrlDecoder().decode(parts.first().removePrefix("SOCS="))
        // Regression guard for the intended state1 compatibility preset, not proof of Google's policy.
        assertEquals(8, bytes[0].toInt())
        assertEquals(1, bytes[1].toInt())
        assertEquals(listOf("Domain=.google.com", "Path=/", "Secure", "SameSite=Lax"), parts.drop(1))
        assertFalse(header.contains("Max-Age", ignoreCase = true))
        assertFalse(header.contains("Expires", ignoreCase = true))
    }

    @Test fun startupHousekeepingDoesNotRevokeIdlePreparationsButManualClearDoes() {
        val h = Harness().apply { last = 0 }
        var revoked = 0
        h.manager.register({}, {}, onRevoke = { revoked++ }, preparationOnly = true)
        h.manager.register({}, {}).authorize("https://example.org") {}
        h.drain()
        assertEquals(0, revoked)
        h.manager.clearSession()
        h.drain()
        assertEquals(1, revoked)
    }

    @Test fun expiredHousekeepingRevokesPreviouslyAuthorizedButCancelledView() {
        val h = Harness()
        var revoked = 0
        val peer = h.manager.register({}, {}, onRevoke = { revoked++ })
        peer.authorize("https://www.google.com") {}
        h.drain()
        peer.revokeRequest()
        assertFalse(peer.hasRequest)
        h.time += h.ttl
        h.manager.register({}, {}).authorize("https://example.org") {}
        h.drain()
        assertEquals(1, revoked)
    }

}
