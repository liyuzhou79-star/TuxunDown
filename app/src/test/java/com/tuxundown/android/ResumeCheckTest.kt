package com.tuxundown.android

import com.tuxundown.android.core.ResumeCheck
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9.10.0 (stability round 5): the resume revalidation verdict.
 * The three holes this pins shut: a validator-less server used
 * to skip the size check entirely (swapped file = resume dead
 * loop), a 200 answer's size was invisible, and a drifting
 * weak ETag discarded all progress.
 */
class ResumeCheckTest {

    private fun judge(
        storedEtag: String = "",
        storedModified: String = "",
        storedTotal: Long = 1_000_000,
        code: Int = 206,
        newEtag: String = "",
        newModified: String = "",
        contentRangeTotal: Long = 1_000_000,
        contentLength: Long = -1,
    ) = ResumeCheck.judge(
        storedEtag, storedModified, storedTotal, code,
        newEtag, newModified, contentRangeTotal, contentLength,
    )

    @Test
    fun noValidatorsSizeChangedRestarts() {
        // The dead-loop case: no ETag / Last-Modified either
        // time, but the file is a different size now.
        val v = judge(contentRangeTotal = 2_000_000)
        assertTrue(v.restart)
        assertEquals(2_000_000L, v.newTotal)
        assertFalse(v.rangeLostOnRestart)
    }

    @Test
    fun noValidatorsSameSizeKeeps() {
        val v = judge()
        assertFalse(v.restart)
        assertEquals("", v.adoptEtag)
        assertEquals("", v.adoptModified)
    }

    @Test
    fun ok200LengthChangedRestartsAndLosesRange() {
        // Range ignored: no Content-Range, but Content-Length
        // still testifies — and the new file cannot segment.
        val v = judge(
            code = 200, contentRangeTotal = -1, contentLength = 500_000,
        )
        assertTrue(v.restart)
        assertTrue(v.rangeLostOnRestart)
        assertEquals(500_000L, v.newTotal)
    }

    @Test
    fun ok200SameLengthKeepsAndFlipsNothing() {
        // One Range-stripped answer may be a middlebox hiccup;
        // progress is kept and segmentation is not surrendered.
        val v = judge(
            code = 200, contentRangeTotal = -1, contentLength = 1_000_000,
        )
        assertFalse(v.restart)
        assertFalse(v.rangeLostOnRestart)
    }

    @Test
    fun weakEtagDriftKeepsProgress() {
        assertFalse(
            judge(storedEtag = "W/\"a\"", newEtag = "W/\"b\"").restart
        )
        assertFalse(
            judge(storedEtag = "\"a\"", newEtag = "W/\"b\"").restart
        )
        assertFalse(
            judge(storedEtag = "W/\"a\"", newEtag = "\"b\"").restart
        )
    }

    @Test
    fun strongEtagChangeRestarts() {
        val v = judge(storedEtag = "\"a\"", newEtag = "\"b\"")
        assertTrue(v.restart)
        assertFalse(
            judge(storedEtag = "\"a\"", newEtag = "\"a\"").restart
        )
    }

    @Test
    fun lastModifiedChangeRestarts() {
        assertTrue(
            judge(
                storedModified = "Wed, 01 Jan 2025 00:00:00 GMT",
                newModified = "Thu, 02 Jan 2025 00:00:00 GMT",
            ).restart
        )
        // One side missing is no evidence.
        assertFalse(
            judge(newModified = "Thu, 02 Jan 2025 00:00:00 GMT").restart
        )
    }

    @Test
    fun unknownResponseSizeIsNoEvidence() {
        // 206 without a parsable total, 200 without a length:
        // keep, never condemn on absent evidence.
        assertFalse(judge(contentRangeTotal = -1).restart)
        assertFalse(
            judge(code = 200, contentRangeTotal = -1, contentLength = -1)
                .restart
        )
        // Stored total unknown: nothing to compare against.
        assertFalse(
            judge(storedTotal = -1, contentRangeTotal = 5).restart
        )
    }

    @Test
    fun nonSuccessCodesJudgeNothing() {
        for (code in listOf(301, 403, 404, 416, 500)) {
            val v = judge(
                code = code, contentRangeTotal = 2_000_000,
                contentLength = 2_000_000,
            )
            assertFalse("code $code", v.restart)
            assertEquals("", v.adoptEtag)
        }
    }

    @Test
    fun validatorsAdoptedOnlyIntoBlankRecord() {
        val v = judge(
            newEtag = "\"fresh\"",
            newModified = "Thu, 02 Jan 2025 00:00:00 GMT",
        )
        assertFalse(v.restart)
        assertEquals("\"fresh\"", v.adoptEtag)
        assertEquals("Thu, 02 Jan 2025 00:00:00 GMT", v.adoptModified)
        // A stored validator is never overwritten by a keep.
        val v2 = judge(
            storedEtag = "W/\"old\"", newEtag = "W/\"new\"",
            storedModified = "Wed, 01 Jan 2025 00:00:00 GMT",
            newModified = "Wed, 01 Jan 2025 00:00:00 GMT",
        )
        assertFalse(v2.restart)
        assertEquals("", v2.adoptEtag)
        assertEquals("", v2.adoptModified)
    }
}
