package com.tuxundown.android.sniff

import com.tuxundown.android.core.CreateDedup
import com.tuxundown.android.core.DownloadEngine
import com.tuxundown.android.core.Errors
import com.tuxundown.android.core.SessionScope
import com.tuxundown.android.core.ProxySettings
import com.tuxundown.android.core.ProxyState
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

data class SniffedResource(
    val url: String,
    val name: String,
    val kind: String, // apk / archive / video / audio / image / document / other
    /** Anchor text suggested this is THE download entry of the page. */
    val looksLikeDownloadEntry: Boolean = false,
    /**
     * File size in bytes when the v1.6 size probe managed to measure
     * it; -1 = unknown. The parser never knows sizes — only
     * [SizeProbe] fills this in, and only with a number the server
     * itself reported. Unknown is displayed as 大小未知， never guessed.
     */
    val size: Long = -1,
)

/**
 * v4.1 (step A): the sniff-layer twin of the engine's
 * releaseConnection discipline. Probe replies here are a HEAD
 * (no body at all) or a 1-byte Range GET — draining that tiny
 * body to EOF and closing the stream returns the socket to the
 * platform keep-alive pool, where the old unconditional
 * disconnect() threw it away. A body larger than [drainCap]
 * (e.g. a server that ignored the Range and sent the whole
 * file) is NOT reusable and is disconnected, as before; an
 * error reply whose input stream cannot even be opened lands
 * on the same disconnect. Best-effort throughout.
 */
private fun releaseProbeConnection(c: HttpURLConnection, drainCap: Int = 4096) {
    val reusable = runCatching {
        val input = c.inputStream
        val buf = ByteArray(1024)
        var drained = 0
        var eof = false
        while (drained <= drainCap) {
            val n = input.read(buf, 0, minOf(buf.size, drainCap + 1 - drained))
            if (n < 0) {
                eof = true
                break
            }
            drained += n
        }
        input.close()
        eof
    }.getOrDefault(false)
    if (!reusable) runCatching { c.disconnect() }
}

sealed class SniffResult {
    data class DirectFile(val url: String, val fileName: String) : SniffResult()
    data class ResourceList(
        val pageUrl: String,
        val resources: List<SniffedResource>,
        val totalCount: Int = resources.size,
        /**
         * v4.3: true when the list is only PART of what the page
         * holds — the parse budget stopped extraction early, or
         * the full result did not fit the shown cap. The UI says
         * so in plain words instead of pretending completeness.
         */
        val truncated: Boolean = false,
    ) : SniffResult()
    data class Failure(val reason: String) : SniffResult()
}

/**
 * Input routing: decide whether a pasted link is a direct file or a web
 * page BEFORE doing anything expensive. A direct file link (like a
 * 271 MB .bin.gz model) must go straight to the download engine; only
 * real HTML pages go to the sniffer. (v1 bug: a pasted direct link could
 * be dragged through the web-page path and come back with "no resources".)
 */
object LinkRouter {
    enum class Route { DIRECT_FILE, WEB_PAGE }

    /** Cheap local check: the URL path ends in a known file extension. */
    fun looksLikeFileUrl(url: String): Boolean = SniffParser.kindOf(url) != null

    /** Pure header-based decision (unit-testable, no network). */
    fun decide(contentType: String?, contentDisposition: String?, url: String): Route {
        if (!contentDisposition.isNullOrBlank()) return Route.DIRECT_FILE
        val type = (contentType ?: "").lowercase()
        if (type.contains("html") || type.contains("xhtml")) return Route.WEB_PAGE
        if (type.isNotBlank() && !type.startsWith("text/")) return Route.DIRECT_FILE
        if (looksLikeFileUrl(url)) return Route.DIRECT_FILE
        if (type.startsWith("text/")) return Route.WEB_PAGE
        // No usable headers: a downloader should try downloading first.
        return Route.DIRECT_FILE
    }

    /**
     * Lightweight network probe: HEAD first; servers that refuse HEAD get
     * a 1-byte Range GET whose tiny body is only drained for connection
     * reuse (v4.1), never used. Throws with a plain
     * reason on HTTP errors so the UI can say what happened.
     */
    fun probe(url: String, userAgent: String = DownloadEngine.DEFAULT_UA): Route {
        var method = "HEAD"
        repeat(2) {
            // v1.9: the probe rides the configured proxy too.
            val c = ProxyState.open(URL(url))
            c.connectTimeout = 12_000
            c.readTimeout = 12_000
            c.instanceFollowRedirects = true
            c.requestMethod = method
            c.setRequestProperty("User-Agent", userAgent)
            if (method == "GET") c.setRequestProperty("Range", "bytes=0-0")
            val code = c.responseCode
            val type = c.getHeaderField("Content-Type")
            val disp = c.getHeaderField("Content-Disposition")
            val finalUrl = c.url.toString()
            // v4.1: HEAD has no body and the GET fallback's body
            // is a single byte — release warm instead of the old
            // unconditional disconnect (see releaseProbeConnection).
            releaseProbeConnection(c)
            when {
                // Audit A14: plenty of servers refuse HEAD (405/501,
                // some even 401/403) but happily serve GET — fall back
                // to the 1-byte Range GET before giving up.
                code == 405 || code == 501 || code == 400 ||
                    ((code == 401 || code == 403) && method == "HEAD") -> method = "GET"
                code >= 400 -> throw IllegalStateException(httpReason(code))
                else -> return decide(type, disp, finalUrl)
            }
        }
        throw IllegalStateException("服务器没有回应链接类型，请改用内置浏览器打开")
    }

    /** v2.2 audit round 8: one shared wording with the engine —
     *  see [Errors.httpMessage]; the number never stands alone. */
    fun httpReason(code: Int): String = Errors.httpMessage(code)
}

/** Layer 1: pure HTML parsing (unit-testable, no network). */
object SniffParser {
    val EXT_KIND = mapOf(
        "apk" to "apk", "xapk" to "apk", "apks" to "apk", "apkm" to "apk", "aab" to "apk",
        "zip" to "archive", "rar" to "archive", "7z" to "archive",
        "tar" to "archive", "gz" to "archive", "tgz" to "archive", "xz" to "archive",
        "bz2" to "archive", "zst" to "archive",
        "mp4" to "video", "mkv" to "video", "webm" to "video", "avi" to "video",
        "mov" to "video", "flv" to "video", "m3u8" to "video", "ts" to "video",
        "mp3" to "audio", "flac" to "audio", "wav" to "audio", "ogg" to "audio",
        "m4a" to "audio", "aac" to "audio",
        "jpg" to "image", "jpeg" to "image", "png" to "image", "gif" to "image",
        "webp" to "image", "svg" to "image", "bmp" to "image",
        "pdf" to "document", "doc" to "document", "docx" to "document",
        "xls" to "document", "xlsx" to "document", "ppt" to "document",
        "pptx" to "document", "txt" to "document", "epub" to "document",
        "iso" to "other", "img" to "other", "bin" to "other", "exe" to "other",
        "msi" to "other", "crx" to "other",
        "dmg" to "other", "deb" to "other", "json" to "other", "torrent" to "other",
    )

    private val KIND_ORDER = mapOf(
        "apk" to 0, "archive" to 1, "video" to 2, "audio" to 3,
        "document" to 4, "other" to 5, "image" to 6,
    )

    private val ATTR = Regex(
        """(?:href|src|poster|data-src|data-url|data-href|data-file)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    // v5.7 audit round 42 (item 1): srcset carries a LIST of
    // candidates ("a.jpg 480w, b.jpg 800w"), so the single-value
    // ATTR pattern can never match it — responsive images (the
    // modern default on news / gallery / shop pages) were simply
    // invisible to the static extractor. poster was already in
    // ATTR and <link rel="preload"> rides its href, so srcset was
    // the one real gap of the three; it gets its own pass below.
    private val SRCSET = Regex(
        """srcset\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )

    /** One srcset attribute value -> its candidate URLs (the
     *  first whitespace-separated token of each comma-separated
     *  candidate; the "480w" / "2x" descriptors are dropped). */
    fun srcsetUrls(value: String): List<String> =
        value.split(',').map { it.trim().substringBefore(' ').substringBefore('\t') }
            .filter { it.isNotEmpty() }
    private val ANCHOR = Regex(
        """<a\s+[^>]*href\s*=\s*["']([^"']+)["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val META_REFRESH = Regex(
        """<meta[^>]+http-equiv\s*=\s*["']?refresh["']?[^>]*>""",
        RegexOption.IGNORE_CASE
    )
    // v2.3: social/video meta tags. A page that exists to play ONE
    // video often publishes its direct file ONLY as metadata —
    // og:video / og:video:url / og:video:secure_url (Open Graph)
    // or twitter:player:stream (Twitter card) — with no anchor,
    // <video> or script URL pointing at it.
    private val META_TAG = Regex("""<meta[^>]+>""", RegexOption.IGNORE_CASE)
    private val META_NAME = Regex(
        """(?:property|name)\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val META_CONTENT = Regex(
        """content\s*=\s*["']([^"']+)["']""",
        RegexOption.IGNORE_CASE
    )
    private val VIDEO_META_NAMES = setOf(
        "og:video", "og:video:url", "og:video:secure_url",
        "twitter:player:stream",
    )
    private val REFRESH_URL = Regex("""url\s*=\s*([^"'>\s]+)""", RegexOption.IGNORE_CASE)
    private val PLAIN_URL = Regex("""https?://[^\s"'<>\\)\]}]+""")
    // v8.9.0 audit round 73 (item 1): the HTML entity for "&"
    // inside attribute values (see resolve()).
    private val AMP_ENTITY = Regex("&amp;", RegexOption.IGNORE_CASE)
    // v8.9.0 audit round 73 (item 2): anchor-text stripping
    // used to compile this pattern once per anchor — hoisted.
    private val TAG_STRIP = Regex("<[^>]+>")

    fun kindOf(url: String): String? {
        val clean = url.substringBefore('?').substringBefore('#')
        val ext = clean.substringAfterLast('.', "").lowercase()
        return EXT_KIND[ext]
    }

    fun resolve(base: String, ref: String): String? {
        val r = ref.trim()
        if (r.isBlank() || r.startsWith("#") || r.startsWith("javascript:", true) ||
            r.startsWith("data:", true) || r.startsWith("mailto:", true)
        ) return null
        // v8.9.0 audit round 73 (item 1): HTML attribute
        // values carry a query separator as the entity &amp;
        // — every real page writes
        // href="…?file=app.apk&amp;token=xyz" — and the raw
        // string used to reach the list (and the engine)
        // verbatim, so the server saw a parameter literally
        // named "amp;token" and a signed link failed. Decode
        // the entity before the URL is built; a literal
        // "&amp;" never belongs in a real URL (a server that
        // means those five characters percent-encodes them).
        // Only &amp; is decoded: it is the form serializers
        // emit; &#38; / &#x26; spellings are vanishingly rare
        // in hrefs and stay untouched rather than guessed at.
        val decoded = AMP_ENTITY.replace(r, "&")
        val resolved = runCatching { URL(URL(base), decoded).toString() }.getOrNull()
            ?: return null
        // v5.7 audit round 42 (item 2): the scheme gate lives HERE,
        // at extraction, not downstream by accident. Only schemes
        // the engine can fetch (LinkSchemes' set: http / https /
        // ftp) may enter a result list at all. Before this gate a
        // file:///…x.zip reference DID resolve (java.net.URL knows
        // the file protocol), entered the downloadable list, and
        // only failed silently when the user ticked it and the
        // batch create swallowed the rejection. blob: URLs died
        // only because URL() has no blob handler — an accident,
        // not a rule. Undownloadable schemes are excluded here;
        // the surfaces where they arrive as a user action (the
        // WebView download listener, the create funnel) refuse
        // them with a plain reason instead.
        val scheme = resolved.substringBefore(':').lowercase()
        if (scheme != "http" && scheme != "https" && scheme != "ftp") return null
        return resolved
    }

    /** The target of a <meta http-equiv="refresh"> jump, if the page has one. */
    fun metaRefreshTarget(html: String, baseUrl: String): String? {
        val tag = META_REFRESH.find(html)?.value ?: return null
        val raw = REFRESH_URL.find(tag)?.groupValues?.get(1) ?: return null
        return resolve(baseUrl, raw.trim('"', '\''))
    }

    private fun isEntryLink(url: String, anchorText: String): Boolean =
        anchorText.contains("下载") || anchorText.contains("download", true) ||
            url.contains("download", true) || url.contains("/dl/", true) ||
            url.contains("down.php", true) || url.contains("downfile", true)

    /**
     * v1.6 site patterns: well-known public file hosts whose REAL
     * download links often carry no file extension (a SourceForge
     * "/download" hop, an extensionless GitHub release asset, an
     * archive.org file entry). A URL matching one of these is a
     * downloadable entry even when [kindOf] finds no extension.
     * Deliberately narrow — a generic page on the same host (docs,
     * about, the project home) must NOT match.
     */
    private val DIRECT_PATTERNS = listOf(
        // GitHub release asset links (extensionless binaries exist).
        Regex("""/releases/download/"""),
        // SourceForge: file links live under /projects/<p>/files/…
        // and the actual fetch hop ends in /download.
        Regex("""sourceforge\.net/projects/[\w.-]+/files/.+"""),
        Regex("""(downloads\.)?sourceforge\.net/.*/download([?#].*)?$"""),
        // archive.org: everything under /download/<id>/… is a file
        // of that item (the details page itself is /details/<id>).
        Regex("""archive\.org/download/"""),
    )

    /** Kind when [url] matches a known direct-file site pattern. */
    fun patternKind(url: String): String? {
        if (DIRECT_PATTERNS.none { it.containsMatchIn(url) }) return null
        // A SourceForge-style "…/file.zip/download" hop hides the
        // real extension in the segment before the trailing /download.
        val stripped = url.substringBefore('?').substringBefore('#')
            .removeSuffix("/download")
        return kindOf(stripped) ?: "other"
    }

    /**
     * v4.3 parse budget. The findAll passes below run over a
     * page body of up to 4 MB with no natural bound on their work:
     * a pathological page (tens of thousands of anchors, one anchor
     * whose text runs for megabytes under DOT_MATCHES_ALL) could
     * wedge the background parse for a very long time. Two pure
     * budgets cap that work without touching WHAT counts as a
     * resource, the dedupe, or the sort:
     * - [MAX_RAW_MATCHES]: raw regex matches across all four
     *   passes. A real page — even a huge file index — has at most
     *   a few thousand links; 20_000 is far above any honest page
     *   and far below a wedged one.
     * - [PARSE_BUDGET_MS]: wall-clock deadline, checked between
     *   passes and every [DEADLINE_CHECK_EVERY] matches inside a
     *   long pass. 3 s is generous for 4 MB of regex work on a
     *   phone; anything slower is a page we should stop reading.
     * When a budget runs out, extraction stops and returns what it
     * already found (deduped + sorted as usual) with
     * [ExtractResult.truncated] set, so the UI can say the list is
     * partial. [deadlineMs] / [nowMs] are injectable for tests.
     */
    const val MAX_RAW_MATCHES = 20_000
    const val PARSE_BUDGET_MS = 3_000L
    private const val DEADLINE_CHECK_EVERY = 256

    /** [extract] outcome: the resources found, plus whether a
     *  parse budget cut the extraction short. */
    data class ExtractResult(
        val resources: List<SniffedResource>,
        val truncated: Boolean,
    )

    fun extract(html: String, baseUrl: String): List<SniffedResource> =
        extractWithBudget(html, baseUrl).resources

    fun extractWithBudget(
        html: String,
        baseUrl: String,
        maxMatches: Int = MAX_RAW_MATCHES,
        deadlineMs: Long? = null,
        nowMs: () -> Long = System::currentTimeMillis,
    ): ExtractResult {
        val deadline = deadlineMs ?: (nowMs() + PARSE_BUDGET_MS)
        var rawMatches = 0
        var truncated = false
        // Spend one raw match against the budgets; false = stop now.
        fun budgetLeft(): Boolean {
            if (truncated) return false
            rawMatches++
            if (rawMatches > maxMatches) {
                truncated = true
                return false
            }
            if (rawMatches % DEADLINE_CHECK_EVERY == 0 && nowMs() > deadline) {
                truncated = true
                return false
            }
            return true
        }
        // Between passes (and before the first): the deadline alone
        // can already be spent even when few matches were seen.
        fun passExpired(): Boolean {
            if (!truncated && nowMs() > deadline) truncated = true
            return truncated
        }
        // v5.7 audit round 42 (item 3): the dedupe key is the
        // SAME normalization the task funnel judges duplicates
        // by (CreateDedup.normalize: fragment dropped, scheme +
        // host lowercased, default port dropped). Before this,
        // the passes below keyed on the raw resolved string, so
        // one file linked as "a.zip#part", "EXAMPLE.com/a.zip"
        // and "example.com:443/a.zip" became THREE rows that the
        // create funnel would then collapse to one task — the
        // list and the funnel disagreed about what "the same
        // resource" means. The row keeps the FIRST-seen URL
        // string; the entry flag ORs across sightings and a
        // later pass's real kind still wins over "other".
        val byUrl = linkedMapOf<String, SniffedResource>()
        fun add(url: String, kind: String?, entry: Boolean) {
            // v1.6: extensionless links on known file hosts (GitHub
            // release assets, SourceForge hops, archive.org files)
            // count as downloadable entries via the site patterns.
            val patterned = if (kind == null) patternKind(url) else null
            if (kind == null && patterned == null && !entry) return
            val key = CreateDedup.normalize(url)
            val prev = byUrl[key]
            byUrl[key] = SniffedResource(
                url = prev?.url ?: url,
                name = DownloadEngine.fileNameFrom(null, prev?.url ?: url),
                kind = kind ?: patterned ?: (prev?.kind ?: "other"),
                looksLikeDownloadEntry = entry || patterned != null ||
                    (prev?.looksLikeDownloadEntry == true),
            )
        }
        // Meta video tags first (v2.3): the page's headline video
        // is a download entry by definition; its kind comes from
        // the URL's extension when it has one, else "video".
        if (!passExpired()) {
            for (m in META_TAG.findAll(html)) {
                if (!budgetLeft()) break
                val tag = m.value
                val name = META_NAME.find(tag)?.groupValues?.get(1)
                    ?.trim()?.lowercase() ?: continue
                if (name !in VIDEO_META_NAMES) continue
                val content = META_CONTENT.find(tag)?.groupValues?.get(1) ?: continue
                val resolved = resolve(baseUrl, content) ?: continue
                add(resolved, kindOf(resolved) ?: "video", true)
            }
        }
        // Anchors next: their text tells us which link is the download entry.
        if (!passExpired()) {
            for (m in ANCHOR.findAll(html)) {
                if (!budgetLeft()) break
                val resolved = resolve(baseUrl, m.groupValues[1]) ?: continue
                val text = m.groupValues[2].replace(TAG_STRIP, "").trim()
                add(resolved, kindOf(resolved), isEntryLink(resolved, text))
            }
        }
        // Then bare href/src/poster/data-* attributes (media tags, JS vars...).
        if (!passExpired()) {
            for (m in ATTR.findAll(html)) {
                if (!budgetLeft()) break
                val resolved = resolve(baseUrl, m.groupValues[1]) ?: continue
                add(resolved, kindOf(resolved), false)
            }
        }
        // v5.7 audit round 42 (item 1): srcset candidates — each
        // comma-separated candidate's first token is a URL the
        // browser would really fetch for this image.
        if (!passExpired()) {
            for (m in SRCSET.findAll(html)) {
                if (!budgetLeft()) break
                for (candidate in srcsetUrls(m.groupValues[1])) {
                    // v8.9.0 audit round 73 (item 2): the
                    // candidate loop used to run free — ONE
                    // srcset attribute with tens of thousands
                    // of candidates blew straight past both
                    // budgets (50_001 resources out of a
                    // maxMatches = 10 run, truncated = false).
                    // Every candidate spends one raw match, so
                    // the 3 s deadline is consulted here too.
                    if (!budgetLeft()) break
                    val resolved = resolve(baseUrl, candidate) ?: continue
                    add(resolved, kindOf(resolved), false)
                }
            }
        }
        // Finally raw URLs embedded in text or scripts (var downUrl = "http://...").
        // v5.7 audit round 42 (item 1): JSON embedded in pages
        // escapes its slashes ("https:\/\/cdn…\/a.zip"), which the
        // plain pattern cannot see; a second scan over a copy with
        // "\/" unescaped catches those. Truly runtime-built URLs
        // (string concatenation, XHR responses assembled by JS)
        // stay out of reach BY DESIGN — the static layer is not a
        // JS engine; the WebView layer covers those when the user
        // taps through to the real download (see CHECKPOINT).
        if (!passExpired()) {
            val unescaped = if (html.contains("\\/")) html.replace("\\/", "/") else null
            val scans = listOfNotNull(html, unescaped)
            for (scan in scans) {
                if (passExpired()) break
                for (m in PLAIN_URL.findAll(scan)) {
                    if (!budgetLeft()) break
                    val raw = m.value.trimEnd('.', ',', ';')
                    val resolved = resolve(baseUrl, raw) ?: continue
                    // Audit A13: a bare script/text URL counts as a download
                    // ENTRY only when it really points at a file. v1.2 marked
                    // ANY raw URL containing "download" as an entry, so one
                    // stray analytics/CDN URL could become the "single path"
                    // that layer 2 auto-follows instead of listing choices.
                    val kind = kindOf(resolved)
                    add(resolved, kind, kind != null && resolved.contains("download", true))
                }
                if (truncated) break
            }
        }
        // Download entries first, files before images, images last.
        val sorted = byUrl.values.sortedWith(
            compareByDescending<SniffedResource> { it.looksLikeDownloadEntry }
                .thenBy { KIND_ORDER[it.kind] ?: 5 }
                .thenBy { it.name }
        )
        return ExtractResult(sorted, truncated)
    }
}

/** Layers 1+2 with network: fetch pages, follow the single download path. */
class Sniffer(private val userAgent: String = DownloadEngine.DEFAULT_UA) {

    private data class Fetched(
        val url: String,
        val contentType: String,
        val body: String,
        val isFile: Boolean,
    )

    /**
     * Fetch one URL with guards that v1 lacked:
     * - manual redirect following (also across http <-> https),
     * - HTTP error codes become clear failure reasons,
     * - Content-Type is checked BEFORE the body is touched: a non-HTML
     *   response is a file, its body is never read as if it were a page
     *   (a 271 MB binary is not scanned as HTML),
     * - page bodies are capped, gzip is decoded explicitly, and the page
     *   charset (GBK on many Chinese sites) is honoured.
     */
    /**
     * The headers ONE fetch hop actually sends, from the session
     * headers the caller captured ([sniff]'s [headers]) — pure,
     * unit-tested, so the scoping rule below is pinned without a
     * live server:
     * - User-Agent: the captured browser UA when one was given,
     *   else the sniffer's default ([userAgent]).
     * - Cookie / Authorization: the captured credential, but ONLY
     *   on an exact same-host hop ([SessionScope] — the same rule
     *   the engine applies to a task's headers). A redirect that
     *   leaves the page's host never carries the login with it.
     * - Referer: passed through unchanged when present — it names
     *   the page the user is standing on, not a credential.
     * - Accept / Accept-Encoding: always the page-fetch pair.
     */
    fun headersForHop(
        headers: Map<String, String>,
        ownerUrl: String,
        requestUrl: String,
        defaultUa: String,
    ): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        out["User-Agent"] = headers["User-Agent"]?.takeIf { it.isNotBlank() } ?: defaultUa
        SessionScope.cookieFor(headers["Cookie"], ownerUrl, requestUrl)
            ?.let { out["Cookie"] = it }
        SessionScope.authorizationFor(headers["Authorization"], ownerUrl, requestUrl)
            ?.let { out["Authorization"] = it }
        headers["Referer"]?.takeIf { it.isNotBlank() }?.let { out["Referer"] = it }
        out["Accept"] = "text/html,application/xhtml+xml,*/*"
        out["Accept-Encoding"] = "gzip"
        return out
    }

    private fun fetch(
        startUrl: String,
        headers: Map<String, String> = emptyMap(),
        cookieOwnerUrl: String = startUrl,
    ): Fetched {
        var current = startUrl
        val visited = mutableSetOf<String>()
        repeat(6) {
            if (!visited.add(current)) {
                throw IllegalStateException("页面跳转成环，无法继续")
            }
            // v1.9: page fetches ride the configured proxy too.
            val c = ProxyState.open(URL(current))
            c.connectTimeout = 15_000
            c.readTimeout = 20_000
            c.instanceFollowRedirects = false
            // v8.9.0 audit round 73 (Step B, item 1): the fetch
            // carries the caller's session headers ([headersForHop]
            // — Cookie scoped to the page's own host, browser UA,
            // Referer). Before this the fetch sent only the
            // default UA, so a login-walled page came back as its
            // login wall even when the user was logged in inside
            // the built-in browser.
            for ((k, v) in headersForHop(headers, cookieOwnerUrl, current, userAgent)) {
                c.setRequestProperty(k, v)
            }
            val code = c.responseCode
            if (code in 301..308 && code != 304 && code != 306) {
                val loc = c.getHeaderField("Location")
                c.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("服务器跳转但没给新地址，已停下")
                current = SniffParser.resolve(current, loc)
                    ?: throw IllegalStateException("服务器给的跳转地址无效")
                return@repeat // next hop
            }
            if (code >= 400) {
                c.disconnect()
                throw IllegalStateException(LinkRouter.httpReason(code))
            }
            val type = c.getHeaderField("Content-Type") ?: ""
            val disp = c.getHeaderField("Content-Disposition")
            val finalUrl = c.url.toString()
            if (LinkRouter.decide(type, disp, finalUrl) == LinkRouter.Route.DIRECT_FILE) {
                // It is a file: never read the body as a page.
                c.disconnect()
                return Fetched(finalUrl, type, "", isFile = true)
            }
            val (body, pageEof) = readBodyCapped(c)
            // v4.1: a page read to EOF had its stream closed by
            // readBodyCapped — that already returns the socket to
            // the keep-alive pool, so only a cap-truncated page
            // (body left unread) is disconnected.
            if (!pageEof) c.disconnect()
            return Fetched(finalUrl, type, body, isFile = false)
        }
        throw IllegalStateException("页面跳转次数太多，已停下")
    }

    /** Page text plus whether the body was read to EOF (v4.1:
     *  the caller needs it for the keep-alive decision). */
    private fun readBodyCapped(c: HttpURLConnection): Pair<String, Boolean> {
        var input: InputStream = c.inputStream
        if ((c.getHeaderField("Content-Encoding") ?: "").contains("gzip", true)) {
            input = GZIPInputStream(input)
        }
        val out = ByteArrayOutputStream()
        val buf = ByteArray(32 * 1024)
        var total = 0
        var eof = false
        while (total < MAX_PAGE_BYTES) {
            val n = input.read(buf, 0, minOf(buf.size, MAX_PAGE_BYTES - total))
            if (n < 0) {
                eof = true
                break
            }
            out.write(buf, 0, n)
            total += n
        }
        input.close()
        val bytes = out.toByteArray()
        val charsetName = Regex("charset=([\\w-]+)", RegexOption.IGNORE_CASE)
            .find(c.getHeaderField("Content-Type") ?: "")?.groupValues?.get(1)
            ?: Regex("<meta[^>]+charset\\s*=\\s*[\"']?([\\w-]+)", RegexOption.IGNORE_CASE)
                .find(String(bytes.copyOf(minOf(bytes.size, 4096)), Charsets.UTF_8))
                ?.groupValues?.get(1)
            ?: "UTF-8"
        val charset = runCatching { charset(charsetName) }.getOrDefault(Charsets.UTF_8)
        return String(bytes, charset) to eof
    }

    /**
     * Sniff [startUrl]. Direct files are recognised by headers and handed
     * back immediately. Layer 2: while the page offers exactly ONE
     * plausible download entry, follow it (max 5 hops); several candidates
     * are handed back as a list for the user to pick. Every failure path
     * returns a plain-language reason — never a silent empty list.
     *
     * [headers] is the session the caller captured for this page
     * (Cookie / Referer / browser UA — see [headersForHop]): the
     * page fetch carries it, so a login-walled page sniffs as the
     * logged-in page instead of its login wall. Callers without a
     * browser session (a pasted link) pass nothing and the fetch
     * behaves exactly as before.
     */
    fun sniff(startUrl: String, headers: Map<String, String> = emptyMap()): SniffResult {
        // Local fast path: a known file extension never touches the page logic.
        if (LinkRouter.looksLikeFileUrl(startUrl)) {
            return SniffResult.DirectFile(
                startUrl, DownloadEngine.fileNameFrom(null, startUrl)
            )
        }
        var current = startUrl
        val visited = mutableSetOf<String>()
        repeat(6) {
            if (!visited.add(current)) {
                return SniffResult.Failure("页面跳转成环，无法继续自动追踪")
            }
            val f = try {
                fetch(current, headers, startUrl)
            } catch (e: Exception) {
                // v1.9: with a proxy configured, an I/O failure
                // almost always means the proxy is unreachable —
                // say so (and that nothing went direct).
                val ps = ProxyState.settings
                return if (ps.active && e is java.io.IOException) {
                    SniffResult.Failure(ProxySettings.unreachableMessage(ps, e))
                } else {
                    SniffResult.Failure("打开页面失败：${Errors.human(e)}")
                }
            }
            if (f.isFile) {
                return SniffResult.DirectFile(
                    f.url, DownloadEngine.fileNameFrom(null, f.url)
                )
            }
            // A meta-refresh page is just a signpost: follow it.
            val refresh = SniffParser.metaRefreshTarget(f.body, f.url)
            if (refresh != null && refresh != f.url) {
                current = refresh
                return@repeat
            }
            val parsed = SniffParser.extractWithBudget(f.body, f.url)
            val resources = parsed.resources
            if (resources.isEmpty()) {
                // v8.9.0 audit round 73 (item 2): a budget-cut
                // parse that found nothing is NOT "the page has
                // no resources" — the parse never finished. Say
                // which it was instead of blaming dynamic JS.
                return if (parsed.truncated) {
                    SniffResult.Failure(
                        "这个页面太大太复杂，没能在限定时间内读完，" +
                            "读到的部分里没有可下载的资源。可以试试内置浏览器打开，" +
                            "手动点到下载那一步。"
                    )
                } else {
                    SniffResult.Failure(
                        "页面打开了，但里面没找到可下载的资源（可能是脚本动态加载的页面）。" +
                            "可以试试内置浏览器打开，手动点到下载那一步。"
                    )
                }
            }
            val entries = resources.filter { it.looksLikeDownloadEntry }
            val single = when {
                entries.size == 1 -> entries[0]
                entries.isEmpty() && resources.size == 1 -> resources[0]
                else -> null
            }
            if (single == null) {
                val shown = resources.take(MAX_LIST)
                return SniffResult.ResourceList(
                    f.url, shown, resources.size,
                    // v4.3: partial either way — the parse budget
                    // stopped early, or the full list did not fit
                    // the shown cap.
                    truncated = parsed.truncated || shown.size < resources.size,
                )
            }
            // If the single path points straight at a file, we are done;
            // otherwise it is an intermediate page: follow it.
            if (SniffParser.kindOf(single.url) != null &&
                !single.url.contains(".php", true) && !single.url.contains("down", true)
            ) {
                return SniffResult.DirectFile(
                    single.url, DownloadEngine.fileNameFrom(null, single.url)
                )
            }
            current = single.url
        }
        return SniffResult.Failure("追了 5 层中间页还没到文件，请用内置浏览器手动打开")
    }

    /**
     * v1.6 (sniff pack item 1): measure the sizes of an already
     * sniffed resource list. Kept OUT of [sniff] so the result list
     * still appears instantly; the UI calls this as a second phase
     * and re-renders with sizes + size sorting once it lands.
     */
    fun probeSizes(resources: List<SniffedResource>): List<SniffedResource> =
        SizeProbe.probeAll(resources, userAgent)

    companion object {
        const val MAX_PAGE_BYTES = 4 * 1024 * 1024
        const val MAX_LIST = 600
    }
}

/**
 * Noise classification + duplicate detection for the sniff
 * result list (v1.9, pure, unit-tested).
 *
 * Noise = resources that are essentially never what the user
 * opened the page for: analytics/tracking endpoints (matched
 * by well-known URL markers) and measured-tiny images (page
 * decoration — only once the size probe has actually measured
 * them; an unknown size proves nothing). Noise is FOLDED by
 * default in the UI, never deleted: one tap brings it back.
 */
object SniffFilter {

    private val NOISE_MARKERS = listOf(
        "google-analytics", "googletagmanager", "doubleclick",
        "hm.baidu.com", "cnzz", "sentry.io", "beacon", "tongji",
        "/track/", "pixel.",
    )

    fun isNoise(res: SniffedResource): Boolean {
        val u = res.url.lowercase()
        if (NOISE_MARKERS.any { u.contains(it) }) return true
        if (res.kind == "image" && res.size in 1..(16 * 1024)) return true
        return false
    }

    /**
     * url -> size of its duplicate group, for every resource
     * whose (name, size) pair is shared by 2+ resources. Only
     * resources with a MEASURED size take part: two files that
     * merely share a name prove nothing, but same name + same
     * exact size is a strong "same file listed twice" signal
     * (pages often link a file from both a button and a banner).
     */
    /**
     * v3.1: the minimum-size filter (最小大小）. A resource
     * passes when its MEASURED size is at least [minBytes] —
     * or when its size is unknown: the probe measures only the
     * first N resources, so an unmeasured one proves nothing
     * either way, and hiding it would gut long lists. The row
     * label in the dialog says exactly this （未知的不限）.
     * minBytes <= 0 disables the filter.
     */
    fun passesMinSize(res: SniffedResource, minBytes: Long): Boolean =
        minBytes <= 0 || res.size < 0 || res.size >= minBytes

    fun duplicateCounts(list: List<SniffedResource>): Map<String, Int> {
        val groups = list.filter { it.size > 0 }
            .groupBy { it.name.lowercase() to it.size }
        val out = HashMap<String, Int>()
        for ((_, members) in groups) {
            if (members.size >= 2) {
                for (m in members) out[m.url] = members.size
            }
        }
        return out
    }
}

/**
 * v3.1: what the ticked set will cost, shown BEFORE the user
 * commits to creating the batch — how many tasks, the sum of
 * the sizes the probe actually measured, and how many of the
 * ticked resources have no measured size (counted separately,
 * never folded into the sum as a guess).
 */
object SniffEstimate {

    data class Estimate(
        val count: Int,
        val knownBytes: Long,
        val unknownCount: Int,
    )

    fun of(list: List<SniffedResource>): Estimate {
        var known = 0L
        var unknown = 0
        for (r in list) {
            if (r.size >= 0) known += r.size else unknown++
        }
        return Estimate(list.size, known, unknown)
    }
}

/** Sort orders for the sniff result list (pure, unit-tested). */
object SniffSort {
    /** Biggest first; unknown sizes (-1) always sink to the end. */
    fun bySizeDesc(list: List<SniffedResource>): List<SniffedResource> =
        list.sortedWith(
            compareByDescending<SniffedResource> { it.size >= 0 }
                .thenByDescending { it.size }
                .thenBy { it.name.lowercase() }
        )
}

/**
 * v1.6 size probe: ask each resource's server how big the file is,
 * WITHOUT downloading it — a HEAD request first, and for servers
 * that refuse HEAD a 1-byte Range GET whose Content-Range carries
 * the total. Hard limits so a 600-resource page cannot turn into a
 * traffic storm: at most [MAX_PROBED] resources, [THREADS] in
 * flight, ~4 s per request. A resource whose size cannot be
 * measured keeps size = -1 （未知） — never an estimate.
 */
object SizeProbe {
    const val MAX_PROBED = 50
    const val THREADS = 8
    const val TIMEOUT_MS = 4_000

    /**
     * v5.7 audit round 42 (item 4): per-host in-flight cap.
     * Before this, the pool's 8 threads were the ONLY limit, and
     * a page whose 50 probed resources all live on ONE host —
     * the common case — got 8 concurrent probes, each of which
     * is up to TWO requests (HEAD, then the Range fallback):
     * ~8 requests in the first instant and up to ~100 inside the
     * budget, all at the very host the user is about to download
     * from. A per-IP rate limiter on that host would then punish
     * the user's real downloads. Three in flight per host keeps
     * probing polite (different hosts still parallelise up to
     * the pool's 8) at no honest cost: 50 same-host probes at
     * 3-wide finish well inside the 45 s budget on any server
     * that answers in the 4 s timeout at all.
     */
    const val MAX_PER_HOST = 3

    /**
     * Pure per-host slot counter behind [MAX_PER_HOST]:
     * [tryAcquire] hands out at most [maxPerHost] concurrent
     * slots per host key, hosts are independent, [release]
     * returns a slot and never drives a count negative.
     * Synchronized — safe to share across the probe pool.
     */
    class HostSlots(private val maxPerHost: Int = MAX_PER_HOST) {
        private val counts = HashMap<String, Int>()

        @Synchronized
        fun tryAcquire(host: String): Boolean {
            val n = counts[host] ?: 0
            if (n >= maxPerHost) return false
            counts[host] = n + 1
            return true
        }

        @Synchronized
        fun release(host: String) {
            val n = (counts[host] ?: 0) - 1
            if (n <= 0) counts.remove(host) else counts[host] = n
        }

        @Synchronized
        fun inFlight(host: String): Int = counts[host] ?: 0
    }

    /**
     * v4.3: overall wall-clock budget for one [probeAll] run.
     * Before this cap, the worst case stacked up badly: each
     * future was awaited for up to TIMEOUT_MS * 3 = 12 s one by
     * one (50 futures = a 600 s sequential ceiling), and even the
     * completion bound — ceil(50 / 8) = 7 pool rounds times a
     * probeOne worst case of ~16 s (HEAD connect+read timeouts,
     * then the same again for the Range fallback) — lands near
     * 112 s of the UI sitting in its "measuring…" state. Probing
     * is a best-effort second phase: 45 s is several full rounds
     * of honest-but-slow servers, and anything still unmeasured
     * after that simply stays size-unknown, as it does today.
     */
    const val TOTAL_BUDGET_MS = 45_000L

    /** Milliseconds left before [deadlineMs] at [nowMs]; never negative. */
    fun remainingMs(deadlineMs: Long, nowMs: Long): Long =
        (deadlineMs - nowMs).coerceAtLeast(0)

    /** Total length out of a "bytes 0-0/12345" Content-Range, if any. */
    fun totalFromContentRange(contentRange: String?): Long {
        if (contentRange.isNullOrBlank()) return -1
        val total = contentRange.substringAfter('/', "").trim()
        if (total == "*") return -1
        return total.toLongOrNull() ?: -1
    }

    /** Prefer the Range total (exact); fall back to a HEAD length. */
    fun pickSize(headLength: Long, rangeTotal: Long): Long = when {
        rangeTotal > 0 -> rangeTotal
        headLength > 0 -> headLength
        else -> -1
    }

    fun probeAll(
        resources: List<SniffedResource>,
        userAgent: String = DownloadEngine.DEFAULT_UA,
    ): List<SniffedResource> {
        if (resources.isEmpty()) return resources
        val targets = resources.take(MAX_PROBED)
        val pool = java.util.concurrent.Executors.newFixedThreadPool(THREADS)
        try {
            // v5.7 (item 4): the deadline is fixed BEFORE the
            // futures are submitted so a probe thread waiting for
            // a per-host slot waits only within the same budget
            // the await loop below enforces.
            val deadline = System.currentTimeMillis() + TOTAL_BUDGET_MS
            val slots = HostSlots()
            val futures = targets.map { res ->
                pool.submit(java.util.concurrent.Callable {
                    // Host key: SessionScope's lowercased host
                    // parse; an unparseable URL keys on itself, so
                    // it can only ever crowd its own slot row.
                    val host = SessionScope.hostOf(res.url) ?: res.url
                    var acquired = false
                    try {
                        while (!acquired) {
                            if (slots.tryAcquire(host)) {
                                acquired = true
                            } else if (remainingMs(
                                    deadline, System.currentTimeMillis(),
                                ) <= 0
                            ) {
                                // Budget spent waiting politely:
                                // stay unmeasured, as any probe
                                // that runs out of budget does.
                                return@Callable res
                            } else {
                                Thread.sleep(25)
                            }
                        }
                        res.copy(size = probeOne(res.url, userAgent))
                    } finally {
                        if (acquired) slots.release(host)
                    }
                })
            }
            // v4.3: each future is awaited only for what is left
            // of the overall budget (and never more than the old
            // per-future cap); once the budget is spent the rest
            // stay unmeasured instead of stacking up waits.
            val probed = futures.map { f ->
                val wait = minOf(
                    TIMEOUT_MS * 3L,
                    remainingMs(deadline, System.currentTimeMillis()),
                )
                if (wait <= 0) {
                    null
                } else {
                    runCatching {
                        f.get(wait, java.util.concurrent.TimeUnit.MILLISECONDS)
                    }.getOrNull()
                }
            }
            // v5.7 (item 3): the merge back into the shown list
            // uses the same normalized key as extraction and
            // task dedupe, never the raw string.
            val byUrl = probed.filterNotNull()
                .associateBy { CreateDedup.normalize(it.url) }
            return resources.map { byUrl[CreateDedup.normalize(it.url)] ?: it }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun probeOne(url: String, userAgent: String): Long {
        // HEAD first: cheapest, and most file servers answer it.
        runCatching {
            val c = ProxyState.open(URL(url))
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = true
            c.requestMethod = "HEAD"
            c.setRequestProperty("User-Agent", userAgent)
            val code = c.responseCode
            val len = c.contentLengthLong
            releaseProbeConnection(c) // v4.1: HEAD — no body to throw away
            if (code in 200..299 && len > 0) return len
        }
        // Range GET of a single byte: Content-Range reports the total
        // even on servers that refuse HEAD. The body is never read.
        runCatching {
            val c = ProxyState.open(URL(url))
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.instanceFollowRedirects = true
            c.requestMethod = "GET"
            c.setRequestProperty("User-Agent", userAgent)
            c.setRequestProperty("Range", "bytes=0-0")
            val code = c.responseCode
            val rangeTotal = totalFromContentRange(c.getHeaderField("Content-Range"))
            val len = c.contentLengthLong
            // v4.1: the 1-byte Range body is drained warm; a
            // Range-ignoring 200 body is too big to drain and
            // releaseProbeConnection disconnects it, as before.
            releaseProbeConnection(c)
            val picked = pickSize(if (code == 200) len else -1, rangeTotal)
            if (picked > 0) return picked
        }
        return -1
    }
}
