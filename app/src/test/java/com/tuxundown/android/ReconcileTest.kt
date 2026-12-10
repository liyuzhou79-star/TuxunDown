package com.tuxundown.android

import com.tuxundown.android.core.Reconcile
import com.tuxundown.android.core.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v6.7.0 Step B: reconciliation verdict logic over fake directory data. */
class ReconcileTest {

    private fun rec(id: String, uri: String, name: String, size: Long) =
        Reconcile.RecordSnap(id, uri, name, size)

    private fun scan(uri: String, name: String, size: Long, mod: Long = 1000) =
        Reconcile.ScanEntry(uri, name, size, mod)

    @Test
    fun threeStateSplitGhostExistsUnknown() {
        val records = listOf(
            rec("g", "u-gone", "gone.zip", 10),
            rec("e", "u-live", "live.zip", 20),
            rec("u", "u-unknown", "maybe.zip", 30),
            rec("n", "u-noprobe", "never.zip", 40),
        )
        val probes = mapOf(
            "u-gone" to Reconcile.Probe(Reconcile.Verdict.MISSING),
            "u-live" to Reconcile.Probe(Reconcile.Verdict.EXISTS, "live.zip", 20),
            "u-unknown" to Reconcile.Probe(Reconcile.Verdict.UNKNOWN),
        )
        val r = Reconcile.reconcile(records, probes, emptyList())
        assertEquals(listOf("g"), r.ghosts.map { it.id })
        // UNKNOWN verdict AND a record nobody probed both count
        // as unknown — neither is judged dead.
        assertEquals(2, r.unknownCount)
        assertTrue(r.renames.isEmpty())
    }

    @Test
    fun unknownNeverBecomesGhost() {
        val records = listOf(rec("a", "u1", "a.bin", 5))
        val r = Reconcile.reconcile(
            records,
            mapOf("u1" to Reconcile.Probe(Reconcile.Verdict.UNKNOWN)),
            emptyList(),
        )
        assertTrue(r.ghosts.isEmpty())
        assertEquals(1, r.unknownCount)
    }

    @Test
    fun unclaimedExcludesClaimedScanEntries() {
        val records = listOf(rec("t1", "u1", "a.zip", 10))
        val probes = mapOf("u1" to Reconcile.Probe(Reconcile.Verdict.EXISTS, "a.zip", 10))
        val scans = listOf(
            scan("u1", "a.zip", 10),   // claimed by the record
            scan("u2", "b.zip", 20),   // unclaimed
        )
        val r = Reconcile.reconcile(records, probes, scans)
        assertEquals(listOf("u2"), r.unclaimed.map { it.uri })
    }

    @Test
    fun pairNeedsExactPositiveSizeAndSameExtension() {
        val ghost = rec("g", "u-gone", "movie.mp4", 100)
        val probes = mapOf("u-gone" to Reconcile.Probe(Reconcile.Verdict.MISSING))
        // exact size + same extension (case-insensitive): pairs
        var r = Reconcile.reconcile(
            listOf(ghost), probes, listOf(scan("s1", "renamed.MP4", 100)),
        )
        assertEquals(1, r.pairs.size)
        // different extension: no pair
        r = Reconcile.reconcile(
            listOf(ghost), probes, listOf(scan("s1", "renamed.mkv", 100)),
        )
        assertTrue(r.pairs.isEmpty())
        // different size: no pair
        r = Reconcile.reconcile(
            listOf(ghost), probes, listOf(scan("s1", "renamed.mp4", 101)),
        )
        assertTrue(r.pairs.isEmpty())
    }

    @Test
    fun pairRejectsZeroAndUnknownSizes() {
        val probes = mapOf("u-gone" to Reconcile.Probe(Reconcile.Verdict.MISSING))
        for ((gs, ss) in listOf(0L to 0L, -1L to -1L, 0L to 100L, 100L to -1L)) {
            val ghost = rec("g", "u-gone", "a.zip", gs)
            val r = Reconcile.reconcile(
                listOf(ghost), probes, listOf(scan("s1", "b.zip", ss)),
            )
            assertTrue("size $gs/$ss must not pair", r.pairs.isEmpty())
        }
    }

    @Test
    fun pairListsEveryCandidateWhenAmbiguous() {
        val ghost = rec("g", "u-gone", "a.zip", 50)
        val probes = mapOf("u-gone" to Reconcile.Probe(Reconcile.Verdict.MISSING))
        val r = Reconcile.reconcile(
            listOf(ghost), probes,
            listOf(scan("s1", "x.zip", 50), scan("s2", "y.zip", 50)),
        )
        // Both candidates are leads for the user to decide —
        // nothing is silently picked or dropped.
        assertEquals(setOf("s1", "s2"), r.pairs.map { it.scan.uri }.toSet())
    }

    @Test
    fun renameDetectedOnlyWhenExistsWithDifferentLiveName() {
        val records = listOf(
            rec("r1", "u1", "old.mp4", 10),
            rec("r2", "u2", "same.mp4", 10),
        )
        val probes = mapOf(
            "u1" to Reconcile.Probe(Reconcile.Verdict.EXISTS, "new.mp4", 10),
            "u2" to Reconcile.Probe(Reconcile.Verdict.EXISTS, "same.mp4", 10),
        )
        val r = Reconcile.reconcile(records, probes, emptyList())
        assertEquals(1, r.renames.size)
        assertEquals("r1", r.renames[0].record.id)
        assertEquals("new.mp4", r.renames[0].liveName)
    }

    @Test
    fun adoptedRecordFollowsStepACaliber() {
        val t = Reconcile.buildAdopted(scan("u9", "found.mkv", 777, mod = 4242))
        assertEquals("", t.url)
        assertEquals(TaskStatus.DONE, t.status)
        assertEquals("u9", t.savedUri)
        assertEquals("found.mkv", t.savedName)
        assertEquals("found.mkv", t.fileName)
        assertEquals(777L, t.totalSize)
        assertEquals(777L, t.downloaded)
        assertEquals(4242L, t.finishedAt)
    }

    // ---- v8.8.0 Step B: ".pending-<id>-<name>" leftovers ----

    @Test
    fun pendingNamingRecognition() {
        assertTrue(Reconcile.isPendingLeftover(".pending-1797483774-TuxunGo-3.2.7.apk"))
        assertEquals(
            1797483774L,
            Reconcile.pendingId(".pending-1797483774-TuxunGo-3.2.7.apk"),
        )
        assertEquals(
            "TuxunGo-3.2.7.apk",
            Reconcile.pendingRealName(".pending-1797483774-TuxunGo-3.2.7.apk"),
        )
        assertEquals(1L, Reconcile.pendingId(".pending-1-a"))
        assertEquals("a", Reconcile.pendingRealName(".pending-1-a"))
        for (name in listOf(
            "TuxunGo-3.2.7.apk",
            "x.pending-1-a.apk", // must START with .pending-
            ".pending-abc-a.apk", // id not numeric
            ".pending-123-", // nothing after the id
            ".pending-123", // no real name at all
            ".pending--a.apk", // empty id
            ".pending-", // prefix only
            "a.part",
        )) {
            assertFalse("'$name' is not a .pending leftover", Reconcile.isPendingLeftover(name))
            assertEquals(null, Reconcile.pendingRealName(name))
        }
    }

    @Test
    fun pendingSplitOutOfUnclaimed() {
        val now = 1_000_000L
        val r = Reconcile.reconcile(
            emptyList(), emptyMap(),
            listOf(
                scan("u1", ".pending-1797483774-TuxunGo-3.2.7.apk", 50, mod = now - 120_000),
                scan("u2", "done.apk", 60, mod = now - 120_000),
            ),
            nowMs = now,
        )
        assertEquals(listOf("u1"), r.pending.map { it.uri })
        assertEquals(listOf("u2"), r.unclaimed.map { it.uri })
        assertTrue(r.pendingOwnershipUnverifiable)
        assertFalse(r.isClean)
    }

    @Test
    fun pendingOwnedByActiveDownloadIsNotListed() {
        val now = 1_000_000L
        val active = Reconcile.ActiveDownloads(
            ids = setOf(1797483774L), titles = setOf("Other.apk"),
        )
        val r = Reconcile.reconcile(
            emptyList(), emptyMap(),
            listOf(
                scan("u1", ".pending-1797483774-TuxunGo-3.2.7.apk", 50, mod = now - 120_000),
                scan("u2", ".pending-55-Other.apk", 60, mod = now - 120_000),
                scan("u3", ".pending-66-Third.apk", 70, mod = now - 120_000),
            ),
            activeDownloads = active, nowMs = now,
        )
        // Id match (u1) and title match (u2) are still being
        // written — neither is listed anywhere.
        assertEquals(listOf("u3"), r.pending.map { it.uri })
        assertTrue(r.unclaimed.isEmpty())
    }

    @Test
    fun pendingFreshWithinGraceIsNotListed() {
        val now = 1_000_000L
        val r = Reconcile.reconcile(
            emptyList(), emptyMap(),
            listOf(
                scan("u1", ".pending-1-a.apk", 50, mod = now - 10_000),
                scan("u2", ".pending-2-b.apk", 60, mod = now - 120_000),
                scan("u3", ".pending-3-c.apk", 70, mod = 0),
            ),
            nowMs = now,
        )
        // Fresh (u1) may still be written — hidden. Old (u2)
        // is listed. Unknown age (u3) is listed too: the
        // OrphanGrace caliber is "unknown age is NOT fresh".
        assertEquals(listOf("u2", "u3"), r.pending.map { it.uri })
    }

    @Test
    fun pendingClaimedUriIsNotListed() {
        val records = listOf(rec("t1", "u1", ".pending-9-x.apk", 10))
        val probes = mapOf(
            "u1" to Reconcile.Probe(Reconcile.Verdict.EXISTS, ".pending-9-x.apk", 10),
        )
        val r = Reconcile.reconcile(
            records, probes,
            listOf(scan("u1", ".pending-9-x.apk", 10, mod = 1000)),
            nowMs = 1_000_000L,
        )
        assertTrue(r.pending.isEmpty())
        assertFalse(r.pendingOwnershipUnverifiable)
    }

    @Test
    fun pendingNeverPairsWithGhosts() {
        val ghost = rec("g", "u-gone", "movie.mp4", 100)
        val probes = mapOf("u-gone" to Reconcile.Probe(Reconcile.Verdict.MISSING))
        val r = Reconcile.reconcile(
            listOf(ghost), probes,
            listOf(scan("s1", ".pending-7-movie.mp4", 100, mod = 1000)),
            nowMs = 1_000_000L,
        )
        // A half-finished file is never a "same file" lead
        // for a ghost record — it stays in its own group.
        assertTrue(r.pairs.isEmpty())
        assertEquals(listOf("s1"), r.pending.map { it.uri })
    }

    @Test
    fun pendingFlagFalseWhenNoneListed() {
        val r = Reconcile.reconcile(
            emptyList(), emptyMap(), listOf(scan("u1", "a.zip", 10)),
        )
        assertTrue(r.pending.isEmpty())
        assertFalse(r.pendingOwnershipUnverifiable)
        assertFalse(r.isClean) // unclaimed a.zip, not pending
    }
}
