package com.tuxundown.android.core

import android.content.Context
import org.chromium.net.CronetEngine
import org.chromium.net.CronetException
import org.chromium.net.UrlRequest
import org.chromium.net.UrlResponseInfo
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.ThreadFactory
import java.util.concurrent.atomic.AtomicBoolean

/**
 * QUIC experiment (exp/quic branch): the process-wide Cronet
 * engine and everything that touches it. The engine is built
 * LAZILY on the first https connection that [QuicPolicy]
 * routes here — with the settings switch off this object is
 * never asked for a connection, the native library is never
 * loaded, and the app behaves exactly like 9.11.0. A build
 * failure (native library missing/broken on this device) is
 * remembered for the process and every later attempt quietly
 * returns null, which the download engine reads as "open the
 * legacy way" — never as a task failure.
 *
 * Cache posture: storage lives in a cacheDir sub-directory
 * and the cache mode is DISK_NO_HTTP — QUIC server
 * information (alt-svc / server config, so later connections
 * can try h3 immediately) persists, but HTTP responses are
 * never cached, so a range response can never be served
 * stale. Brotli is disabled and every request still pins
 * Accept-Encoding: identity in the engine, so response bytes
 * are the file bytes at the requested offsets.
 */
object CronetTransport {

    /** Session-scoped per-host breaker, shared by every run. */
    val breaker = QuicHostBreaker()

    @Volatile private var engine: CronetEngine? = null
    @Volatile private var buildFailed = false

    private fun daemonFactory(name: String) = ThreadFactory { r ->
        Thread(r, name).apply { isDaemon = true }
    }

    /** Runs [CronetConnection]'s header-wait watchdog
     *  (sleep, then disconnect); threads are transient. */
    private val openExecutor =
        Executors.newCachedThreadPool(daemonFactory("tuxundown-cronet-open"))

    /** UrlRequest callbacks for the protocol probe. */
    private val probeExecutor =
        Executors.newSingleThreadExecutor(daemonFactory("tuxundown-cronet-probe"))

    private fun engineOrNull(context: Context): CronetEngine? {
        engine?.let { return it }
        if (buildFailed) return null
        synchronized(this) {
            engine?.let { return it }
            if (buildFailed) return null
            val built = runCatching {
                val dir = File(context.cacheDir, "cronet")
                if (!dir.isDirectory) dir.mkdirs()
                CronetEngine.Builder(context.applicationContext)
                    .enableQuic(true)
                    .enableHttp2(true)
                    .enableBrotli(false)
                    // Same default UA the legacy path sends;
                    // per-request UA headers set by the engine
                    // still win over this.
                    .setUserAgent(DownloadEngine.DEFAULT_UA)
                    .setStoragePath(dir.absolutePath)
                    .enableHttpCache(
                        CronetEngine.Builder.HTTP_CACHE_DISK_NO_HTTP,
                        1024L * 1024,
                    )
                    .build()
            }.getOrNull()
            if (built == null) {
                buildFailed = true
                return null
            }
            engine = built
            return built
        }
    }

    /**
     * Open [url] through Cronet, or null when the engine is
     * unavailable — the caller then opens the legacy way for
     * this hop. Constructing the connection performs no
     * network IO; the request starts when the response code
     * is read, exactly like the legacy path.
     */
    fun openConnection(context: Context, url: URL): HttpURLConnection? {
        val e = engineOrNull(context) ?: return null
        val raw = runCatching { e.openConnection(url) as HttpURLConnection }
            .getOrNull() ?: return null
        return CronetConnection(raw, url)
    }

    /** One-line engine state for the settings diagnostics
     *  page; reading it never starts the engine. */
    fun stateLabel(): String = when {
        buildFailed -> "引擎没起来，已退回普通连接"
        engine != null -> "引擎已启动"
        else -> "还没启动（第一次 https 下载时启动）"
    }

    /**
     * Protocol probe: one lightweight UrlRequest (Range
     * bytes=0-0, NO Cookie/Authorization — it only measures
     * the negotiated protocol) against [url], reporting
     * UrlResponseInfo.negotiatedProtocol ("h3" / "h2" /
     * "http/1.1") through [onResult], or null when the probe
     * itself failed. The body is never read: the request is
     * cancelled as soon as headers (or a redirect) arrive.
     * A probe failure must never affect the download, so
     * every path here is best-effort and [onResult] fires at
     * most once, off the caller's thread.
     */
    fun probeProtocol(
        context: Context,
        url: URL,
        userAgent: String,
        onResult: (String?) -> Unit,
    ) {
        val e = engineOrNull(context)
        if (e == null) {
            onResult(null)
            return
        }
        val delivered = AtomicBoolean(false)
        fun deliver(protocol: String?) {
            if (delivered.compareAndSet(false, true)) {
                runCatching { onResult(protocol) }
            }
        }
        val callback = object : UrlRequest.Callback() {
            override fun onRedirectReceived(
                request: UrlRequest,
                info: UrlResponseInfo,
                newLocationUrl: String,
            ) {
                // The redirect response already travelled over
                // the negotiated protocol for this host; that
                // is the measurement. Do not follow it.
                deliver(info.negotiatedProtocol)
                runCatching { request.cancel() }
            }

            override fun onResponseStarted(
                request: UrlRequest,
                info: UrlResponseInfo,
            ) {
                deliver(info.negotiatedProtocol)
                runCatching { request.cancel() }
            }

            override fun onReadCompleted(
                request: UrlRequest,
                info: UrlResponseInfo,
                byteBuffer: ByteBuffer,
            ) {
                // Never reached in practice (cancelled at
                // headers); cancel rather than read a body.
                runCatching { request.cancel() }
            }

            override fun onSucceeded(request: UrlRequest, info: UrlResponseInfo) {
                deliver(info.negotiatedProtocol)
            }

            override fun onFailed(
                request: UrlRequest,
                info: UrlResponseInfo?,
                error: CronetException,
            ) {
                deliver(null)
            }
        }
        runCatching {
            e.newUrlRequestBuilder(url.toString(), callback, probeExecutor)
                .addHeader("User-Agent", userAgent)
                .addHeader("Range", "bytes=0-0")
                .addHeader("Accept-Encoding", "identity")
                .disableCache()
                .build()
                .start()
        }.onFailure { deliver(null) }
    }

    /**
     * Thin delegating wrapper around Cronet's
     * HttpURLConnection adapter, fixing the two semantic gaps
     * that matter to the download engine (verified against
     * the adapter source):
     *
     * 1. Header lookup: the adapter's getHeaderField is an
     *    exact-case map lookup, while HTTP/2 / HTTP/3 header
     *    names arrive lower-case — "Content-Range" would miss
     *    "content-range" and silently break range handling.
     *    Lookups here go through [QuicPolicy.headerValue]
     *    (case-insensitive, last value wins). The base-class
     *    contentLengthLong / contentType etc. parse through
     *    getHeaderField, so they inherit the fix.
     *
     * 2. Timeouts: the adapter accepts setConnectTimeout /
     *    setReadTimeout (base-class storage) but never reads
     *    them — its header wait and body reads block without
     *    a deadline. The header wait is therefore run under
     *    a watchdog here: connect+read timeout as one budget
     *    for "response code readable", after which the
     *    connection is disconnected and a
     *    SocketTimeoutException is thrown, which the engine
     *    treats like any pre-response connection failure
     *    (legacy retry once, breaker counts it). Body reads
     *    keep the adapter's behaviour — no per-read deadline;
     *    the engine's stall eviction (disconnect from the
     *    sampler) remains the mechanism there, as it already
     *    is the primary one on the legacy path.
     *
     * Everything else delegates verbatim: instanceFollow
     * Redirects=false reaches the adapter (it then returns
     * the 3xx and Location instead of following, and refuses
     * to hand out the redirect body — the engine's drain
     * attempt just falls back to disconnect), errorStream
     * yields the body for >= 400, disconnect closes the
     * stream and cancels the request.
     */
    private class CronetConnection(
        private val delegate: HttpURLConnection,
        url: URL,
    ) : HttpURLConnection(url) {

        @Volatile private var cachedCode = -1
        private val responseLock = Any()

        private fun ensureResponse(): Int {
            val hit = cachedCode
            if (hit >= 0) return hit
            synchronized(responseLock) {
                if (cachedCode >= 0) return cachedCode
                val budgetMs = connectTimeout.toLong() + readTimeout.toLong()
                // Step 3 emulator finding: the adapter's
                // MessageLoop asserts when the body is read
                // on a different thread than the one that
                // waited for headers (AssertionError at
                // MessageLoop.loop in debug builds; release
                // builds disable the assert but the adapter
                // is clearly built for single-thread use).
                // So the header wait stays on the CALLER's
                // thread — the same thread that will read
                // the body — and the watchdog is a side
                // thread that disconnects the connection
                // when the budget expires, which must wake
                // the blocked header wait (measured in
                // Step 3 alongside body-read wake-up).
                val code = if (budgetMs <= 0) {
                    delegate.responseCode
                } else {
                    val timedOut = AtomicBoolean(false)
                    val watchdog = openExecutor.submit {
                        try {
                            Thread.sleep(budgetMs)
                            timedOut.set(true)
                            runCatching { delegate.disconnect() }
                        } catch (e: InterruptedException) {
                            // Headers arrived in time.
                        }
                    }
                    try {
                        delegate.responseCode
                    } catch (e: IOException) {
                        if (timedOut.get()) {
                            throw SocketTimeoutException(
                                "Cronet 等响应头超时（${budgetMs}ms）"
                            )
                        }
                        throw e
                    } finally {
                        watchdog.cancel(true)
                    }
                }
                cachedCode = code
                return code
            }
        }

        override fun connect() {
            ensureResponse()
        }

        override fun disconnect() {
            runCatching { delegate.disconnect() }
        }

        override fun usingProxy(): Boolean = false

        override fun getResponseCode(): Int = ensureResponse()

        override fun getResponseMessage(): String? {
            ensureResponse()
            return delegate.responseMessage
        }

        override fun getInputStream(): InputStream {
            ensureResponse()
            return delegate.inputStream
        }

        override fun getErrorStream(): InputStream? {
            runCatching { ensureResponse() }.getOrElse { return null }
            return delegate.errorStream
        }

        override fun getHeaderField(name: String?): String? {
            if (name == null) return delegate.getHeaderField(null)
            runCatching { ensureResponse() }.getOrElse { return null }
            return QuicPolicy.headerValue(delegate.headerFields, name)
                ?: delegate.getHeaderField(name)
        }

        override fun getHeaderFields(): Map<String, List<String>> {
            runCatching { ensureResponse() }
                .getOrElse { return emptyMap() }
            return delegate.headerFields
        }

        override fun getHeaderFieldKey(pos: Int): String? =
            delegate.getHeaderFieldKey(pos)

        override fun getHeaderField(pos: Int): String? =
            delegate.getHeaderField(pos)

        override fun setRequestProperty(key: String, value: String) {
            delegate.setRequestProperty(key, value)
        }

        override fun addRequestProperty(key: String, value: String) {
            delegate.addRequestProperty(key, value)
        }

        override fun getRequestProperty(key: String): String? =
            delegate.getRequestProperty(key)

        override fun getRequestProperties(): Map<String, List<String>> =
            delegate.requestProperties

        override fun setConnectTimeout(timeout: Int) {
            super.setConnectTimeout(timeout)
            delegate.connectTimeout = timeout
        }

        override fun setReadTimeout(timeout: Int) {
            super.setReadTimeout(timeout)
            delegate.readTimeout = timeout
        }

        override fun setInstanceFollowRedirects(followRedirects: Boolean) {
            super.setInstanceFollowRedirects(followRedirects)
            delegate.instanceFollowRedirects = followRedirects
        }

        override fun setRequestMethod(method: String) {
            super.setRequestMethod(method)
            delegate.requestMethod = method
        }

        override fun setUseCaches(useCaches: Boolean) {
            super.setUseCaches(useCaches)
            delegate.useCaches = useCaches
        }
    }
}
