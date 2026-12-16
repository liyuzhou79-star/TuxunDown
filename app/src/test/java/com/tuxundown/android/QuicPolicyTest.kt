package com.tuxundown.android

import com.tuxundown.android.core.QuicHostBreaker
import com.tuxundown.android.core.QuicPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QUIC experiment Step 2: the per-attempt routing verdict,
 * the per-host circuit breaker, and the diagnostic wording.
 * The load-bearing rules: the built-in proxy forces the
 * legacy path (never leak past it), a system VPN/TUN is not
 * an input at all (QUIC still runs inside the tunnel), the
 * dual-channel bound half stays legacy while the default
 * half may use Cronet, and plain http never uses Cronet.
 */
class QuicPolicyTest {

    private fun decide(
        switchOn: Boolean = true,
        scheme: String? = "https",
        proxyActive: Boolean = false,
        dualBoundRequest: Boolean = false,
        circuitOpen: Boolean = false,
        transportAvailable: Boolean = true,
    ) = QuicPolicy.decide(
        switchOn, scheme, proxyActive, dualBoundRequest,
        circuitOpen, transportAvailable,
    )

    @Test
    fun switchDefaultsOn() {
        assertTrue(QuicPolicy.DEFAULT_ENABLED)
    }

    @Test
    fun httpsWithSwitchOnUsesCronet() {
        assertEquals(QuicPolicy.Route.CRONET, decide())
        assertEquals(QuicPolicy.Route.CRONET, decide(scheme = "HTTPS"))
    }

    @Test
    fun switchOffAlwaysLegacy() {
        assertEquals(
            QuicPolicy.Route.LEGACY_SWITCH_OFF,
            decide(switchOn = false),
        )
    }

    @Test
    fun builtInProxyForcesLegacy() {
        // The leak rule: Cronet cannot ride the built-in
        // proxy, so an active proxy keeps the whole task on
        // the legacy path even for https with the switch on.
        assertEquals(
            QuicPolicy.Route.LEGACY_PROXY,
            decide(proxyActive = true),
        )
        assertEquals(
            "内置代理开启，本任务走旧路径",
            QuicPolicy.routeDiagnostic(QuicPolicy.Route.LEGACY_PROXY),
        )
    }

    @Test
    fun dualBoundHalfLegacyDefaultHalfCronet() {
        assertEquals(
            QuicPolicy.Route.LEGACY_DUAL_BOUND,
            decide(dualBoundRequest = true),
        )
        // Same task, default-network half: still Cronet.
        assertEquals(
            QuicPolicy.Route.CRONET,
            decide(dualBoundRequest = false),
        )
    }

    @Test
    fun plainHttpNeverUsesCronet() {
        assertEquals(
            QuicPolicy.Route.LEGACY_NOT_HTTPS,
            decide(scheme = "http"),
        )
        assertEquals(
            QuicPolicy.Route.LEGACY_NOT_HTTPS,
            decide(scheme = null),
        )
        assertEquals(
            QuicPolicy.Route.LEGACY_NOT_HTTPS,
            decide(scheme = "ftp"),
        )
    }

    @Test
    fun circuitOpenAndNoTransportAreLegacy() {
        assertEquals(
            QuicPolicy.Route.LEGACY_CIRCUIT_OPEN,
            decide(circuitOpen = true),
        )
        assertEquals(
            QuicPolicy.Route.LEGACY_NO_TRANSPORT,
            decide(transportAvailable = false),
        )
    }

    @Test
    fun breakerTripsAfterThreeConsecutiveFailures() {
        val b = QuicHostBreaker()
        assertFalse(b.isOpen("cdn.example.com"))
        assertFalse(b.recordFailure("cdn.example.com"))
        assertFalse(b.recordFailure("cdn.example.com"))
        assertFalse(b.isOpen("cdn.example.com"))
        assertTrue(b.recordFailure("cdn.example.com"))
        assertTrue(b.isOpen("cdn.example.com"))
        // Further failures do not re-trip.
        assertFalse(b.recordFailure("cdn.example.com"))
    }

    @Test
    fun breakerSuccessResetsStreakAndHostsAreIsolated() {
        val b = QuicHostBreaker()
        b.recordFailure("a.example.com")
        b.recordFailure("a.example.com")
        b.recordSuccess("a.example.com")
        assertEquals(0, b.failureCount("a.example.com"))
        assertFalse(b.recordFailure("a.example.com"))
        assertFalse(b.isOpen("a.example.com"))
        // Another host's failures never touch this one, and
        // host matching is case-insensitive.
        repeat(3) { b.recordFailure("B.example.com") }
        assertTrue(b.isOpen("b.example.com"))
        assertFalse(b.isOpen("a.example.com"))
    }

    @Test
    fun protocolLabelsNeverOverclaim() {
        assertEquals("h3（QUIC）", QuicPolicy.protocolLabel("h3"))
        assertEquals("h2", QuicPolicy.protocolLabel("h2"))
        assertEquals("http/1.1", QuicPolicy.protocolLabel("http/1.1"))
        assertEquals("未测到", QuicPolicy.protocolLabel(null))
        assertEquals("未测到", QuicPolicy.protocolLabel(""))
        assertEquals("未测到", QuicPolicy.protocolLabel("unknown"))
        assertEquals("协议：h3（QUIC）", QuicPolicy.protocolDiagnostic("h3"))
        assertEquals("协议：未测到", QuicPolicy.protocolDiagnostic(null))
    }

    @Test
    fun headerLookupIsCaseInsensitiveLastWins() {
        // HTTP/2 / HTTP/3 wire casing: the engine asks for
        // "Content-Range", the map holds "content-range".
        val headers = mapOf(
            "content-range" to listOf("bytes 0-0/1234"),
            "Location" to listOf("https://a.example.com/", "https://b.example.com/"),
            "etag" to listOf("\"abc\""),
        )
        assertEquals(
            "bytes 0-0/1234",
            QuicPolicy.headerValue(headers, "Content-Range"),
        )
        assertEquals(
            "https://b.example.com/",
            QuicPolicy.headerValue(headers, "location"),
        )
        assertEquals("\"abc\"", QuicPolicy.headerValue(headers, "ETag"))
        assertNull(QuicPolicy.headerValue(headers, "X-Missing"))
    }
}
