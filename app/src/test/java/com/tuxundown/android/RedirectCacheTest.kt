package com.tuxundown.android

import com.tuxundown.android.core.RedirectCache
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * v9.8.0: redirect final-address cache — a source whose chain
 * landed on a range-serving final address is asked directly for
 * the rest of the run (TTL-bounded), an expired signature drops
 * the entry so the retry re-walks, and a single-use final
 * address disables caching for that source instead of looping.
 */
class RedirectCacheTest {

    private val src = "https://example.com/releases/file.zip"
    private val mirror = "https://mirror.example.net/file.zip"
    private val fin = "https://cdn.example.net/signed/file.zip?sig=abc"
    private val fin2 = "https://cdn2.example.net/signed/file.zip?sig=def"

    @Test
    fun landingSeedsAndHitReturnsFinal() {
        val c = RedirectCache()
        assertNull(c.cachedFinal(src, 0))
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 1_000)
        assertEquals(fin, c.cachedFinal(src, 1_000))
        assertEquals(fin, c.cachedFinal(src, 1_000 + RedirectCache.TTL_MS - 1))
    }

    @Test
    fun onlyRedirected206LandingsAreStored() {
        val c = RedirectCache()
        // No hop: the source IS the final address, nothing to skip.
        c.recordLanding(src, src, hops = 0, code = 206, nowMs = 0)
        assertNull(c.cachedFinal(src, 0))
        // 200: Range ignored or a portal page — never pinned.
        c.recordLanding(src, fin, hops = 1, code = 200, nowMs = 0)
        assertNull(c.cachedFinal(src, 0))
        // Error landing stores nothing.
        c.recordLanding(src, fin, hops = 2, code = 403, nowMs = 0)
        assertNull(c.cachedFinal(src, 0))
        // Final equal to source despite hops (self-redirect): no-op.
        c.recordLanding(src, src, hops = 1, code = 206, nowMs = 0)
        assertNull(c.cachedFinal(src, 0))
    }

    @Test
    fun ttlExpiryForcesRewalkAndRefresh() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        assertNull(c.cachedFinal(src, RedirectCache.TTL_MS))
        // The re-walk lands on a fresh signature and re-seeds.
        c.recordLanding(src, fin2, hops = 1, code = 206, nowMs = RedirectCache.TTL_MS)
        assertEquals(fin2, c.cachedFinal(src, RedirectCache.TTL_MS))
    }

    @Test
    fun provenEntryFailureDropsAndAllowsRecache() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        repeat(RedirectCache.MIN_SUCCESSES_TO_TRUST - 1) { c.recordSuccess(src) }
        // Signature expires after honest service: drop, re-walk,
        // re-cache — the ordinary recovery.
        c.recordFailure(src)
        assertNull(c.cachedFinal(src, 0))
        c.recordLanding(src, fin2, hops = 1, code = 206, nowMs = 10)
        assertEquals(fin2, c.cachedFinal(src, 10))
    }

    @Test
    fun singleUseEntryFailureDisablesSourceForRun() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        // Barely used, then dead: single-use token shape. Caching
        // stops for this source; later landings store nothing.
        c.recordFailure(src)
        assertNull(c.cachedFinal(src, 0))
        c.recordLanding(src, fin2, hops = 1, code = 206, nowMs = 10)
        assertNull(c.cachedFinal(src, 10))
    }

    @Test
    fun boundarySuccessCountDecidesBurn() {
        // One success short of trust: burn disables.
        val short = RedirectCache()
        short.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        repeat(RedirectCache.MIN_SUCCESSES_TO_TRUST - 2) { short.recordSuccess(src) }
        short.recordFailure(src)
        short.recordLanding(src, fin2, hops = 1, code = 206, nowMs = 10)
        assertNull(short.cachedFinal(src, 10))
        // Exactly at trust (seeding landing + MIN-1 uses): expiry.
        val trusted = RedirectCache()
        trusted.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        repeat(RedirectCache.MIN_SUCCESSES_TO_TRUST - 1) { trusted.recordSuccess(src) }
        trusted.recordFailure(src)
        trusted.recordLanding(src, fin2, hops = 1, code = 206, nowMs = 10)
        assertEquals(fin2, trusted.cachedFinal(src, 10))
    }

    @Test
    fun failureWaveOnExpiredEntryDropsOnceAndNeverBurns() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        repeat(RedirectCache.MIN_SUCCESSES_TO_TRUST) { c.recordSuccess(src) }
        // A whole worker wave reports the same expiry.
        repeat(128) { c.recordFailure(src) }
        assertNull(c.cachedFinal(src, 0))
        // Still cacheable: the wave was one expiry, not a burn.
        c.recordLanding(src, fin2, hops = 1, code = 206, nowMs = 10)
        assertEquals(fin2, c.cachedFinal(src, 10))
    }

    @Test
    fun sourcesAreIsolated() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        c.recordLanding(mirror, fin2, hops = 2, code = 206, nowMs = 0)
        assertEquals(fin, c.cachedFinal(src, 0))
        assertEquals(fin2, c.cachedFinal(mirror, 0))
        // Burning the primary leaves the mirror cached.
        c.recordFailure(src)
        assertNull(c.cachedFinal(src, 0))
        assertEquals(fin2, c.cachedFinal(mirror, 0))
        // A failure report for an unknown source is a no-op.
        c.recordFailure("https://unknown.example/x")
        assertEquals(fin2, c.cachedFinal(mirror, 0))
    }

    @Test
    fun rewalkLandingReplacesFinalAndResetsProof() {
        val c = RedirectCache()
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = 0)
        repeat(RedirectCache.MIN_SUCCESSES_TO_TRUST) { c.recordSuccess(src) }
        // TTL re-walk lands elsewhere: new entry, proof restarts,
        // so an immediate death of the NEW address is a burn.
        c.recordLanding(src, fin2, hops = 1, code = 206, nowMs = RedirectCache.TTL_MS)
        assertEquals(fin2, c.cachedFinal(src, RedirectCache.TTL_MS))
        c.recordFailure(src)
        c.recordLanding(src, fin, hops = 1, code = 206, nowMs = RedirectCache.TTL_MS)
        assertNull(c.cachedFinal(src, RedirectCache.TTL_MS))
    }
}
