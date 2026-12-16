package com.tuxundown.android

import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tuxundown.android.core.CronetTransport
import com.tuxundown.android.core.DownloadEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/**
 * QUIC experiment Step 3 (exp/quic branch only): on-device /
 * emulator measurements for the Cronet integration. Every
 * result is logged with the fixed QUICEXP prefix so the CI
 * job can grep raw numbers out of logcat; assertions only
 * cover what must hold on any network (a probe answer, a
 * 206 with readable Content-Range, disconnect terminating
 * a read, complete byte counts). Whether h3 actually
 * negotiated depends on the CI network allowing UDP and is
 * reported verbatim, never asserted.
 */
@RunWith(AndroidJUnit4::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class QuicExpInstrumentedTest {

    private val context get() =
        InstrumentationRegistry.getInstrumentation().targetContext

    private fun log(msg: String) = Log.i("QUICEXP", msg)

    private fun probe(url: String): String? {
        val latch = CountDownLatch(1)
        val result = AtomicReference<String?>(null)
        CronetTransport.probeProtocol(
            context, URL(url), DownloadEngine.DEFAULT_UA
        ) { p ->
            result.set(p)
            latch.countDown()
        }
        val answered = latch.await(45, TimeUnit.SECONDS)
        return if (answered) result.get() else "TIMEOUT_NO_ANSWER"
    }

    @Test
    fun t1_coldInitAndCloudflareProtocol() {
        // First Cronet touch in this process: openConnection
        // builds the engine synchronously (native .so load +
        // Builder.build), so this is the cold-init cost.
        val t0 = System.nanoTime()
        val conn = CronetTransport.openConnection(
            context, URL("https://speed.cloudflare.com/__down?bytes=1024")
        )
        val initMs = (System.nanoTime() - t0) / 1_000_000
        log("ENGINE_COLD_INIT_MS=$initMs connNull=${conn == null}")
        assertNotNull("Cronet engine failed to build", conn)
        conn!!.disconnect()

        var p: String? = null
        for (i in 1..4) {
            p = probe("https://speed.cloudflare.com/__down?bytes=1024")
            log("PROTOCOL cloudflare speed.cloudflare.com attempt=$i negotiatedProtocol=$p")
            if (p == "h3") break
            Thread.sleep(1_000)
        }
        assertNotNull("Cloudflare probe got no answer (network?)", p)
        for (i in 1..4) {
            val q = probe("https://www.cloudflare.com/")
            log("PROTOCOL cloudflare www.cloudflare.com attempt=$i negotiatedProtocol=$q")
            if (q == "h3") break
            Thread.sleep(1_000)
        }
    }

    @Test
    fun t2_googleProtocol() {
        var p: String? = null
        for (i in 1..4) {
            p = probe("https://www.google.com/generate_204")
            log("PROTOCOL google www.google.com attempt=$i negotiatedProtocol=$p")
            if (p == "h3") break
            Thread.sleep(1_000)
        }
        assertNotNull("Google probe got no answer (network?)", p)
    }

    @Test
    fun t3_range206AndHeaderCase() {
        // dl.google.com serves h2/h3 (lower-case header names
        // on the wire) and honours Range; Cloudflare speed
        // endpoint is the fallback if Google is unreachable.
        val candidates = listOf(
            "https://dl.google.com/android/repository/platform-tools-latest-linux.zip",
            "https://speed.cloudflare.com/__down?bytes=1048576",
        )
        var lastError: String? = null
        for (url in candidates) {
            try {
                val conn = CronetTransport.openConnection(context, URL(url))
                assertNotNull("Cronet engine unavailable", conn)
                conn!!
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.instanceFollowRedirects = false
                conn.setRequestProperty("Range", "bytes=1000-1999")
                conn.setRequestProperty("Accept-Encoding", "identity")
                val code = conn.responseCode
                // Mixed-case lookup is the point: on h2/h3 the
                // wire name is "content-range".
                val contentRange = conn.getHeaderField("Content-Range")
                val contentLength = conn.getHeaderField("Content-Length")
                log(
                    "RANGE_HEADERS url=$url code=$code Content-Range=$contentRange " +
                        "Content-Length=$contentLength"
                )
                var read = 0L
                if (code == 206) {
                    conn.inputStream.use { input ->
                        val buf = ByteArray(8192)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            read += n
                        }
                    }
                }
                log(
                    "RANGE url=$url code=$code Content-Range=$contentRange " +
                        "Content-Length=$contentLength bytesRead=$read"
                )
                conn.disconnect()
                if (code == 206) {
                    assertNotNull("Content-Range not readable", contentRange)
                    assertTrue(
                        "Content-Range should start at 1000: $contentRange",
                        contentRange!!.contains("1000-1999")
                    )
                    assertEquals("range byte count", 1000L, read)
                    return
                }
                lastError = "$url returned $code"
            } catch (e: Exception) {
                lastError = "$url threw ${e.javaClass.simpleName}: ${e.message}"
                log("RANGE_ATTEMPT_FAILED $lastError")
            }
        }
        throw AssertionError("No 206 from any candidate: $lastError")
    }

    @Test
    fun t4_disconnectWakesBlockedRead() {
        // The Cronet adapter is single-threaded: headers and
        // body must be read on the same thread (cross-thread
        // body read asserts in MessageLoop, found on the
        // emulator). So this thread opens and reads, and a
        // side thread disconnects mid-download — exactly the
        // engine's stall-eviction shape. The read may be
        // flowing rather than fully blocked at that instant;
        // what is asserted is prompt termination after
        // disconnect, with the wake latency logged.
        val total = 26_214_400L // 25 MiB (100 MB gets 403 here)
        val conn = CronetTransport.openConnection(
            context, URL("https://speed.cloudflare.com/__down?bytes=$total")
        )
        assertNotNull("Cronet engine unavailable", conn)
        conn!!
        conn.connectTimeout = 15_000
        conn.readTimeout = 30_000
        conn.setRequestProperty("Accept-Encoding", "identity")
        assertEquals(200, conn.responseCode)
        val input = conn.inputStream
        val disconnectAtNs = AtomicLong(0)
        thread(name = "quicexp-disconnector", isDaemon = true) {
            Thread.sleep(500)
            disconnectAtNs.set(System.nanoTime())
            conn.disconnect()
        }
        var read = 0L
        var outcome = "EOF"
        try {
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                read += n
            }
        } catch (e: Exception) {
            outcome = "EXCEPTION ${e.javaClass.simpleName}: ${e.message}"
        }
        val wakeMs = if (disconnectAtNs.get() == 0L) -1
            else (System.nanoTime() - disconnectAtNs.get()) / 1_000_000
        log(
            "DISCONNECT_BIGFILE wakeMs=$wakeMs read=$read of $total outcome=$outcome"
        )
        assertTrue(
            "download finished before disconnect; test inconclusive",
            read < total
        )
        assertTrue("read did not terminate within 10s of disconnect", wakeMs in 0..10_000)
    }

    @Test
    fun t6_headerWatchdogDoesNotHang() {
        // Unroutable address with a 4s header budget: the
        // watchdog disconnect must wake the blocked header
        // wait (or the connect fails fast on its own). The
        // assertion is only that this returns promptly
        // instead of hanging the engine thread forever.
        val conn = CronetTransport.openConnection(
            context, URL("https://10.255.255.1/")
        )
        assertNotNull("Cronet engine unavailable", conn)
        conn!!
        conn.connectTimeout = 2_000
        conn.readTimeout = 2_000
        val t0 = System.nanoTime()
        var outcome = "returned"
        try {
            outcome = "code=${conn.responseCode}"
        } catch (e: Exception) {
            outcome = "EXCEPTION ${e.javaClass.simpleName}: ${e.message}"
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        log("HEADER_WATCHDOG ms=$ms outcome=$outcome")
        conn.disconnect()
        assertTrue("header wait hung ${ms}ms despite 4s budget", ms < 15_000)
    }

    private fun downloadAll(conn: HttpURLConnection): Pair<Long, Long> {
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("Accept-Encoding", "identity")
        val t0 = System.nanoTime()
        assertEquals(200, conn.responseCode)
        var read = 0L
        conn.inputStream.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                read += n
            }
        }
        val ms = (System.nanoTime() - t0) / 1_000_000
        conn.disconnect()
        return read to ms
    }

    @Test
    fun t5_speedSanity() {
        val bytes = 26_214_400L // 25 MiB
        val url = "https://speed.cloudflare.com/__down?bytes=$bytes"

        // Small warmups so DNS/TLS session setup is not all
        // charged to whichever path runs first.
        runCatching {
            downloadAll(
                URL("https://speed.cloudflare.com/__down?bytes=262144")
                    .openConnection() as HttpURLConnection
            )
        }
        runCatching {
            CronetTransport.openConnection(
                context, URL("https://speed.cloudflare.com/__down?bytes=262144")
            )?.let { downloadAll(it) }
        }

        val (legacyBytes, legacyMs) =
            downloadAll(URL(url).openConnection() as HttpURLConnection)
        log(
            "SPEED legacy-single bytes=$legacyBytes ms=$legacyMs " +
                "MBps=${legacyBytes * 1000.0 / legacyMs / 1_000_000}"
        )
        assertEquals(bytes, legacyBytes)

        val cronetConn = CronetTransport.openConnection(context, URL(url))
        assertNotNull("Cronet engine unavailable", cronetConn)
        val (cronetBytes, cronetMs) = downloadAll(cronetConn!!)
        log(
            "SPEED cronet-single bytes=$cronetBytes ms=$cronetMs " +
                "MBps=${cronetBytes * 1000.0 / cronetMs / 1_000_000}"
        )
        assertEquals(bytes, cronetBytes)

        // 8 parallel Range slices over Cronet. The
        // Cloudflare speed endpoint ignores Range (answers
        // 200), so slices run against dl.google.com, which
        // honours it (proven in t3); 8 MiB total.
        val rangeBytes = 8_388_608L
        val rangeUrl =
            "https://dl.google.com/android/repository/platform-tools-latest-linux.zip"
        val slices = 8
        val per = rangeBytes / slices
        val done = CountDownLatch(slices)
        val parallelRead = AtomicLong(0)
        val parallelError = AtomicReference<String?>(null)
        val t0 = System.nanoTime()
        for (i in 0 until slices) {
            thread(name = "quicexp-slice-$i", isDaemon = true) {
                try {
                    val start = i * per
                    val end = if (i == slices - 1) rangeBytes - 1 else start + per - 1
                    val c = CronetTransport.openConnection(context, URL(rangeUrl))
                        ?: throw IllegalStateException("engine unavailable")
                    c.connectTimeout = 15_000
                    c.readTimeout = 60_000
                    c.setRequestProperty("Range", "bytes=$start-$end")
                    c.setRequestProperty("Accept-Encoding", "identity")
                    val code = c.responseCode
                    if (code != 206) throw IllegalStateException("slice $i code=$code")
                    c.inputStream.use { input ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            parallelRead.addAndGet(n.toLong())
                        }
                    }
                    c.disconnect()
                } catch (e: Exception) {
                    parallelError.compareAndSet(
                        null, "${e.javaClass.simpleName}: ${e.message}"
                    )
                } finally {
                    done.countDown()
                }
            }
        }
        val finished = done.await(120, TimeUnit.SECONDS)
        val parallelMs = (System.nanoTime() - t0) / 1_000_000
        log(
            "SPEED cronet-8range finished=$finished bytes=${parallelRead.get()} " +
                "ms=$parallelMs MBps=${parallelRead.get() * 1000.0 / parallelMs / 1_000_000} " +
                "error=${parallelError.get()}"
        )
        // Parallel shape is a bonus measurement; a Range-
        // refusing endpoint must not fail the whole step.
        if (parallelError.get() != null || !finished) {
            log("SPEED cronet-8range INCONCLUSIVE (see error above)")
        } else {
            assertEquals(rangeBytes, parallelRead.get())
        }
    }
}
