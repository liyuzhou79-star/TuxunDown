package com.tuxundown.android

import com.tuxundown.android.core.BestConnNote
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** v9.3.0 Step C (design card §3 删旁白）: the best-connections short row. */
class BestConnNoteTest {

    private val long =
        "这个服务器上次的最佳连接数是 81，已直接用它下载，跳过试探。"

    @Test
    fun hintOfLongAndShortForms() {
        assertEquals(81, BestConnNote.hintOf(long))
        assertEquals(81, BestConnNote.hintOf("最佳连接数：81"))
    }

    @Test
    fun hintOfNullForOtherNotes() {
        assertNull(BestConnNote.hintOf(""))
        assertNull(
            BestConnNote.hintOf("已开启「仅 WiFi 下载」，当前不在 WiFi 网络，任务已排队等待。"),
        )
        assertNull(
            BestConnNote.hintOf("服务器不支持分片下载（Range），已用单线程下载，无法加速。"),
        )
    }

    @Test
    fun withoutHintRemovesOnlyThatSentence() {
        assertEquals("", BestConnNote.withoutHint(long))
        assertEquals(
            "多源下载：2 个地址一起下同一个文件。",
            BestConnNote.withoutHint("$long 多源下载：2 个地址一起下同一个文件。"),
        )
        val other = "服务器不支持分片下载（Range），已用单线程下载，无法加速。"
        assertEquals(other, BestConnNote.withoutHint(other))
    }
}
