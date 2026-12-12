package com.tuxundown.android.core

import kotlinx.coroutines.channels.Channel

/**
 * v7.6 (audit round 61, Step B-1/B-5): the UI live tick's
 * activity grade and per-card tick policy — pure decisions,
 * unit-tested; MainActivity only executes them.
 *
 * Before this round the foreground tick incremented every
 * 1 s with NO activity condition: zero tasks, all DONE /
 * PAUSED, a settings page — all ticked, and because DownApp
 * reads the tick at its top level, every tick re-ran the
 * whole screen scope. The engine / service samplers never
 * read this tick (they run on their own threads), so grading
 * it is UI-only and cannot slow a download.
 *
 * The grade (judged on the task list each beat):
 * - FAST (1 s) while any card is LIVE — a RUNNING task, a
 *   task in the finalize window ([Finalizing.isFinalizing]),
 *   or a task whose checksum is being verified right now
 *   ([Checksum.STATE_VERIFYING]). These are the fields that
 *   truly change per second: sampler speed / ETA / bytes,
 *   the finalizing card's flip back to 已完成 the moment
 *   savedUri lands, and the 正在校验…N% progress note the
 *   verifier publishes in place on the record. Keeping them
 *   at 1 s is deliberate — see the field audit in Step B's
 *   report; nothing here is an accepted degradation.
 * - SLOW (5 s) while no card is live but a QUEUED task
 *   exists: queue positions, the 预约 HH:MM 开始 wording and
 *   its flip when the slot arrives, and the pre-check
 *   warning flag all refresh on this beat — none of them
 *   carries per-second information (the schedule wording is
 *   an absolute clock time, not a countdown).
 * - IDLE (no increment at all) when nothing is active:
 *   every remaining card field is a pure function of the
 *   record. PAUSED cards carry NO countdown text at all —
 *   their lines are downloaded bytes / average / peak, all
 *   frozen while paused — so nothing is lost by not ticking
 *   on a beat. v9.5.0 correction: the original v7.6 note
 *   here assumed a user action in this scene "recomposes on
 *   its own" — it does not. Most buttons only mutate the
 *   record and toast; no Compose state is written, so no
 *   recomposition happens and the card kept its old face
 *   until a page switch forced one (the user's report).
 *   The fix is below: every persisted mutation pokes the
 *   wake signal (TaskStore.save/saveNow) and a wake in
 *   IDLE/SLOW ticks immediately (wakeTicksNow).
 *
 * Per-card tick (B-5): only LIVE cards receive the changing
 * tick value; every other card receives a constant, so a
 * 1 s beat no longer recomposes PAUSED / DONE / QUEUED
 * cards whose fields cannot have changed. A status flip on
 * a constant-tick card still redraws: DownApp's top level
 * reads the tick itself and re-runs on every graded beat
 * (and on the ON_START immediate tick), re-deriving the
 * displayed list and each card's parameters — the flip is
 * picked up there, on the grade's beat at the latest.
 */
object LiveTickPolicy {

    enum class Grade { FAST, SLOW, IDLE }

    const val FAST_MS = 1_000L
    const val SLOW_MS = 5_000L

    /** A card whose fields genuinely move while the user
     *  watches: transferring, finalizing, or being verified. */
    fun isLiveCard(task: TaskRecord): Boolean =
        task.status == TaskStatus.RUNNING ||
            Finalizing.isFinalizing(task) ||
            task.checksumState == Checksum.STATE_VERIFYING

    /** The tick grade for the whole task list right now. */
    fun grade(tasks: List<TaskRecord>): Grade {
        var anyQueued = false
        for (t in tasks) {
            if (isLiveCard(t)) return Grade.FAST
            if (t.status == TaskStatus.QUEUED) anyQueued = true
        }
        return if (anyQueued) Grade.SLOW else Grade.IDLE
    }

    /** Beat length for [grade]; IDLE has no beat (0). */
    fun delayMs(grade: Grade): Long = when (grade) {
        Grade.FAST -> FAST_MS
        Grade.SLOW -> SLOW_MS
        Grade.IDLE -> 0L
    }

    /** The liveTick value a card for [task] should receive:
     *  the changing [tick] for live cards, a constant for
     *  every other card (see the class doc). */
    fun cardTick(task: TaskRecord, tick: Int): Int =
        if (isLiveCard(task)) tick else 0

    // v8.8.0 Step A: the parked loop's wake signal — the
    // missing half of the v7.6 grading.
    //
    // The v7.6 loop parks (suspends, no tick) while the grade
    // is IDLE and re-judges it only on a 30 s timeout or an
    // ON_START: nothing else could wake it. A download started
    // while parked — the ordinary case (open the app, start
    // the first download) — left its card frozen for up to
    // 30 s even though the engine sampler was already
    // publishing fresh bytes every second, and only a tab
    // switch (a recomposition from the tab state) showed the
    // live numbers. The sampler was never the problem; the
    // loop simply never heard that a task had gone live.
    //
    // This channel is the loop's single wake source now: the
    // lifecycle observer pokes it on ON_START, the enqueue
    // funnel pokes it when a task (re-)queues, the drain pokes
    // it the moment a task's START commits to RUNNING, and the
    // verifier pokes it when a checksum run starts — every
    // transition into a live grade, from any thread. The
    // channel is CONFLATED (at most one pending wake): a poke
    // while the loop is already beating just sits until the
    // next park, where it is consumed by one immediate
    // re-grade — no wakeup accumulation, no spin. A poke
    // while the app is stopped wakes the stopped wait once;
    // the loop re-checks its gate and waits again, and
    // ON_START pokes again, so no wake is ever lost.
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)

    /** Wake the tick loop's parked wait, from any thread. */
    fun poke() {
        wakeSignal.trySend(Unit)
    }

    /** Suspend until [poke] — the loop's only parked wait. */
    suspend fun awaitWake() {
        wakeSignal.receive()
    }

    /**
     * v9.5.0: what a [poke] means for the tick loop, by the
     * grade it was waiting in. IDLE: the loop is parked with
     * no beat at all, so the wake itself must tick once —
     * before this, a wake only re-judged the grade and, still
     * IDLE, parked again without recomposing, which is why
     * deleting a task or flipping a priority/limit chip in a
     * static scene showed nothing until a page switch. SLOW:
     * the 5 s beat is interruptible for the same reason (a
     * queued task paused/jumped must flip now, not up to 5 s
     * later). FAST: the 1 s beat already bounds staleness and
     * the sampler pokes via save() every second, so a wake
     * must NOT tick early or the tick rate would follow the
     * save rate; the conflated wake is consumed harmlessly
     * at the next park.
     */
    fun wakeTicksNow(grade: Grade): Boolean = grade != Grade.FAST
}
