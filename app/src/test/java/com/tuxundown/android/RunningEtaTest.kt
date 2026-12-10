package com.tuxundown.android

import com.tuxundown.android.core.RunningEta
import org.junit.Assert.assertEquals
import org.junit.Test

/** v9.3.0 Step C2 (design card §3): the RUNNING table's 剩余时间 text. */
class RunningEtaTest {

    @Test
    fun etaShownWhenKnown() {
        assertEquals("5 分钟", RunningEta.displayText("5 分钟", 1_000_000L))
        assertEquals("5 分钟", RunningEta.displayText("5 分钟", 0L))
    }

    @Test
    fun blankEtaWithUnknownSizeSaysSo() {
        assertEquals("还不知道大小，没法估算", RunningEta.displayText("", 0L))
        assertEquals("还不知道大小，没法估算", RunningEta.displayText("", -1L))
    }

    @Test
    fun blankEtaWithKnownSizeIsStillComputing() {
        assertEquals("计算中…", RunningEta.displayText("", 1_000_000L))
    }
}
