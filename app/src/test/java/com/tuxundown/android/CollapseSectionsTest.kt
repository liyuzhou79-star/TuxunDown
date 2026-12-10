package com.tuxundown.android

import com.tuxundown.android.core.CollapseSections
import com.tuxundown.android.core.CollapseSummaries
import com.tuxundown.android.core.ConnInfo
import com.tuxundown.android.core.DaySeries
import com.tuxundown.android.core.FastestRecords
import com.tuxundown.android.core.HostMemory
import com.tuxundown.android.core.HostStats
import com.tuxundown.android.core.ServerProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v8.8.0 Step C: collapsed-section keys, defaults and summaries. */
class CollapseSectionsTest {

    // ---- keys / defaults ----

    @Test
    fun allKeysHaveCollapsePrefixAndDefaultCollapsed() {
        assertEquals(20, CollapseSections.ALL.size)
        assertEquals(20, CollapseSections.ALL.toSet().size)
        for (key in CollapseSections.ALL) {
            assertTrue(key, CollapseSections.isKnown(key))
            assertEquals("collapse_$key", CollapseSections.prefKey(key))
            assertFalse(key, CollapseSections.defaultExpanded(key))
        }
    }

    @Test
    fun unknownKeyDefaultsCollapsedToo() {
        assertFalse(CollapseSections.isKnown("noSuchSection"))
        assertFalse(CollapseSections.defaultExpanded("noSuchSection"))
        assertEquals("collapse_noSuchSection", CollapseSections.prefKey("noSuchSection"))
    }

    // ---- "更多操作" capsule (v9.3.0 Step C) ----

    @Test
    fun moreActionsSummaryShortAndHashed() {
        assertEquals(
            "连接、服务器、限速、优先级、操作",
            CollapseSummaries.moreActionsSummary(hasHash = false),
        )
        assertEquals(
            "已设校验哈希、服务器、限速、优先级、操作",
            CollapseSummaries.moreActionsSummary(hasHash = true),
        )
    }

    // ---- ellipsize ----

    @Test
    fun ellipsizeShortUnchangedLongTruncated() {
        assertEquals("abc", CollapseSummaries.ellipsize("abc", 10))
        assertEquals("abc", CollapseSummaries.ellipsize("abc", 3))
        assertEquals("ab…", CollapseSummaries.ellipsize("abcdef", 3))
        assertEquals("", CollapseSummaries.ellipsize("abcdef", 0))
        assertEquals("a", CollapseSummaries.ellipsize("abcdef", 1))
    }

    // ---- server profile ----

    private fun resumeRow(value: String) = ServerProfile.Row("断点续传：", value)
    private fun peakRow(n: Int) = ServerProfile.Row("实际峰值连接：", "$n 条")

    @Test
    fun profileSummaryResumePlusPeak() {
        val rows = listOf(
            resumeRow("支持（Range 分片下载，断了能从分片进度接着下）"),
            ServerProfile.Row("服务器声明大小：", "1.5 GB"),
            peakRow(64),
        )
        assertEquals(
            "峰值连接 64",
            CollapseSummaries.profileSummary(rows),
        )
    }

    @Test
    fun profileSummaryNoRangeResume() {
        val rows = listOf(
            resumeRow("没有可用的 Range 分片（这次是单条连接整文件下载）"),
            peakRow(8),
        )
        assertEquals(
            "峰值连接 8",
            CollapseSummaries.profileSummary(rows),
        )
    }

    @Test
    fun profileSummaryPeakOnlyAndEmpty() {
        assertEquals(
            "峰值连接 32",
            CollapseSummaries.profileSummary(listOf(peakRow(32))),
        )
        assertNull(CollapseSummaries.profileSummary(emptyList()))
    }

    @Test
    fun profileSummaryFallsBackToFirstRowShort() {
        val rows = listOf(
            ServerProfile.Row("ETag：", "\"abc12345678901234567890\""),
        )
        val summary = CollapseSummaries.profileSummary(rows)!!
        assertTrue(summary.startsWith("ETag："))
        assertTrue(summary.length <= 32)
    }

    // ---- connection detail / chunk map ----

    @Test
    fun connDetailSummaryCountsAndSumsSpeed() {
        val infos = listOf(
            ConnInfo(chunkIndex = 0, downloaded = 100, total = 1000, speedBps = 1024),
            ConnInfo(chunkIndex = 1, downloaded = 200, total = 1000, speedBps = 2048),
        )
        assertEquals(
            "2 条 · 3.0 KB/秒",
            CollapseSummaries.connDetailSummary(infos),
        )
        assertEquals("", CollapseSummaries.connDetailSummary(emptyList()))
    }

    @Test
    fun chunkMapSummaries() {
        assertEquals(
            "已完成 7/10 块 · 4 条连接",
            CollapseSummaries.chunkMapSummary(7, 10, 4),
        )
        assertEquals(
            "已合并 3/12 段",
            CollapseSummaries.hlsChunkSummary(3, 12),
        )
    }

    @Test
    fun healthSummaryNotStartedRunningAndDone() {
        assertEquals(
            "还没检查，点「开始体检」",
            CollapseSummaries.healthSummary(0, 0, 0, 10, started = false, running = false),
        )
        assertEquals(
            "正在检查…已出 1 项",
            CollapseSummaries.healthSummary(1, 0, 0, 10, started = true, running = true),
        )
        assertEquals(
            "3 项正常",
            CollapseSummaries.healthSummary(3, 0, 0, 3, started = true, running = false),
        )
    }

    @Test
    fun healthSummaryMixedLevelsAndMissingItems() {
        assertEquals(
            "2 项正常 · 1 项注意 · 1 项异常 · 6 项没查成",
            CollapseSummaries.healthSummary(2, 1, 1, 10, started = true, running = false),
        )
    }

    // ---- first-line / self-check ----

    @Test
    fun firstLineSummaryEmptyAndTruncation() {
        assertEquals(
            "还没自检，点「开始自检」",
            CollapseSummaries.firstLineSummary(emptyList()),
        )
        assertEquals(
            "内存档位：旗舰",
            CollapseSummaries.firstLineSummary(listOf("内存档位：" to "旗舰")),
        )
        val long = "x".repeat(40)
        assertEquals(
            "标签：${"x".repeat(23)}…",
            CollapseSummaries.firstLineSummary(listOf("标签：" to long)),
        )
    }

    @Test
    fun selfCheckSummaryCountsRows() {
        assertEquals(
            "还没自检，点「开始自检」",
            CollapseSummaries.selfCheckSummary(emptyList()),
        )
        assertEquals(
            "共 3 项 · 存储可写：正常",
            CollapseSummaries.selfCheckSummary(
                listOf("存储可写：" to "正常", "网络：" to "通", "DNS：" to "通"),
            ),
        )
    }

    // ---- statistics page ----

    @Test
    fun hostMemorySummary() {
        assertEquals("", CollapseSummaries.hostMemorySummary(emptyList()))
        val entries = listOf(
            HostMemory.Entry("a.example", threads = 8, fails = 0, updatedMs = 1, cap = 0),
            HostMemory.Entry("b.example", threads = 16, fails = 0, updatedMs = 1, cap = 4),
        )
        assertEquals(
            "已记住 2 个站 · 最佳连接数最高 16 条 · 1 个站记了限流上限",
            CollapseSummaries.hostMemorySummary(entries),
        )
        val noThreads = listOf(
            HostMemory.Entry("c.example", threads = 0, fails = 0, updatedMs = 1, cap = 0),
        )
        assertEquals("已记住 1 个站", CollapseSummaries.hostMemorySummary(noThreads))
    }

    @Test
    fun weekSummaryAllZeroAndMixed() {
        val empty = (1..7).map { DaySeries.Day("2026-12-0$it", 0) }
        assertEquals(
            "这 7 天还没有下载记录",
            CollapseSummaries.weekSummary(empty),
        )
        val mixed = listOf(
            DaySeries.Day("2026-12-08", 1024 * 1024),
            DaySeries.Day("2026-12-09", 2 * 1024 * 1024),
            DaySeries.Day("2026-12-10", 0),
        )
        assertEquals(
            "本周共 3.0 MB · 有记录 2 天",
            CollapseSummaries.weekSummary(mixed),
        )
    }

    @Test
    fun topHostsAndFastestSummaries() {
        assertEquals("", CollapseSummaries.topHostsSummary(emptyList()))
        assertEquals(
            "第 1 名：dl.example · 5.0 MB · 3 个文件",
            CollapseSummaries.topHostsSummary(
                listOf(HostStats.Entry("dl.example", 5 * 1024 * 1024, 3)),
            ),
        )
        assertEquals("", CollapseSummaries.fastestSummary(emptyList()))
        assertEquals(
            "最快：big.zip · 12.0 MB/秒",
            CollapseSummaries.fastestSummary(
                listOf(FastestRecords.Entry("big.zip", 12 * 1024 * 1024, 0)),
            ),
        )
    }

    // ---- connection compare ----

    @Test
    fun connCompareSummaryBestNoneEmpty() {
        assertEquals("", CollapseSummaries.connCompareSummary(false, null, 0))
        assertEquals(
            "最快档：8 条 · 2.0 MB/秒",
            CollapseSummaries.connCompareSummary(true, 8, 2 * 1024 * 1024),
        )
        assertEquals(
            "各档都没测出速度",
            CollapseSummaries.connCompareSummary(true, null, 0),
        )
    }
}
