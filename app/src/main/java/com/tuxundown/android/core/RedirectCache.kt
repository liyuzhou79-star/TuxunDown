package com.tuxundown.android.core

/**
 * v9.8.0 (stability/speed round 3): remember where a source's
 * redirect chain lands, so every chunk stops re-walking it.
 *
 * The segmented engine opens one request per chunk
 * (DownloadEngine.downloadRange) and every open starts from the
 * source address and follows redirects hop by hop. A 1 GB file
 * is ~1120 chunks, so a link with a single redirect hop — the
 * ordinary shape of GitHub release assets, SourceForge and most
 * signed CDN distribution — pays ~1120 extra request/response
 * round trips, serially, on each worker's critical path. v9.7.0
 * returned the hop's socket to the keep-alive pool, but the
 * round trip itself (RTT plus the redirector's own work) stayed,
 * and the redirector — a different host that may rate-limit on
 * its own — gets knocked once per chunk instead of once per run.
 *
 * This cache holds, per source address (primary and each mirror
 * separately), the final address a chain landed on. It lives
 * inside one engine instance, i.e. one run: nothing is persisted,
 * nothing crosses tasks, and a pause/resume starts with an empty
 * cache exactly as today. Only a landing that proves the final
 * address serves ranges is stored — at least one hop followed
 * and a 206 answer (every caller that opts in sends a Range
 * request; a 200 means Range was ignored or a portal answered,
 * and neither may be pinned). Header scoping is untouched:
 * Cookie/Authorization are judged per hop against the URL being
 * asked (SessionScope), and asking the final address directly
 * judges them exactly as the chain's last hop did.
 *
 * Two bounds keep a stale pin from ever becoming the failure:
 * - [TTL_MS]: an entry older than five minutes is not used; the
 *   next request re-walks the chain and re-stores. Signed URLs
 *   expire and CDN nodes rotate — both stay bounded, and the
 *   re-walk cost is one round trip per source per TTL window.
 * - Failure invalidation with a burn guard: a request that
 *   started from the cache and lands on an HTTP error (>= 400)
 *   or dies on connect drops the entry at once, so the chunk
 *   retry re-walks the original chain and picks up a fresh
 *   signature inside its existing retry budget. But if the entry
 *   had barely been used successfully (< [MIN_SUCCESSES_TO_TRUST]
 *   times), the final address is evidently single-use or
 *   seconds-lived: caching is then disabled for that source for
 *   the rest of the run and every chunk walks the chain as
 *   before, instead of looping fail-retry-refail. An entry that
 *   served many chunks before expiring is the normal signed-URL
 *   shape — dropping it and re-caching after the re-walk is the
 *   whole recovery.
 *
 * Concurrency: up to 128 workers share one cache. All state
 * moves under one lock; a wave of workers failing on the same
 * expired entry drops it once — later failure reports find no
 * entry and are no-ops, so a normal expiry can never be
 * misread as a burn and disable the source. The clock is passed
 * in by the caller, which keeps every verdict unit-testable.
 */
class RedirectCache {

    private class Entry(
        val finalUrl: String,
        val storedAtMs: Long,
        var successes: Int,
    )

    private val lock = Object()
    private val entries = HashMap<String, Entry>()
    private val disabled = HashSet<String>()

    /**
     * The address a request for [source] should start from: the
     * cached final address while it is fresh, or null to walk
     * the chain from [source] itself (no entry, expired entry,
     * or caching disabled for this source after a burn).
     */
    fun cachedFinal(source: String, nowMs: Long): String? =
        synchronized(lock) {
            if (source in disabled) return null
            val e = entries[source] ?: return null
            if (nowMs - e.storedAtMs >= TTL_MS) {
                entries.remove(source)
                return null
            }
            e.finalUrl
        }

    /**
     * Record where a chain for [source] landed. Stored only when
     * the walk actually redirected ([hops] >= 1), the final
     * answer was 206 ([code]), and the final address differs
     * from the source; anything else leaves the cache untouched.
     * The landing itself is the entry's first proven use.
     */
    fun recordLanding(
        source: String,
        finalUrl: String,
        hops: Int,
        code: Int,
        nowMs: Long,
    ) {
        if (hops < 1 || code != 206 || finalUrl == source) return
        synchronized(lock) {
            if (source in disabled) return
            entries[source] = Entry(finalUrl, nowMs, successes = 1)
        }
    }

    /** One more chunk served straight from the cached address. */
    fun recordSuccess(source: String) {
        synchronized(lock) {
            entries[source]?.let { it.successes++ }
        }
    }

    /**
     * A request that started from the cached address failed
     * (HTTP error or connect failure): drop the entry so the
     * retry re-walks the chain. If the entry had not yet proven
     * itself, disable caching for [source] for the rest of the
     * run (single-use final address — see the class doc). A
     * report against an already-dropped entry is a no-op.
     */
    fun recordFailure(source: String) {
        synchronized(lock) {
            val e = entries.remove(source) ?: return
            if (e.successes < MIN_SUCCESSES_TO_TRUST) {
                disabled.add(source)
            }
        }
    }

    companion object {
        /** How long a landed final address may be reused before
         *  the chain is re-walked once (see the class doc). */
        const val TTL_MS = 5L * 60 * 1000

        /** Successful cached uses an entry needs before a later
         *  failure counts as ordinary expiry rather than a
         *  single-use address that must never be cached again
         *  this run. The seeding landing counts as the first. */
        const val MIN_SUCCESSES_TO_TRUST = 8
    }
}
