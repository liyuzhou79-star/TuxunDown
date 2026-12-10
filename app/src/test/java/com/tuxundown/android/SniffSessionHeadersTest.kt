package com.tuxundown.android

import com.tuxundown.android.sniff.Sniffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v8.9.0 Step B (audit round 73, item 1): the FAB "sniff current
 * page" path re-fetches the page the user is standing on in the
 * built-in browser. The task-creation arms in SniffActivity all
 * capture the session (Cookie / Referer / browser UA) — but the
 * re-fetch itself ([Sniffer.fetch]) only ever sent the default
 * UA, so a login-walled page came back as its login wall and
 * the FAB reported "no resources", as if the user had never
 * logged in. The fetch now carries the same session headers,
 * decided by [Sniffer.headersForHop] — pure, pinned here.
 *
 * NOTE: these tests stay off the network on purpose. A live
 * local-HTTP-server variant was tried first and proved the
 * gap a different way: this sandbox intercepts the test JVM's
 * loopback TCP, so the fetch saw a block page instead of the
 * server (code -1, Content-Type "unknown/unknown") — the
 * server itself answered curl correctly. The header decision
 * is the security-critical half (a Cookie must never ride a
 * cross-host hop); the thin application of it inside fetch()
 * is one loop over this map, covered by CI compile + the
 * real-device check in CHECKPOINT.
 */
class SniffSessionHeadersTest {

    private val sniffer = Sniffer()
    private val page = "https://login.example.com/files/page.html"
    private val sameHost = "https://login.example.com/dl/app.apk"
    private val crossHost = "https://cdn.example.net/dl/app.apk"
    private val session = mapOf(
        "Cookie" to "session=abc",
        "Referer" to page,
        "User-Agent" to "BROWSER-UA/1.0",
    )

    @Test
    fun sessionCookieIsSentOnASameHostHop() {
        val headers = sniffer.headersForHop(session, page, sameHost, "DEFAULT-UA")
        assertEquals("session=abc", headers["Cookie"])
    }

    @Test
    fun sessionCookieIsWithheldOnACrossHostHop() {
        val headers = sniffer.headersForHop(session, page, crossHost, "DEFAULT-UA")
        assertFalse(headers.containsKey("Cookie"))
    }

    @Test
    fun browserUserAgentOverridesTheDefault() {
        val headers = sniffer.headersForHop(session, page, sameHost, "DEFAULT-UA")
        assertEquals("BROWSER-UA/1.0", headers["User-Agent"])
    }

    @Test
    fun defaultUserAgentIsUsedWhenNoBrowserUaWasCaptured() {
        val headers = sniffer.headersForHop(
            mapOf("Cookie" to "session=abc"), page, sameHost, "DEFAULT-UA",
        )
        assertEquals("DEFAULT-UA", headers["User-Agent"])
    }

    @Test
    fun refererRidesAlongUnchanged() {
        val headers = sniffer.headersForHop(session, page, sameHost, "DEFAULT-UA")
        assertEquals(page, headers["Referer"])
    }

    @Test
    fun authorizationIsScopedExactlyLikeTheCookie() {
        val withAuth = session + ("Authorization" to "Bearer tok")
        assertEquals(
            "Bearer tok",
            sniffer.headersForHop(withAuth, page, sameHost, "DEFAULT-UA")["Authorization"],
        )
        assertNull(
            sniffer.headersForHop(withAuth, page, crossHost, "DEFAULT-UA")["Authorization"],
        )
    }

    @Test
    fun blankCookieSendsNothing() {
        val headers = sniffer.headersForHop(
            mapOf("Cookie" to "  ", "Referer" to page), page, sameHost, "DEFAULT-UA",
        )
        assertFalse(headers.containsKey("Cookie"))
        assertEquals(page, headers["Referer"])
    }

    @Test
    fun noSessionHeadersStillSendsThePageFetchPair() {
        val headers = sniffer.headersForHop(emptyMap(), page, sameHost, "DEFAULT-UA")
        assertEquals("DEFAULT-UA", headers["User-Agent"])
        assertEquals("text/html,application/xhtml+xml,*/*", headers["Accept"])
        assertEquals("gzip", headers["Accept-Encoding"])
        assertFalse(headers.containsKey("Cookie"))
    }
}
