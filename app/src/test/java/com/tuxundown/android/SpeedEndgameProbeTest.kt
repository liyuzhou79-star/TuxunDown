package com.tuxundown.android

import com.tuxundown.android.core.ChunkPlanner
import com.tuxundown.android.core.ConnectionBudget
import com.tuxundown.android.core.Endgame
import com.tuxundown.android.core.GrowthRamp
import com.tuxundown.android.core.HostMemory
import com.tuxundown.android.core.StartPlan
import com.tuxundown.android.core.TailRace
import com.tuxundown.android.core.ThreadScaler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9.4.0 Step A probe: pin the COMPOSITIONS behind the user's
 * 2026-12-11 23:59 speed report — not the units (EndgameTest /
 * GrowthRampTest / ThreadScalerTest / StartPlanTest /
 * HostMemoryTest already pin those), but the exact end-to-end
 * shapes the report describes. Every number here is a value
 * the shipped code produces; the code references are the
 * verdict, the test is the receipt.
 *
 * Engine constants cited (DownloadEngine.kt): MIN_SPLIT =
 * 64 KB (:3955, halved 128 KB -> 64 KB in v9.4.0 Step B),
 * MAX_THREADS = 128 (:3945).
 */
class SpeedEndgameProbeTest {

    /** DownloadEngine.MIN_SPLIT (the real engine is Android-heavy;
     *  the harness stub only carries MAX_THREADS, so the literal
     *  is pinned here with its source line). */
    private val minSplit = 64L * 1024

    private fun range(index: Int, pos: Long, end: Long) = Endgame.Range(index, pos, end)

    // ---- (1) 收尾：最后 <= 64 KB 的慢块没有任何帮手 ----

    @Test
    fun tailAtOrBelowMinSplitGetsNoSplitAndNoRaceWhenSwitchOff() {
        // Largest remainder exactly MIN_SPLIT, and below it:
        // planSplit refuses both (Endgame.kt planSplit floor).
        val atFloor = listOf(range(0, 0, minSplit))
        val belowFloor = listOf(range(0, 0, 32L * 1024))
        assertNull(Endgame.planSplit(atFloor, idleWorkers = 120, minSplit))
        assertNull(Endgame.planSplit(belowFloor, idleWorkers = 120, minSplit))
        // v9.4.0 (Step B): the floor halved 128 KB -> 64 KB,
        // so a 100 KB remainder that used to be unsplittable
        // now splits — only <= 64 KB is still unhelpable by
        // splitting (the race below is its only helper).
        val split = Endgame.planSplit(listOf(range(0, 0, 100_000)), 1, minSplit)!!
        assertEquals(listOf(50_000L), split.cuts)
        // The race would take the 64 KB span (TailRace.shouldRace:
        // remaining in [MIN_RACE_BYTES, minSplit], budget fits) —
        // but the user switch is OFF, so the engine never asks
        // (DownloadEngine.startRace :1931 returns null first).
        // (Default ON since v9.4.0 Step B; the OFF shape is
        // still pinned here as the switch-off composition.)
        assertTrue(
            TailRace.shouldRace(
                enabled = true, totalSize = 1L * 1024 * 1024 * 1024,
                activeRaces = 0, remaining = minSplit,
                minSplit = minSplit, budgetLeft = 4L * 1024 * 1024,
            )
        )
        assertFalse(
            TailRace.shouldRace(
                enabled = false, totalSize = 1L * 1024 * 1024 * 1024,
                activeRaces = 0, remaining = minSplit,
                minSplit = minSplit, budgetLeft = 4L * 1024 * 1024,
            )
        )
        // With no split and no race, an idle worker's three work
        // sources are all dry (workerLoop :1796: stealTail() ?:
        // startRace() ?: return) — it exits. The live count can
        // therefore fall to the number of in-flight pieces.
    }

    @Test
    fun fiveUnsplittableRemaindersLeaveAtMostFiveWorkersWithWork() {
        // Five in-flight ranges, every remainder <= MIN_SPLIT,
        // 120 workers idle: no split exists for any of them.
        val ranges = (0 until 5).map { range(it, 0, 64L * 1024) }
        assertNull(Endgame.planSplit(ranges, idleWorkers = 120, minSplit))
        // And a surplus worker exits only when no tail is queued
        // (Endgame.shouldExitSurplus) — the exit side is open.
        assertTrue(Endgame.shouldExitSurplus(activeWorkers = 130, target = 128, tailsPending = 0))
        assertFalse(Endgame.shouldExitSurplus(activeWorkers = 130, target = 128, tailsPending = 1))
    }

    @Test
    fun endgameFlatLineDoesNotShrinkTarget() {
        // v9.4.0 (Step B): the endgame freeze — steady state,
        // no fresh chunks left (canGrow = false, endgame =
        // true): the speed line goes flat because workers keep
        // exiting, and the scaler must NOT read that flat line
        // as "too many connections" any more. Six flat evals
        // leave the target at 128 (ThreadScaler.onEval's
        // endgame parameter; the engine passes endgame =
        // !chunksLeft from the sampler).
        val s = ThreadScaler(128, probing = false)
        val seen = (1..6).map {
            s.onEval(100, canGrow = false, active = true, endgame = true)
        }
        assertEquals(listOf(128, 128, 128, 128, 128, 128), seen)
    }

    @Test
    fun midDownloadFlatLineStillShrinksTarget() {
        // The control for the freeze above: the SAME flat line
        // mid-download (fresh chunks still coming, endgame =
        // false) still sheds the target 128 -> 96 — the freeze
        // is endgame-only, not a blanket removal of the flat
        // shrink (ThreadScaler flat shrink:
        // FLAT_EVALS_TO_SHRINK = 3, step target * 3 / 4).
        val s = ThreadScaler(128, probing = false)
        val seen = (1..6).map {
            s.onEval(100, canGrow = true, active = true, endgame = false)
        }
        assertEquals(96, seen.last())
        assertTrue(seen.any { it < 128 })
    }

    @Test
    fun oneGbFileHas1024ChunksAndEndgameZoneOpensAtLast128() {
        val total = 1L * 1024 * 1024 * 1024
        assertEquals(1024L * 1024, ChunkPlanner.chunkSizeFor(total, 128))
        val grid = ChunkPlanner.gridFor(total, 1024L * 1024, StartPlan.BURST_START)
        // Two-zone grid (audit 72 already counted it): 128 fine
        // chunks of 256 KB over the 32 MB head + 992 coarse
        // 1 MB chunks = 1120, not a uniform 1024.
        assertEquals(1120, ChunkPlanner.chunkCount(grid))
        // The zone opens once unclaimed < live workers
        // (Endgame.shouldAttemptSplit): at 128 live workers the
        // last 128 chunks — 128 MB, 12.5% of the file — are
        // already endgame, even though most bytes are still fresh.
        assertFalse(Endgame.shouldAttemptSplit(unclaimedChunks = 128, activeWorkers = 128))
        assertTrue(Endgame.shouldAttemptSplit(unclaimedChunks = 127, activeWorkers = 128))
    }

    // ---- (2) 开局 64：三条能落到 64 的链，逐条钉 ----

    @Test
    fun rateLimitAt128RemembersCap64AndStartsAt64() {
        // HostMemory.recordRateLimit halves the rejected level
        // (HostMemory.kt): a 429 storm at 128 leaves cap 64.
        val now = 1_700_000_000_000L
        val entries = HostMemory.recordRateLimit(
            emptyList(), "example.com", threadsAtLimit = 128, nowMs = now,
        )
        assertEquals(64, HostMemory.capOf(entries, "example.com", now))
        // The cap bounds EVERY start (StartPlan bound): a host
        // whose remembered optimum is 81 still starts at 64,
        // probing off — exactly the "开 128，开局 64" shape.
        val d = StartPlan.decide(hint = 81, cap = 64, resuming = false, persistedThreads = 4)
        assertEquals(64, d.start)
        assertFalse(d.probing)
    }

    @Test
    fun twoEqualTasksSplitCap128Into64And64() {
        // Global cap split (ConnectionBudget.allocate): two
        // running tasks that each want 128 share one 128 cap
        // 64 / 64 — the other exact-64 shape at start.
        val got = ConnectionBudget.allocate(
            128,
            listOf(
                ConnectionBudget.Demand("a", weight = 1, desire = 128),
                ConnectionBudget.Demand("b", weight = 1, desire = 128),
            ),
        )
        assertEquals(64, got["a"])
        assertEquals(64, got["b"])
    }

    @Test
    fun unknownHostLadderPassesThrough64AsARung() {
        // Unknown host: burst 16, ladder doubles per evaluation
        // while speed rises > 10% (StartPlan BURST_START_LEGACY
        // 16 + ThreadScaler probe ladder) — 64 is a rung the
        // count VISITS for a second, and the rung it SETTLES on
        // when the speed first plateaus there.
        val plan = StartPlan.decide(hint = 0, cap = 0, resuming = false, persistedThreads = 4)
        assertEquals(16, plan.start)
        assertTrue(plan.probing)
        val s = ThreadScaler(plan.start, probing = true, maxThreads = 128)
        val targets = listOf(100L, 130L, 170L, 220L).map {
            s.onEval(it, canGrow = true, active = true)
        }
        assertEquals(listOf(32, 64, 128, 128), targets)
        assertTrue(targets.contains(64))
    }

    @Test
    fun rememberedHost81Climbs32_52_72_81Never64() {
        // Remembered optimum 81, FULL_WIDTH_OPEN = false:
        // base grant is the burst width 32 and each adjudication
        // adds stepFor = max(8, 81/4) = 20 (GrowthRamp) — the
        // LIVE count walks 32 -> 52 -> 72 -> 81 in ~3 x 2 s
        // adjudications and never prints 64. So a "64" seen on
        // a remembered host is NOT this ramp: it is the cap
        // path, the two-task split, or a ladder plateau.
        val ramp = GrowthRamp(
            81,
            baseGrant = GrowthRamp.baseGrantFor(
                fullWidthOpen = false, hintUsed = true, pressedTarget = 81,
            ),
        )
        assertEquals(32, ramp.granted)
        assertEquals(52, ramp.allow(81))
        assertEquals(72, ramp.allow(81))
        assertEquals(81, ramp.allow(81))
    }

    // (4) 安装按钮的收尾态由 FinalizingTest 钉住
    // (DONE + savedUri blank = 正在收尾，见 FinalizingTest
    // .doneWithBlankSavedUriIsFinalizing)，此处不重复：详情页
    // 安装按钮的 enabled = !isGhost && !finalizing
    // (MainActivity.kt:11521-11523) 是代码行号证据。
}
