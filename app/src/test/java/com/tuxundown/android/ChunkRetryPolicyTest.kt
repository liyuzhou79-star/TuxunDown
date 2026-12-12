package com.tuxundown.android

import com.tuxundown.android.core.ChunkRetryPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9.6: ChunkRetryPolicy — the per-chunk budget is consecutive
 * failures without meaningful progress. A stall eviction or a
 * network blip must not abandon a chunk that is advancing,
 * while a dead server is still given up on after 3.
 */
class ChunkRetryPolicyTest {

    @Test
    fun meaningfulProgressResetsTheCounter() {
        assertEquals(
            0,
            ChunkRetryPolicy.nextConsecutiveNoProgress(
                2, ChunkRetryPolicy.MIN_PROGRESS_BYTES
            )
        )
        assertEquals(
            0,
            ChunkRetryPolicy.nextConsecutiveNoProgress(2, 512L * 1024)
        )
    }

    @Test
    fun dribbleStillCountsAsNoProgress() {
        assertEquals(
            3,
            ChunkRetryPolicy.nextConsecutiveNoProgress(
                2, ChunkRetryPolicy.MIN_PROGRESS_BYTES - 1
            )
        )
        assertEquals(1, ChunkRetryPolicy.nextConsecutiveNoProgress(0, 0))
    }

    @Test
    fun ordinaryFailureKeepsTheOldLimitOfThree() {
        assertTrue(ChunkRetryPolicy.shouldRetry(1, 1, networkError = false))
        assertTrue(ChunkRetryPolicy.shouldRetry(2, 2, networkError = false))
        assertFalse(ChunkRetryPolicy.shouldRetry(3, 3, networkError = false))
    }

    @Test
    fun networkFailureGetsSixAttemptsToRideOutABlip() {
        for (used in 1..5) {
            assertTrue(
                ChunkRetryPolicy.shouldRetry(used, used, networkError = true)
            )
        }
        assertFalse(ChunkRetryPolicy.shouldRetry(6, 6, networkError = true))
    }

    @Test
    fun evictProgressCyclesSurviveFarPastThreeAttempts() {
        // The pre-v9.6 killer: evicted, advance 256 KB, evicted…
        // Ten such cycles must all be allowed to continue.
        var noProgress = 0
        for (attempt in 1..10) {
            noProgress = ChunkRetryPolicy.nextConsecutiveNoProgress(
                noProgress, 256L * 1024
            )
            assertEquals(0, noProgress)
            assertTrue(
                ChunkRetryPolicy.shouldRetry(attempt, noProgress, false)
            )
        }
    }

    @Test
    fun absoluteCapBoundsEvenAProgressingChunk() {
        assertTrue(
            ChunkRetryPolicy.shouldRetry(
                ChunkRetryPolicy.MAX_ATTEMPTS - 1, 0, networkError = true
            )
        )
        assertFalse(
            ChunkRetryPolicy.shouldRetry(
                ChunkRetryPolicy.MAX_ATTEMPTS, 0, networkError = true
            )
        )
    }

    @Test
    fun backoffGrowsWithConsecutiveFailuresAndCaps() {
        assertEquals(500L, ChunkRetryPolicy.backoffBaseMs(0))
        assertEquals(500L, ChunkRetryPolicy.backoffBaseMs(1))
        assertEquals(1_000L, ChunkRetryPolicy.backoffBaseMs(2))
        assertEquals(2_500L, ChunkRetryPolicy.backoffBaseMs(5))
        assertEquals(3_000L, ChunkRetryPolicy.backoffBaseMs(6))
        assertEquals(3_000L, ChunkRetryPolicy.backoffBaseMs(99))
        assertEquals(400L, ChunkRetryPolicy.backoffBaseMs(1, 400L))
        assertEquals(2_000L, ChunkRetryPolicy.backoffBaseMs(5, 400L))
    }
}
