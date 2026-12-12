package com.tuxundown.android

import com.tuxundown.android.core.ConnectionPoolPolicy
import com.tuxundown.android.core.DownloadEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9.7.0: connection churn — the idle keep-alive pool is raised
 * to the engine's connection ceiling (the platform default of 5
 * idle per host closed the rest of a finishing wave), and tiny
 * redirect hops are drained back into the pool instead of
 * disconnect()ed unread on every chunk.
 */
class ConnectionPoolPolicyTest {

    @Test
    fun idlePoolMatchesTheEngineCeiling() {
        assertEquals(DownloadEngine.MAX_THREADS, ConnectionPoolPolicy.IDLE_PER_HOST)
    }

    @Test
    fun missingOrSmallPoolIsRaised() {
        assertEquals("128", ConnectionPoolPolicy.valueToSet(null))
        assertEquals("128", ConnectionPoolPolicy.valueToSet(""))
        assertEquals("128", ConnectionPoolPolicy.valueToSet("5"))
        assertEquals("128", ConnectionPoolPolicy.valueToSet("127"))
        assertEquals("128", ConnectionPoolPolicy.valueToSet("not-a-number"))
        assertEquals("128", ConnectionPoolPolicy.valueToSet("-1"))
    }

    @Test
    fun largerExistingPoolIsNeverLowered() {
        assertNull(ConnectionPoolPolicy.valueToSet("128"))
        assertNull(ConnectionPoolPolicy.valueToSet("256"))
        assertNull(ConnectionPoolPolicy.valueToSet(" 512 "))
    }

    @Test
    fun tinyDeclaredRedirectBodyIsDrained() {
        assertTrue(ConnectionPoolPolicy.shouldDrainRedirect(0))
        assertTrue(ConnectionPoolPolicy.shouldDrainRedirect(1))
        assertTrue(
            ConnectionPoolPolicy.shouldDrainRedirect(
                ConnectionPoolPolicy.REDIRECT_DRAIN_CAP_BYTES
            )
        )
    }

    @Test
    fun unknownOrLargeRedirectBodyIsNotDrained() {
        // Chunked / undeclared length: never wait on a trickle.
        assertFalse(ConnectionPoolPolicy.shouldDrainRedirect(-1))
        assertFalse(
            ConnectionPoolPolicy.shouldDrainRedirect(
                ConnectionPoolPolicy.REDIRECT_DRAIN_CAP_BYTES + 1
            )
        )
        assertFalse(ConnectionPoolPolicy.shouldDrainRedirect(1024L * 1024))
    }
}
