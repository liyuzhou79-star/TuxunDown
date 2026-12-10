package com.tuxundown.android.core

/**
 * v6.7.0 Step B: files-page reconciliation (一键对账) — pure logic.
 *
 * Why a separate file instead of folding into DownloadedFiles:
 * DownloadedFiles is the files page's LIST model (merge / sort /
 * total for display). Reconciliation is a different job — it
 * judges records against probe verdicts and a directory scan and
 * produces a REPORT the user acts on item by item. Keeping the
 * verdict logic here leaves DownloadedFiles' tested merge rules
 * untouched and lets every reconciliation caliber be unit-tested
 * with fake directory data, no Android types involved.
 *
 * Calibers (audit round 52, Step A — do not re-litigate):
 * - Existence is THREE-state. Only MISSING makes a ghost;
 *   UNKNOWN (probe threw, SAF grant dead, tree unreadable) is
 *   never a ghost — it is counted and reported separately.
 * - Unclaimed = a scan entry whose Uri NO record claims (any
 *   DONE record's savedUri; records are the claimants here
 *   because reconciliation runs over DONE records).
 * - A ghost x unclaimed pair is only a LEAD ("可能是同一个
 *   文件"): size exactly equal AND size > 0 AND extension
 *   equal. The ghost cannot be hashed (it is unreadable by
 *   definition), so nothing here ever proves identity and
 *   nothing is auto-merged — the user decides per pair.
 * - A MediaStore record that still EXISTS under a different
 *   live DISPLAY_NAME is a rename: offer a savedName refresh.
 * - NOTHING in this file disposes of anything. It only reports.
 *
 * v8.8.0 Step B: ".pending-<id>-<name>" leftovers. Those are
 * the half-finished files the SYSTEM downloader (browser and
 * anything else that goes through DownloadManager) leaves in
 * the Download folder mid-download — this app never writes
 * them (no DownloadManager anywhere, MediaStore inserts are
 * IS_PENDING=0, only "<name>.part" is written). They used to
 * land in [Report.unclaimed] as if they were finished
 * products; now they are their own group, [Report.pending].
 *
 * Ownership caliber (do not re-litigate without new evidence):
 * - A pending file that positively matches a RUNNING/PAUSED
 *   download the public DownloadManager query can see — by
 *   its DownloadManager id, or by its real file name against
 *   the download title — is still being written and is NEVER
 *   listed.
 * - A pending file touched within the OrphanGrace window may
 *   still be being written right now, so it is never listed
 *   either (same caliber as the orphan .part scan).
 * - Anything listed is flagged
 *   [Report.pendingOwnershipUnverifiable]: the public query
 *   can only ever see THIS app's own downloads (AOSP
 *   DownloadProvider appends "uid = callingUid" without the
 *   signature-only ACCESS_DOWNLOAD_MANAGER permission), so an
 *   empty result never proves a browser download finished.
 *   Listed files are therefore per-item user decisions only —
 *   never auto-deleted, never bulk-deleted — and the UI says so.
 */
object Reconcile {

    enum class Verdict { EXISTS, MISSING, UNKNOWN }

    /** One DONE record, as reconciliation sees it. */
    data class RecordSnap(
        val id: String,
        val savedUri: String,
        val savedName: String,
        /** Record's size (totalSize, or downloaded as fallback); <=0 = unknown. */
        val size: Long,
    )

    /** The probe's answer for one record Uri. [liveName] /
     *  [liveSize] are what the provider says NOW (MediaStore
     *  DISPLAY_NAME / SIZE); null when the probe cannot know. */
    data class Probe(
        val verdict: Verdict,
        val liveName: String? = null,
        val liveSize: Long? = null,
    )

    /** One finished file found by the directory scan. */
    data class ScanEntry(
        val uri: String,
        val name: String,
        val size: Long,
        val modifiedAt: Long,
    )

    /** A ghost record paired with an unclaimed file that MIGHT
     *  be the same file (see the header: a lead, never proof). */
    data class PossiblePair(val ghost: RecordSnap, val scan: ScanEntry)

    /** An existing record whose file now has a different name. */
    data class Rename(val record: RecordSnap, val liveName: String, val liveSize: Long?)

    data class Report(
        val ghosts: List<RecordSnap>,
        val unknownCount: Int,
        val unclaimed: List<ScanEntry>,
        val pairs: List<PossiblePair>,
        val renames: List<Rename>,
        /** v8.8.0 Step B: system-downloader leftovers no live
         *  download we could see claims and nothing fresh —
         *  see the header caliber. Never auto-deleted. */
        val pending: List<ScanEntry> = emptyList(),
        /** v8.8.0 Step B: true whenever [pending] is
         *  non-empty — the public DownloadManager query
         *  cannot see other apps' downloads, so a listed
         *  file's ownership could not be verified. The UI
         *  must say so next to the group. */
        val pendingOwnershipUnverifiable: Boolean = false,
    ) {
        val isClean: Boolean
            get() = ghosts.isEmpty() && unclaimed.isEmpty() &&
                pairs.isEmpty() && renames.isEmpty() && pending.isEmpty()
    }

    /** What the public DownloadManager query could see still
     *  running or paused: DownloadManager ids and download
     *  titles. Empty in practice for this app (it never
     *  enqueues DownloadManager downloads) — see the header. */
    data class ActiveDownloads(
        val ids: Set<Long> = emptySet(),
        val titles: Set<String> = emptySet(),
    )

    /** The DownloadManager id inside ".pending-<id>-<name>",
     *  or null when the name is not shaped like one. */
    fun pendingId(name: String): Long? {
        if (!name.startsWith(".pending-")) return null
        val rest = name.removePrefix(".pending-")
        val dash = rest.indexOf('-')
        if (dash <= 0) return null
        return rest.substring(0, dash).toLongOrNull()
    }

    /** The real file name inside ".pending-<id>-<name>" — the
     *  part after the id — or null when the name is not shaped
     *  like one (no numeric id, or nothing after it). */
    fun pendingRealName(name: String): String? {
        if (!name.startsWith(".pending-")) return null
        val rest = name.removePrefix(".pending-")
        val dash = rest.indexOf('-')
        if (dash <= 0 || dash == rest.length - 1) return null
        if (rest.substring(0, dash).toLongOrNull() == null) return null
        return rest.substring(dash + 1)
    }

    /** True when [name] is a ".pending-<digits>-<name>"
     *  leftover (see [pendingRealName] for what counts). */
    fun isPendingLeftover(name: String): Boolean = pendingRealName(name) != null

    /**
     * True when this pending file positively matches a live
     * download the public query could see — by its
     * DownloadManager id, or by its real file name against
     * the download title. A match means "still being
     * written": such a file is never listed as a leftover.
     * A non-match proves nothing about other apps (see the
     * header) — it only fails to prove the file is live.
     */
    fun isOwnedByActiveDownload(name: String, active: ActiveDownloads): Boolean {
        val id = pendingId(name)
        if (id != null && id in active.ids) return true
        val real = pendingRealName(name)
        return real != null && real in active.titles
    }

    /** File extension, lowercased, "" when the name has none. */
    fun extensionOf(name: String): String {
        val dot = name.lastIndexOf('.')
        if (dot < 0 || dot == name.length - 1) return ""
        return name.substring(dot + 1).lowercase()
    }

    /**
     * The one reconciliation pass. [probes] is keyed by record
     * savedUri; a record with NO probe entry counts as UNKNOWN
     * (nobody looked — that is not evidence the file is gone).
     * [activeDownloads] is what the public DownloadManager
     * query could see still running/paused; [nowMs] is the
     * clock for the pending-freshness grace (a parameter so
     * tests can pin it — callers pass "now").
     */
    fun reconcile(
        records: List<RecordSnap>,
        probes: Map<String, Probe>,
        scan: List<ScanEntry>,
        activeDownloads: ActiveDownloads = ActiveDownloads(),
        nowMs: Long = System.currentTimeMillis(),
    ): Report {
        val ghosts = ArrayList<RecordSnap>()
        var unknown = 0
        val renames = ArrayList<Rename>()
        for (r in records) {
            val p = probes[r.savedUri]
            when (p?.verdict) {
                Verdict.MISSING -> ghosts.add(r)
                Verdict.EXISTS -> {
                    val live = p.liveName
                    if (!live.isNullOrBlank() && live != r.savedName) {
                        renames.add(Rename(r, live, p.liveSize))
                    }
                }
                else -> unknown++ // UNKNOWN verdict, or no probe at all
            }
        }
        val claimedUris = records.mapTo(HashSet()) { it.savedUri }
        // v8.8.0 Step B: ".pending-<id>-<name>" entries are
        // system-downloader half-finished files, not finished
        // products — they get their own group and never enter
        // [unclaimed] or the pair leads. A claimed Uri is
        // never a leftover either (a record points at it).
        val unclaimed = ArrayList<ScanEntry>()
        val pending = ArrayList<ScanEntry>()
        for (s in scan) {
            if (s.uri in claimedUris) continue
            if (!isPendingLeftover(s.name)) {
                unclaimed.add(s)
                continue
            }
            // Still being written by a download we can see, or
            // touched too recently to tell: never listed.
            if (isOwnedByActiveDownload(s.name, activeDownloads)) continue
            if (OrphanGrace.isFresh(s.modifiedAt, nowMs)) continue
            pending.add(s)
        }
        val pairs = ArrayList<PossiblePair>()
        for (g in ghosts) {
            for (s in unclaimed) {
                if (isPossiblePair(g, s)) pairs.add(PossiblePair(g, s))
            }
        }
        return Report(
            ghosts, unknown, unclaimed, pairs, renames,
            pending, pending.isNotEmpty(),
        )
    }

    /** The pair lead, exactly as Step A ruled it: sizes exactly
     *  equal, size > 0 (0 / -1 / unknown never pairs), and the
     *  extensions match. */
    fun isPossiblePair(ghost: RecordSnap, scan: ScanEntry): Boolean {
        if (ghost.size <= 0 || scan.size <= 0) return false
        if (ghost.size != scan.size) return false
        return extensionOf(ghost.savedName) == extensionOf(scan.name)
    }

    /**
     * The DONE record an adopted (认领) unclaimed file gets,
     * per Step A's caliber: no URL (there is none — the file
     * was found on disk, not downloaded through a link here),
     * sizes and finish time from the scan entry.
     */
    fun buildAdopted(scan: ScanEntry): TaskRecord {
        val t = TaskRecord(
            url = "",
            fileName = scan.name,
            totalSize = scan.size,
            status = TaskStatus.DONE,
            savedUri = scan.uri,
            savedName = scan.name,
            finishedAt = scan.modifiedAt,
            createdAt = if (scan.modifiedAt > 0) scan.modifiedAt else System.currentTimeMillis(),
        )
        t.downloaded = scan.size
        return t
    }
}
