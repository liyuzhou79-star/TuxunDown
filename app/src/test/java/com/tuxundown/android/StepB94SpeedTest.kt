package com.tuxundown.android

import com.tuxundown.android.core.DownloadEngine
import com.tuxundown.android.core.Finalizing
import com.tuxundown.android.core.HelpTopics
import com.tuxundown.android.core.TaskRecord
import com.tuxundown.android.core.TaskStatus
import com.tuxundown.android.core.TaskStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v9.4.0 Step B: pins the Step B repairs — the 64 KB split
 * floor (the engine constant itself is pinned by EndgameTest
 * under CI; the harness stub mirrors it, so this also pins
 * the stub), the finalize-failure flag's round trip, and the
 * help wording the version promises (tail race default-on,
 * gradual-start 64, install self-check).
 */
class StepB94SpeedTest {

    @Test
    fun minSplitIs64Kb() {
        // DownloadEngine.MIN_SPLIT, real value (DownloadEngine
        // .kt:3955). CI pins the real constant via EndgameTest;
        // the harness stub carries the same value.
        assertEquals(64L * 1024, DownloadEngine.MIN_SPLIT)
    }

    @Test
    fun finalizeFailedRoundTripsThroughStore() {
        val t = TaskRecord(
            url = "https://example.com/app.apk",
            fileName = "app.apk",
            status = TaskStatus.DONE,
            finalizeFailed = true,
        )
        val back = TaskStore.deserialize(TaskStore.serialize(listOf(t)))
        assertEquals(1, back.size)
        assertTrue(back[0].finalizeFailed)
        // ... and a record that never failed still parses
        // false (pre-v9.4.0 records have no key at all).
        val clean = TaskRecord(url = "https://example.com/f.bin")
        assertFalse(clean.finalizeFailed)
        val backClean = TaskStore.deserialize(TaskStore.serialize(listOf(clean)))
        assertFalse(backClean[0].finalizeFailed)
    }

    @Test
    fun finalizeFailedTaskStillReadsAsFinalizing() {
        // The display predicate is unchanged: a DONE record
        // with a blank savedUri is finalizing whether the lane
        // is still running or already failed — the card tells
        // the two apart by the flag, not by a new status.
        val failed = TaskRecord(
            url = "https://example.com/app.apk",
            status = TaskStatus.DONE,
            finalizeFailed = true,
        )
        assertTrue(Finalizing.isFinalizing(failed))
        assertTrue(failed.finalizeFailed)
    }

    @Test
    fun tailRaceHelpSaysDefaultOnWithCost() {
        val topic = HelpTopics.topics.first {
            it.title == "「尾巴双下（实验）」是什么？要不要开？"
        }
        assertTrue(topic.body.contains("默认开着"))
        assertTrue(topic.body.contains("可能多用一点流量"))
        assertFalse(topic.body.contains("默认关着"))
    }

    @Test
    fun connectionHelpStatesGradualStartAndLiveCount() {
        val topic = HelpTopics.topics.first {
            it.title == "连接数开多少合适？「连接数对比实测」怎么用？"
        }
        assertTrue(topic.body.contains("16 条起步"))
        assertTrue(topic.body.contains("实时在跑的连接数"))
        assertTrue(topic.body.contains("忘掉这个站"))
        assertTrue(topic.body.contains("已知限流上限"))
    }

    @Test
    fun installHelpTopicIsPresent() {
        val topic = HelpTopics.topics.first {
            it.title == "点「安装」没反应，先看哪两处？"
        }
        assertTrue(topic.body.contains("正在收尾"))
        assertTrue(topic.body.contains("重试收尾"))
        assertTrue(topic.body.contains("安装未知应用"))
    }
}
