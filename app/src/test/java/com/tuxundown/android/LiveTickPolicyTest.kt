package com.tuxundown.android

import com.tuxundown.android.core.Checksum
import com.tuxundown.android.core.LiveTickPolicy
import com.tuxundown.android.core.TaskRecord
import com.tuxundown.android.core.TaskStatus
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v7.6 (audit round 61, Step B-1/B-5): the UI live tick's
 * grade decision and per-card tick policy. The grade is
 * what stops the foreground 1 s spin in static scenes; the
 * live set is what keeps the fields that truly move per
 * second (sampler values, the finalizing flip, checksum
 * progress) on the 1 s beat.
 */
class LiveTickPolicyTest {

    private fun task(status: TaskStatus) =
        TaskRecord(url = "https://a.com/f.zip", status = status)

    private fun finishedDone() = task(TaskStatus.DONE).apply {
        savedUri = "content://downloads/f.zip"
    }

    @Test
    fun emptyAndStaticScenesAreIdle() {
        assertEquals(LiveTickPolicy.Grade.IDLE, LiveTickPolicy.grade(emptyList()))
        assertEquals(
            LiveTickPolicy.Grade.IDLE,
            LiveTickPolicy.grade(
                listOf(task(TaskStatus.PAUSED), finishedDone(), task(TaskStatus.FAILED)),
            ),
        )
    }

    @Test
    fun queuedOnlyIsSlow() {
        assertEquals(
            LiveTickPolicy.Grade.SLOW,
            LiveTickPolicy.grade(listOf(task(TaskStatus.PAUSED), task(TaskStatus.QUEUED))),
        )
    }

    @Test
    fun runningIsFast() {
        assertEquals(
            LiveTickPolicy.Grade.FAST,
            LiveTickPolicy.grade(listOf(task(TaskStatus.QUEUED), task(TaskStatus.RUNNING))),
        )
    }

    @Test
    fun finalizingDoneIsFastSoTheFlipIsPrompt() {
        // DONE with savedUri still blank is the finalize
        // window — its flip to finished must land per second.
        assertEquals(
            LiveTickPolicy.Grade.FAST,
            LiveTickPolicy.grade(listOf(task(TaskStatus.DONE))),
        )
    }

    @Test
    fun verifyingTaskIsFastSoChecksumProgressMoves() {
        val verifying = finishedDone().apply {
            checksumState = Checksum.STATE_VERIFYING
        }
        assertEquals(
            LiveTickPolicy.Grade.FAST,
            LiveTickPolicy.grade(listOf(verifying)),
        )
    }

    @Test
    fun delayMapping() {
        assertEquals(1_000L, LiveTickPolicy.delayMs(LiveTickPolicy.Grade.FAST))
        assertEquals(5_000L, LiveTickPolicy.delayMs(LiveTickPolicy.Grade.SLOW))
        assertEquals(0L, LiveTickPolicy.delayMs(LiveTickPolicy.Grade.IDLE))
    }

    @Test
    fun cardTickOnlyFlowsToLiveCards() {
        val tick = 42
        assertEquals(tick, LiveTickPolicy.cardTick(task(TaskStatus.RUNNING), tick))
        assertEquals(tick, LiveTickPolicy.cardTick(task(TaskStatus.DONE), tick)) // finalizing
        val verifying = finishedDone().apply {
            checksumState = Checksum.STATE_VERIFYING
        }
        assertEquals(tick, LiveTickPolicy.cardTick(verifying, tick))
        assertEquals(0, LiveTickPolicy.cardTick(task(TaskStatus.PAUSED), tick))
        assertEquals(0, LiveTickPolicy.cardTick(task(TaskStatus.QUEUED), tick))
        assertEquals(0, LiveTickPolicy.cardTick(task(TaskStatus.FAILED), tick))
        assertEquals(0, LiveTickPolicy.cardTick(finishedDone(), tick))
    }

    // ---- v8.8.0 Step A: the parked loop's wake signal ----
    //
    // The regression: the v7.6 loop parked (suspended, no
    // tick) while the grade was IDLE and its only wake was
    // ON_START, so a download started from a parked loop
    // left its card frozen for up to 30 s — the sampler was
    // already publishing, only the recomposition was missing
    // — and only a tab switch showed live numbers. The fix
    // is the wake signal: every transition into a live grade
    // pokes it, and the parked wait resumes at once.

    @Test
    fun gradeFlipsToFastWhenATaskStarts() {
        // The policy half of the regression: a task going
        // QUEUED -> RUNNING must flip the grade SLOW -> FAST,
        // so a loop re-judging on a wake starts the 1 s beat
        // immediately instead of waiting out the 30 s backstop.
        val t = task(TaskStatus.QUEUED)
        assertEquals(LiveTickPolicy.Grade.SLOW, LiveTickPolicy.grade(listOf(t)))
        t.status = TaskStatus.RUNNING
        assertEquals(LiveTickPolicy.Grade.FAST, LiveTickPolicy.grade(listOf(t)))
    }

    @Test
    fun pokeWakesParkedWaiterImmediately() = runBlocking {
        // A waiter parked in the IDLE suspend must resume on
        // a poke, not at the 30 s backstop — this is what
        // unfreezes a card whose task just went live.
        val waiter = async { LiveTickPolicy.awaitWake() }
        delay(100)
        assertFalse(
            "waiter must still be parked before the poke",
            waiter.isCompleted,
        )
        LiveTickPolicy.poke()
        withTimeoutOrNull(2_000) { waiter.await() }
        assertTrue("poke must wake the parked waiter at once", waiter.isCompleted)
    }

    @Test
    fun parkedWaiterStaysParkedWithoutPoke() = runBlocking {
        // The other half: with no live transition and no poke,
        // the parked wait must NOT wake on its own — the IDLE
        // suspension (zero wakeups while static) still holds.
        // Drain any wake an earlier test may have left buffered
        // first, so this test measures only its own silence.
        withTimeoutOrNull(50) { LiveTickPolicy.awaitWake() }
        val waiter = async { LiveTickPolicy.awaitWake() }
        delay(300)
        assertFalse(
            "no poke, no wake: the parked wait must stay suspended",
            waiter.isCompleted,
        )
        waiter.cancel()
    }

    @Test
    fun pokeIsConflatedToOneWake() = runBlocking {
        // Two pokes back to back buffer a single wake: the next
        // park consumes one immediate re-grade, and a second
        // wait parks again instead of spinning on a stale wake.
        withTimeoutOrNull(50) { LiveTickPolicy.awaitWake() }
        LiveTickPolicy.poke()
        LiveTickPolicy.poke()
        withTimeoutOrNull(2_000) { LiveTickPolicy.awaitWake() }
        val second = async { LiveTickPolicy.awaitWake() }
        delay(300)
        assertFalse(
            "second wait must park: pokes conflate to one wake",
            second.isCompleted,
        )
        second.cancel()
    }

    // ---- v9.5.0: poke means "refresh now" ----
    //
    // The regression (user report): buttons that only mutate
    // the record + toast (delete, priority/limit chips,
    // archive restore, pause a queued task) showed no change
    // until a page switch forced a recomposition. Two halves:
    // TaskStore.save/saveNow now poke on every persisted
    // mutation, and the loop ticks immediately on a wake in
    // IDLE/SLOW instead of only re-judging the grade.

    @Test
    fun wakeTicksImmediatelyInIdleAndSlowButNotFast() {
        assertTrue(LiveTickPolicy.wakeTicksNow(LiveTickPolicy.Grade.IDLE))
        assertTrue(LiveTickPolicy.wakeTicksNow(LiveTickPolicy.Grade.SLOW))
        // FAST keeps its 1 s beat: the sampler pokes via save()
        // every second, ticking on each poke would follow the
        // save rate instead of the beat.
        assertFalse(LiveTickPolicy.wakeTicksNow(LiveTickPolicy.Grade.FAST))
    }

    @Test
    fun staticSceneMutationScenario() {
        // The exact reported scene: only PAUSED/DONE/FAILED on
        // screen (IDLE), user deletes one / flips a chip. The
        // grade stays IDLE after the mutation, so the ONLY
        // thing that can refresh the card is the wake tick —
        // pin that the policy says tick for this grade.
        val tasks = listOf(task(TaskStatus.PAUSED), finishedDone())
        assertEquals(LiveTickPolicy.Grade.IDLE, LiveTickPolicy.grade(tasks))
        assertTrue(
            LiveTickPolicy.wakeTicksNow(LiveTickPolicy.grade(tasks)),
        )
    }

    @Test
    fun queuedOnlyMutationScenario() {
        // QUEUED-only scene (SLOW): pausing/jumping the queued
        // task must not wait out the 5 s beat.
        val tasks = listOf(task(TaskStatus.QUEUED))
        assertEquals(LiveTickPolicy.Grade.SLOW, LiveTickPolicy.grade(tasks))
        assertTrue(
            LiveTickPolicy.wakeTicksNow(LiveTickPolicy.grade(tasks)),
        )
    }
}
