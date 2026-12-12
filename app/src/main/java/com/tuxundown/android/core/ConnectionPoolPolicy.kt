package com.tuxundown.android.core

/**
 * v9.7.0 (stability/speed round 2): connection churn.
 *
 * Every HTTP path in the engine rides HttpURLConnection and its
 * platform keep-alive pool — a response body read to its exact
 * end returns the socket to the pool, and the next request to
 * that host reuses it instead of paying a fresh TCP+TLS
 * handshake plus TCP slow start. The catch is the pool's idle
 * size: Android's implementation keeps only 5 idle connections
 * per host by default (the `http.maxConnections` system
 * property), while this app legitimately runs up to
 * [DownloadEngine.MAX_THREADS] (128) connections at once.
 *
 * Chunk sizes are uniform and workers start in a batch, so a
 * wave of chunks often finishes at nearly the same moment —
 * every finisher hands its socket back, the pool keeps five,
 * and the platform closes the rest. The workers that then claim
 * their next chunk immediately re-pay the handshake the pool
 * was supposed to save. The same five-warm limit applies when
 * the scaler shrinks and regrows, when a paused task resumes a
 * few minutes later, and to HLS's 16 segment fetches landing
 * together.
 *
 * The fix is one system property, set once per process before
 * any HTTP request (the platform pool sizes itself from the
 * property on first use and does not re-read it afterwards —
 * hence TuxunDownApp.onCreate, the earliest entry point this
 * app controls). The target equals the connection ceiling the
 * app already enforces, so the pool can hold every connection
 * a run actually opened and not one more: this changes how
 * long IDLE sockets are kept, never how many are open at once,
 * so the opening ladder, the scaler and FULL_WIDTH_OPEN=false
 * are untouched and no new load reaches any server. How long
 * an idle socket actually survives stays the platform's and
 * the server's call (servers routinely close idle connections
 * sooner); a socket that died in the pool is replaced by the
 * platform exactly as today.
 *
 * Pure verdicts — unit-tested. [apply] is the one impure line.
 */
object ConnectionPoolPolicy {

    /** Idle connections kept per host: the engine's own ceiling. */
    const val IDLE_PER_HOST = DownloadEngine.MAX_THREADS

    /** The platform property that sizes the idle pool. */
    const val PROPERTY = "http.maxConnections"

    /**
     * The value to write into [PROPERTY], or null to leave the
     * current setting alone. A current value already at or above
     * [IDLE_PER_HOST] is never lowered (whoever set it meant it);
     * a missing, unparsable or smaller value is raised.
     */
    fun valueToSet(current: String?): String? {
        val parsed = current?.trim()?.toIntOrNull()
        return if (parsed != null && parsed >= IDLE_PER_HOST) {
            null
        } else {
            IDLE_PER_HOST.toString()
        }
    }

    /** Raise the idle pool for this process. Call before any HTTP. */
    fun apply() {
        valueToSet(System.getProperty(PROPERTY))?.let {
            runCatching { System.setProperty(PROPERTY, it) }
        }
    }

    /** Largest redirect body worth draining for socket reuse. */
    const val REDIRECT_DRAIN_CAP_BYTES = 4096L

    /**
     * May a redirect hop's body be drained so its socket returns
     * to the pool? Every chunk request re-walks the redirect
     * chain from the task URL, and the intermediate hops used to
     * be disconnect()ed unread — a socket with unread body bytes
     * cannot be reused, so the first hop (short link / origin
     * bouncing to a CDN) paid a fresh handshake per chunk even
     * when the final CDN connection reused perfectly.
     *
     * Draining is only worth it when the declared length proves
     * the body is tiny: an unknown length (chunked, -1) or a
     * large one keeps the old disconnect, so reuse never waits
     * on a slow-trickling redirect body.
     */
    fun shouldDrainRedirect(contentLength: Long): Boolean =
        contentLength in 0..REDIRECT_DRAIN_CAP_BYTES
}
