package com.tuxundown.android.core

/**
 * v9.3.0 Step C2: the RUNNING table's "剩余时间：" display text,
 * extracted pure so the v5.3 (audit round 38) distinction is pinned
 * by test. etaSeconds is -1 both for "speed not sampled yet" and
 * for "size unknown" (every HLS task, every chunked response) — a
 * blanket 计算中… promised a number that can never come for the
 * second kind, while every other surface just hides its ETA there.
 * Say which it is.
 *
 * [eta] is the already-formatted Format.eta(etaSeconds) string
 * (blank when there is no ETA to show); [totalSize] is the task's
 * total size in bytes (<= 0 means the size is unknown).
 */
object RunningEta {

    fun displayText(eta: String, totalSize: Long): String =
        eta.ifBlank {
            if (totalSize <= 0) "还不知道大小，没法估算" else "计算中…"
        }
}
