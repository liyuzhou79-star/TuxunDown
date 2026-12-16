package com.tuxundown.android.core

/**
 * QUIC experiment (exp/quic branch): the pure routing verdict
 * for ONE connection attempt inside
 * [DownloadEngine.openFollowingRedirects] — the engine's single
 * opening throat. Cronet is an optimisation layer only: every
 * verdict except [Route.CRONET] means "open exactly the way
 * 9.11.0 opened", and a Cronet attempt that fails before a
 * response code is retried once on the legacy path (see the
 * engine), so a task can never fail BECAUSE of QUIC.
 *
 * The proxy rule is deliberately narrow: only the app's OWN
 * built-in proxy ([proxyActive]) forces the legacy path,
 * because a Cronet connection cannot ride that proxy and a
 * direct QUIC connection would leak the real egress past it.
 * A system VPN/TUN (the user's TuxunDL tunnel) is NOT an input
 * here at all — UDP already travels inside that tunnel, so
 * QUIC is still attempted; nothing in this file may ever grow
 * a TRANSPORT_VPN-style check that would disable QUIC in the
 * user's real setup.
 */
object QuicPolicy {

    /** The settings switch defaults ON (user decision for the
     *  experiment); DownloadCenter reads its pref with this as
     *  the fallback, so an old settings file without the key
     *  also means on. */
    const val DEFAULT_ENABLED = true

    /** Consecutive connection-level Cronet failures for one
     *  host that open its circuit breaker for the session. */
    const val CIRCUIT_FAILURE_THRESHOLD = 3

    enum class Route {
        /** Open through Cronet (QUIC attempted, h2/h1.1 negotiated down by Cronet itself). */
        CRONET,

        /** Switch off in settings. */
        LEGACY_SWITCH_OFF,

        /** Built-in proxy active: whole task stays legacy, never leak past the proxy. */
        LEGACY_PROXY,

        /** This attempt rides the dual-channel bound network, which Cronet cannot bind to. */
        LEGACY_DUAL_BOUND,

        /** Plain http: QUIC only exists over https, so no benefit and no behaviour change. */
        LEGACY_NOT_HTTPS,

        /** This host's Cronet circuit breaker is open for the session. */
        LEGACY_CIRCUIT_OPEN,

        /** No Cronet opener was supplied (engine built without the transport). */
        LEGACY_NO_TRANSPORT,
    }

    /**
     * The verdict for one attempt. [scheme] is the hop URL's
     * scheme (redirect hops are judged per hop, so an
     * https -> http hop drops to legacy for that hop and an
     * http -> https hop may pick Cronet up). [dualBoundRequest]
     * is true only for the bound-network half of a dual-channel
     * task; the default-network half may still use Cronet.
     */
    fun decide(
        switchOn: Boolean,
        scheme: String?,
        proxyActive: Boolean,
        dualBoundRequest: Boolean,
        circuitOpen: Boolean,
        transportAvailable: Boolean,
    ): Route = when {
        !switchOn -> Route.LEGACY_SWITCH_OFF
        proxyActive -> Route.LEGACY_PROXY
        dualBoundRequest -> Route.LEGACY_DUAL_BOUND
        !scheme.equals("https", ignoreCase = true) -> Route.LEGACY_NOT_HTTPS
        circuitOpen -> Route.LEGACY_CIRCUIT_OPEN
        !transportAvailable -> Route.LEGACY_NO_TRANSPORT
        else -> Route.CRONET
    }

    /**
     * The one diagnostic line shown for a task before (or
     * instead of) a measured protocol. Wording keeps the two
     * proxy worlds apart: the built-in proxy is named as the
     * reason for the legacy path, while a system VPN is never
     * mentioned as a fallback reason because it is not one.
     * Returns null when the route is Cronet and only the probe
     * can say which protocol actually ran.
     */
    fun routeDiagnostic(route: Route): String? = when (route) {
        Route.CRONET -> null
        Route.LEGACY_SWITCH_OFF -> "QUIC 开关关着，本任务走普通连接"
        Route.LEGACY_PROXY -> "内置代理开启，本任务走旧路径"
        Route.LEGACY_DUAL_BOUND -> "双通道绑网的那一半走普通连接，默认网络那一半可用 QUIC"
        Route.LEGACY_NOT_HTTPS -> "http 链接走普通连接（QUIC 只对 https 有用）"
        Route.LEGACY_CIRCUIT_OPEN ->
            "这个站点用 QUIC 连续连不上，本次打开 App 期间改走普通连接"
        Route.LEGACY_NO_TRANSPORT -> "QUIC 引擎没起来，本任务走普通连接"
    }

    /**
     * Human label for a negotiated protocol string as Cronet
     * reports it ("h3", "h2", "http/1.1", older "quic/…"
     * spellings, or empty when unknown). Never upgrades an
     * unknown value into a QUIC claim.
     */
    fun protocolLabel(negotiated: String?): String {
        val p = negotiated?.trim()?.lowercase().orEmpty()
        return when {
            p == "h3" || p.startsWith("h3-") || p.contains("quic") -> "h3（QUIC）"
            p == "h2" || p.startsWith("h2-") || p.contains("spdy") -> "h2"
            p == "http/1.1" || p == "http/1.0" -> p
            p.isEmpty() || p == "unknown" -> "未测到"
            else -> p
        }
    }

    /** The diagnostic line once the probe has answered (or not). */
    fun protocolDiagnostic(negotiated: String?): String =
        "协议：${protocolLabel(negotiated)}"

    /**
     * Case-insensitive response-header lookup over a header
     * map, last value wins (the HttpURLConnection contract).
     * Cronet's own getHeaderField does an exact-case map
     * lookup, but HTTP/2 and HTTP/3 carry header names in
     * lower case on the wire, so "Content-Range" can miss a
     * "content-range" entry; the transport wrapper routes
     * every lookup through here instead.
     */
    fun headerValue(headers: Map<String, List<String>>, name: String): String? {
        headers[name]?.lastOrNull()?.let { return it }
        for ((k, v) in headers) {
            if (k.equals(name, ignoreCase = true)) return v.lastOrNull()
        }
        return null
    }
}

/**
 * Per-host circuit breaker for the Cronet path, session-scoped
 * (one shared instance lives in the transport; the engine only
 * consults it). [QuicPolicy.CIRCUIT_FAILURE_THRESHOLD]
 * CONSECUTIVE connection-level failures (thrown before a
 * response code was read) open the breaker for that host: the
 * rest of the session opens that host the legacy way and the
 * diagnostic line says so. Any response code at all — even a
 * 404 — proves the connection path works and resets the count.
 * Thread-safe: chunk workers report from many threads.
 */
class QuicHostBreaker(
    private val threshold: Int = QuicPolicy.CIRCUIT_FAILURE_THRESHOLD,
) {
    private val consecutiveFailures = mutableMapOf<String, Int>()
    private val openHosts = mutableSetOf<String>()

    @Synchronized
    fun isOpen(host: String): Boolean = host.lowercase() in openHosts

    /** Record a connection-level failure; true when this
     *  failure is the one that opened the breaker. */
    @Synchronized
    fun recordFailure(host: String): Boolean {
        val key = host.lowercase()
        if (key in openHosts) return false
        val n = (consecutiveFailures[key] ?: 0) + 1
        consecutiveFailures[key] = n
        if (n >= threshold) {
            openHosts += key
            return true
        }
        return false
    }

    /** A response code was read: the path works, forget the streak. */
    @Synchronized
    fun recordSuccess(host: String) {
        consecutiveFailures.remove(host.lowercase())
    }

    @Synchronized
    fun failureCount(host: String): Int =
        consecutiveFailures[host.lowercase()] ?: 0
}
