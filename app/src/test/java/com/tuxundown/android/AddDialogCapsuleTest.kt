package com.tuxundown.android

import com.tuxundown.android.core.AddDialogCapsule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v9.3.0 Step C (design card §1): the add dialog's capsule — paste split, summary, toasts. */
class AddDialogCapsuleTest {

    // ---- paste split ----

    @Test
    fun splitPasteKeepsFirstLine() {
        val split = AddDialogCapsule.splitPaste(
            "https://a.com/1\nhttps://b.com/2\nhttps://c.com/3",
        )!!
        assertEquals("https://a.com/1", split.first)
        assertEquals(listOf("https://b.com/2", "https://c.com/3"), split.rest)
    }

    @Test
    fun splitPasteSkipsBlanksAndTrims() {
        val split = AddDialogCapsule.splitPaste(
            "  https://a.com/1  \r\n\nhttps://b.com/2\n",
        )!!
        assertEquals("https://a.com/1", split.first)
        assertEquals(listOf("https://b.com/2"), split.rest)
    }

    @Test
    fun splitPasteNullForSingleLine() {
        assertNull(AddDialogCapsule.splitPaste("https://a.com/1"))
        assertNull(AddDialogCapsule.splitPaste("https://a.com/1\n"))
        assertNull(AddDialogCapsule.splitPaste(""))
        assertNull(AddDialogCapsule.splitPaste("   \n  "))
    }

    // ---- mirrors split ----

    @Test
    fun splitMirrorsAcceptsNewlinesOrSpaces() {
        assertEquals(
            listOf("https://m1", "https://m2"),
            AddDialogCapsule.splitMirrors("https://m1\nhttps://m2"),
        )
        assertEquals(
            listOf("https://m1", "https://m2"),
            AddDialogCapsule.splitMirrors("https://m1 https://m2"),
        )
        assertEquals(
            listOf("https://m1"),
            AddDialogCapsule.splitMirrors("  https://m1  \n\n  "),
        )
        assertTrue(AddDialogCapsule.splitMirrors("").isEmpty())
    }

    // ---- summary ----

    @Test
    fun summaryDefaultWhenAllEmpty() {
        assertEquals(
            "保存文件名、镜像地址、预约开始（都可不填）",
            AddDialogCapsule.summary("", "", 0, 0, ""),
        )
    }

    @Test
    fun summaryListsOnlyWhatIsFilled() {
        assertEquals(
            "文件名：movie.mp4",
            AddDialogCapsule.summary("movie.mp4", "", 0, 0, ""),
        )
        assertEquals(
            "镜像 2 个",
            AddDialogCapsule.summary("", "https://m1\nhttps://m2", 0, 0, ""),
        )
        assertEquals(
            "30分钟后开始",
            AddDialogCapsule.summary("", "", 0, 30, ""),
        )
        assertEquals(
            "1小时后开始",
            AddDialogCapsule.summary("", "", 0, 60, ""),
        )
        assertEquals(
            "3小时后开始",
            AddDialogCapsule.summary("", "", 0, 180, ""),
        )
        assertEquals(
            "每天 23:30 开始",
            AddDialogCapsule.summary("", "", 1, 0, "23:30"),
        )
        assertEquals(
            "每天 09:05 开始",
            AddDialogCapsule.summary("", "", 1, 0, "9:5"),
        )
        assertEquals(
            "每天定时",
            AddDialogCapsule.summary("", "", 1, 0, "abc"),
        )
        assertEquals(
            "文件名：a.mp4 · 镜像 3 个 · 30分钟后开始",
            AddDialogCapsule.summary("a.mp4", "m1\nm2\nm3", 0, 30, ""),
        )
    }

    // ---- toasts ----

    @Test
    fun batchToasts() {
        assertEquals(
            "批量完成：新建 3 个任务，跳过了 1 个重复，跳过 2 个（网页资源需单独选），1 个迅雷链接解不开",
            AddDialogCapsule.batchDoneToast(3, 1, 2, 1),
        )
        assertEquals(
            "批量完成：新建 2 个任务",
            AddDialogCapsule.batchDoneToast(2, 0, 0, 0),
        )
        assertEquals(
            "已批量新建 3 个任务",
            AddDialogCapsule.pasteBatchToast(3, 0, 0, 0),
        )
        assertEquals(
            "已批量新建 3 个任务，跳过 1 个（网页资源需单独选）",
            AddDialogCapsule.pasteBatchToast(3, 0, 1, 0),
        )
    }
}
