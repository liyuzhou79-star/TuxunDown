package com.tuxundown.android.core

/**
 * v9.10.0 (stability round 5): the resume revalidation verdict,
 * as a pure policy.
 *
 * Before a paused task splices new bytes onto old ones, the
 * engine asks the server for byte 0 and compares the answer
 * with what the probe recorded — file size and validators
 * (ETag / Last-Modified). Until now that check had three holes,
 * all in the same function:
 *
 * 1. A server that gave NO validators at probe time skipped
 *    the check entirely — size included. If the file was
 *    swapped for a different-sized one while paused, every
 *    chunk then failed the mid-download size binding, the
 *    retry budget ran out, and every manual resume walked
 *    into the same wall: a dead loop whose only exit was
 *    deleting the task. The size alone is evidence enough;
 *    it needs no validator to be worth comparing.
 * 2. A 200 answer (the Range was ignored) carries no
 *    Content-Range, so the size comparison silently read -1
 *    and never fired — even though Content-Length was right
 *    there. A 200's declared length is the same evidence.
 * 3. The ETag comparison was a raw string !=, while the
 *    mid-download binding (DownloadEngine.etagChanged) only
 *    convicts on a strong-vs-strong mismatch — a weak tag
 *    (W/"…") does not testify byte identity (RFC 9110).
 *    Servers that mint a fresh weak tag per response made
 *    every resume discard all progress as "file changed".
 *
 * Rules pinned here:
 * - Only 200 / 206 answers judge anything; any other code is
 *   no verdict (the chunk paths raise their own errors).
 * - Response size: Content-Range total on 206, Content-Length
 *   on 200; unknowable (<= 0) is no evidence, never a verdict.
 * - Changed = strong-ETag mismatch, or Last-Modified present
 *   on both sides and different, or both sizes known and
 *   different. Same-size content swaps on a validator-less
 *   server are undetectable in principle — the user's own
 *   checksum is the guard there, and the help says so.
 * - Validators are ADOPTED when the record has none and the
 *   response offers one, so the next resume can compare more
 *   than size. A stored validator is never overwritten by a
 *   keep verdict (weak-tag drift must not enter the record).
 * - A restart whose answer was 200 also loses Range: the new
 *   file cannot be segmented, so the caller falls back to
 *   single-stream exactly like the probe does. A KEEP verdict
 *   on a 200 flips nothing — one Range-stripped answer may be
 *   a middlebox hiccup, and flipping would throw away real
 *   progress (single-stream restarts from zero); the chunk
 *   paths judge that case as before.
 *
 * Pure — unit-tested (ResumeCheckTest).
 */
object ResumeCheck {

    data class Verdict(
        /** The server file is a different one: discard the
         *  partial state and start the byte ranges over. */
        val restart: Boolean,
        /** Restart AND the answer ignored Range (200): the
         *  new file must go single-stream. */
        val rangeLostOnRestart: Boolean,
        /** Response size when known (> 0), else -1. */
        val newTotal: Long,
        /** Validator to store when the record had none
         *  ("" = adopt nothing). On restart the caller stores
         *  the response validators wholesale, as before. */
        val adoptEtag: String,
        val adoptModified: String,
    )

    private val KEEP = Verdict(
        restart = false,
        rangeLostOnRestart = false,
        newTotal = -1,
        adoptEtag = "",
        adoptModified = "",
    )

    fun judge(
        storedEtag: String,
        storedModified: String,
        storedTotal: Long,
        code: Int,
        newEtag: String,
        newModified: String,
        contentRangeTotal: Long,
        contentLength: Long,
    ): Verdict {
        if (code != 200 && code != 206) return KEEP
        val newTotal = when {
            code == 206 && contentRangeTotal > 0 -> contentRangeTotal
            code == 200 && contentLength > 0 -> contentLength
            else -> -1L
        }
        val changed = strongEtagChanged(storedEtag, newEtag) ||
            (storedModified.isNotBlank() && newModified.isNotBlank() &&
                storedModified != newModified) ||
            (newTotal > 0 && storedTotal > 0 && newTotal != storedTotal)
        if (changed) {
            return Verdict(
                restart = true,
                rangeLostOnRestart = code == 200,
                newTotal = newTotal,
                adoptEtag = "",
                adoptModified = "",
            )
        }
        return Verdict(
            restart = false,
            rangeLostOnRestart = false,
            newTotal = newTotal,
            adoptEtag = if (storedEtag.isBlank()) newEtag else "",
            adoptModified = if (storedModified.isBlank()) newModified else "",
        )
    }

    /** Same rule as DownloadEngine.etagChanged: only a
     *  strong-vs-strong mismatch testifies. Kept local so this
     *  policy stays free of the engine (and its Android deps)
     *  in the unit-test closure; both are pinned by tests. */
    private fun strongEtagChanged(stored: String, current: String): Boolean {
        if (stored.isBlank() || current.isBlank()) return false
        if (stored.startsWith("W/") || current.startsWith("W/")) return false
        return stored != current
    }
}
