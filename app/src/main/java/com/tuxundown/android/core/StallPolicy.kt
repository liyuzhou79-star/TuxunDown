package com.tuxundown.android.core

/**
 * Speed-aware stall eviction (v4.6, audit round 31 step B) — pure
 * logic, unit-tested.
 *
 * The segmented sampler evicts a part whose position has not
 * advanced for a while while the rest of the task IS moving: the
 * connection is dropped and the worker retries the part from its
 * current offset (bytes already written and the chunk bitmap are
 * untouched — see DownloadEngine.downloadRange). Until v4.5 the
 * patience was a flat 12 s at every speed. That is the wrong shape
 * at both ends:
 * - At high aggregate speed a dead connection wastes ABSOLUTE
 *   bandwidth: a task moving at 4 MB/s loses ~48 MB of would-be
 *   progress to one connection stalled for the full 12 s.
 * - At low aggregate speed every connection looks slow; churning
 *   them costs a fresh TCP+TLS handshake each time and buys
 *   nothing, so patience there must never be WORSE than the old
 *   flat 12 s.
 * So the threshold FALLS monotonically as the task's aggregate
 * speed rises, from [MAX_THRESHOLD_MS] down to a floor of
 * [MIN_THRESHOLD_MS].
 *
 * Which speed? The caller passes task.speedBps — the sampler's
 * EMA ((3*old + instant)/4, updated on the same 1 s tick just
 * before the eviction block, and the same number ThreadScaler
 * judges). The tick's INSTANTANEOUS speed was rejected: it is a
 * single 1 s byte delta, so one bursty tick (a big buffer flush
 * from a sibling connection) would slash the threshold for that
 * tick and evict a connection that is merely slow-starting,
 * while one quiet tick would spare a genuinely dead one. The
 * EMA needs ~4 ticks to swing fully, which is exactly the
 * stability a kill decision wants, and it costs no freshness
 * that matters: a stall is by definition several seconds old
 * before it can be judged at all.
 *
 * "Stalled" needs no new definition: the caller measures
 * now - ActiveChunk.lastAdvanceMs, and lastAdvanceMs advances
 * ONLY when bytes are written to the file (downloadRange's read
 * loop) — plus the sampler's own anti-spam stamp after an
 * eviction, which grants the retried part a fresh full window.
 *
 * v9.9 adds the trickle layer below ([shouldEvictTrickle]) for
 * the connection that never quite stalls: bytes keep arriving,
 * just far below its fair share. Same patience curve, judged
 * on a sampler-kept window instead of the last-byte clock.
 */
object StallPolicy {

    /** Patience at (and below) [LOW_SPEED_BPS]: the pre-v4.6 flat
     *  value — low-speed behaviour never gets worse. */
    const val MAX_THRESHOLD_MS = 12_000L

    /**
     * The floor, at (and above) [HIGH_SPEED_BPS]. v7.7 (Step
     * B3): lowered 4 s -> 3 s on the user's speed-first ruling,
     * so a dead connection at full speed is taken over one
     * second sooner. The anti-thrash argument still holds at
     * 3 s: a verdict needs more than one tick of evidence by
     * construction (the stall age itself must exceed this),
     * and 3 s sits safely above the jitter it must not punish —
     * a fresh connection's TCP+TLS handshake is a few round
     * trips (well under 1 s even on a 300 ms RTT link), TCP
     * slow start ramps over a similar span, and the 1 s tick
     * quantises the measured stall age by up to a full second.
     * Below ~3 s a slow-but-alive connection could be killed
     * before its first bytes land, and its replacement would
     * face the same clock — a thrash loop. (A connection that
     * is truly dead is still bounded independently: every
     * engine connection carries a 30 s read timeout, set in
     * openFollowingRedirects.) The low-speed end is UNCHANGED:
     * [MAX_THRESHOLD_MS] stays 12 s, so slow tasks keep the
     * pre-v4.6 patience exactly; only the high-speed portion
     * of the curve steepens (the interpolation span widens
     * from 8 s to 9 s of drop). The guards in [shouldEvict]
     * are untouched — a lone active connection is still never
     * evicted, and a task that is not moving at all still
     * evicts nobody.
     */
    const val MIN_THRESHOLD_MS = 3_000L

    /** At or below this aggregate speed the threshold is the max:
     *  256 KiB/s. Below it, per-connection shares are so small
     *  that a few seconds of one connection's silence is within
     *  normal variance (server throttling, shared bottleneck). */
    const val LOW_SPEED_BPS = 256L * 1024

    /** At or above this aggregate speed the threshold is the
     *  floor: 4 MiB/s. Above it, each extra second of patience
     *  costs megabytes of would-be progress, so only the
     *  anti-thrash floor remains. */
    const val HIGH_SPEED_BPS = 4L * 1024 * 1024

    /**
     * Patience for a task whose aggregate (EMA) speed is
     * [taskSpeedBps]: [MAX_THRESHOLD_MS] at/below
     * [LOW_SPEED_BPS], [MIN_THRESHOLD_MS] at/above
     * [HIGH_SPEED_BPS], linearly interpolated between. Monotonic
     * non-increasing in speed; always within
     * [MIN_THRESHOLD_MS, MAX_THRESHOLD_MS]. Non-positive speeds
     * clamp to the max (see [shouldEvict] for why they never
     * evict anyway).
     */
    fun thresholdMs(taskSpeedBps: Long): Long {
        if (taskSpeedBps <= LOW_SPEED_BPS) return MAX_THRESHOLD_MS
        if (taskSpeedBps >= HIGH_SPEED_BPS) return MIN_THRESHOLD_MS
        val span = HIGH_SPEED_BPS - LOW_SPEED_BPS
        val drop = (taskSpeedBps - LOW_SPEED_BPS) *
            (MAX_THRESHOLD_MS - MIN_THRESHOLD_MS) / span
        return MAX_THRESHOLD_MS - drop
    }

    /**
     * The eviction verdict for one active part.
     *
     * - [activeConnections] <= 1: NEVER evict. The single
     *   connection IS the task's whole speed — dropping it has
     *   nowhere better to go and would only pay a reconnect for
     *   the same server path; a truly dead connection is still
     *   bounded by the 30 s read timeout. (The pre-v4.6
     *   `speed > 0` gate implied this; it is explicit now.)
     * - [taskSpeedBps] <= 0: never evict. If NOTHING is moving,
     *   the cause is systemic (network down, server down) and
     *   disconnecting the whole active set would churn every
     *   connection at once for no gain.
     * - Otherwise evict iff the stall is STRICTLY longer than
     *   [thresholdMs]: a stall exactly equal to the threshold
     *   does NOT evict (same `>` the flat rule used), so the
     *   boundary tick always grants one more second.
     */
    fun shouldEvict(taskSpeedBps: Long, stalledMs: Long, activeConnections: Int): Boolean {
        if (activeConnections <= 1) return false
        if (taskSpeedBps <= 0L) return false
        return stalledMs > thresholdMs(taskSpeedBps)
    }

    /**
     * v9.9 (speed/stability round 4): trickle eviction. The
     * zero-byte rule above never fires on a connection that is
     * alive but pinned to a slow node: lastAdvanceMs refreshes
     * on ANY read, so a part leaking a few KiB/s holds its
     * worker slot (the scaler counts workers, not effective
     * rate) and its chunk indefinitely, until endgame splitting
     * or the tail race can help. Dead connections were bounded
     * at 3-12 s; trickling ones were unbounded.
     *
     * The sampler therefore also keeps a per-part observation
     * window (start time + start position, reset at every
     * attempt start and slid forward at every judgement). When
     * the window is older than the same speed-aware patience,
     * the part's average rate over the window is judged
     * RELATIVE to the fair share — task speed divided by the
     * active connection count. Only a part running below
     * 1/[TRICKLE_DIVISOR] of fair share is evicted (dropped and
     * retried from its current offset, exactly like a stall
     * eviction; mirror rotation rides the existing retry).
     * Relative judgement is what keeps this from churning: a
     * server throttling every connection equally puts each one
     * AT fair share, nobody is below the line, and behaviour is
     * the pre-v9.9 behaviour. Healthy connections differ by
     * 2-3x on the same host; 8x below fair share is a slow
     * node, not variance. A user rate limit needs no special
     * case either — the task speed already reflects it, so the
     * fair share scales down with it.
     *
     * The window length IS [thresholdMs]: no second clock. A
     * fresh or retried connection gets one full window of
     * grace (the attempt-start reset), which covers handshake
     * plus slow start many times over at the 3 s floor. A part
     * that was healthy and then starts trickling can pass one
     * window on its healthy bytes and is caught by the next —
     * bounded at two windows, where before it was unbounded.
     * The zero-byte rule above stays exactly as it was, so a
     * connection that dies outright is still evicted on the
     * old timing, not the window's.
     */
    const val TRICKLE_DIVISOR = 8L

    /**
     * At or below this remainder a trickling part is left
     * alone: 64 KiB, the same boundary as the engine's
     * MIN_SPLIT. Below it the endgame tail race is the tool
     * that helps, and evicting to re-fetch a few KiB pays a
     * handshake for nothing.
     */
    const val TRICKLE_MIN_REMAINING_BYTES = 64L * 1024

    /** Has the observation window run long enough to judge?
     *  Same patience curve as the zero-byte rule, strict `>`
     *  like [shouldEvict]. The sampler slides the window
     *  forward whenever this is true, evicted or not. */
    fun trickleWindowDue(taskSpeedBps: Long, windowAgeMs: Long): Boolean =
        windowAgeMs > thresholdMs(taskSpeedBps)

    /**
     * The trickle verdict for one part whose window is due:
     * evict iff its window-average rate is STRICTLY below
     * fair share / [TRICKLE_DIVISOR] (equality keeps the
     * connection). Guards mirror [shouldEvict] — a lone
     * connection and a task that is not moving at all never
     * evict — plus the small-remainder guard above. A window
     * that is not due yet never evicts, so callers may ask
     * unconditionally.
     *
     * Arithmetic is cross-multiplied to stay in integers:
     * windowBytes/windowAgeMs < taskSpeedBps/(active*divisor)
     * is judged as windowBytes*divisor*active*1000 <
     * taskSpeedBps*windowAgeMs. windowBytes is bounded by a
     * chunk span and the window slides at every judgement, so
     * both sides stay far inside Long range.
     */
    fun shouldEvictTrickle(
        taskSpeedBps: Long,
        activeConnections: Int,
        windowAgeMs: Long,
        windowBytes: Long,
        remainingBytes: Long,
    ): Boolean {
        if (activeConnections <= 1) return false
        if (taskSpeedBps <= 0L) return false
        if (remainingBytes <= TRICKLE_MIN_REMAINING_BYTES) return false
        if (!trickleWindowDue(taskSpeedBps, windowAgeMs)) return false
        val got = windowBytes.coerceAtLeast(0L) *
            TRICKLE_DIVISOR * activeConnections * 1000L
        val fair = taskSpeedBps * windowAgeMs
        return got < fair
    }
}
