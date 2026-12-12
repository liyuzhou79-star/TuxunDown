package com.tuxundown.android.core

/**
 * v9.6: per-chunk retry budget judged by PROGRESS, not by a
 * flat attempt count. Pure — unit-tested.
 *
 * Until v9.5 every chunk/part/segment got exactly 3 attempts,
 * whatever happened inside them. Two ordinary events burned
 * that budget for no good reason:
 * - A stall eviction (StallPolicy drops the connection) makes
 *   the read throw, so being evicted cost an attempt. A chunk
 *   on a slow-but-alive path could be evicted three times —
 *   advancing hundreds of KB between evictions — and then be
 *   abandoned, failing the whole task and forcing a restart
 *   that re-climbs the connection ladder from scratch.
 * - A seconds-long network blip (Wi-Fi switch, lift, tunnel)
 *   failed every in-flight chunk three times in about a
 *   second and a half of backoff; the blip had not even ended
 *   before the budget ran out, so the task failed / parked
 *   instead of riding it out in place.
 *
 * The budget is now CONSECUTIVE failures without meaningful
 * progress: an attempt that advanced the part by at least
 * [MIN_PROGRESS_BYTES] resets the counter (the path works,
 * it is just flaky), while a dribble below that still counts
 * as no progress, so a server trickling a few bytes per
 * reset cannot keep a chunk alive forever. Ordinary failures
 * (server refusals and the like) keep the old limit of
 * [NO_PROGRESS_LIMIT] — a dead server is not ground on any
 * longer than before. Network-class failures
 * (NetRetry.isNetworkError) get [NETWORK_NO_PROGRESS_LIMIT]:
 * with the growing backoff that rides out a blip of several
 * seconds in place, keeping the scaler's ladder. An absolute
 * cap of [MAX_ATTEMPTS] bounds even the progressing case.
 */
object ChunkRetryPolicy {

    /** Absolute per-chunk attempt cap, progress or not. */
    const val MAX_ATTEMPTS = 24

    /** Consecutive no-progress failures tolerated before giving
     *  up on an ordinary (non-network) failure — the pre-v9.6
     *  flat 3, preserved for server refusals. */
    const val NO_PROGRESS_LIMIT = 3

    /** Same, for network-class failures: enough attempts, with
     *  the backoff below, to span a several-second outage. */
    const val NETWORK_NO_PROGRESS_LIMIT = 6

    /** An attempt must advance at least this much to reset the
     *  consecutive counter; less is a dribble, not progress. */
    const val MIN_PROGRESS_BYTES = 16L * 1024

    /** The consecutive no-progress count after a failed attempt
     *  that advanced [progressedBytes]. */
    fun nextConsecutiveNoProgress(previous: Int, progressedBytes: Long): Int =
        if (progressedBytes >= MIN_PROGRESS_BYTES) 0 else previous + 1

    /**
     * May another attempt follow? [attemptsUsed] attempts have
     * already run (the one that just failed included) and the
     * last [consecutiveNoProgress] of them made no meaningful
     * progress. [networkError] classifies the failure that just
     * happened.
     */
    fun shouldRetry(
        attemptsUsed: Int,
        consecutiveNoProgress: Int,
        networkError: Boolean,
    ): Boolean {
        if (attemptsUsed >= MAX_ATTEMPTS) return false
        val limit = if (networkError) {
            NETWORK_NO_PROGRESS_LIMIT
        } else {
            NO_PROGRESS_LIMIT
        }
        return consecutiveNoProgress < limit
    }

    /**
     * Backoff base before the next attempt (BackoffJitter is
     * applied by the caller): [unitMs] per consecutive
     * no-progress failure, at least one unit (a progressing
     * chunk that keeps getting evicted still pauses briefly),
     * capped at six units so the wait never grows unbounded.
     */
    fun backoffBaseMs(consecutiveNoProgress: Int, unitMs: Long = 500L): Long =
        unitMs * consecutiveNoProgress.coerceIn(1, 6)
}
