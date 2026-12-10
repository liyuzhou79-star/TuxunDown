package com.tuxundown.android

import com.tuxundown.android.core.RealPath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v9.3.0 Step C (design card §4): the real-path rules. */
class RealPathTest {

    // ---- public Download folder ----

    @Test
    fun publicRootAndSubfolder() {
        assertEquals(
            "/storage/emulated/0/Download/a.mp4",
            RealPath.publicPath("Download/", "a.mp4"),
        )
        assertEquals(
            "/storage/emulated/0/Download/视频/x.mp4",
            RealPath.publicPath("Download/视频/", "x.mp4"),
        )
        assertEquals(
            "/storage/emulated/0/Download/a.mp4",
            RealPath.publicPath(null, "a.mp4"),
        )
        assertEquals(
            "/storage/emulated/0/Download/a.mp4",
            RealPath.publicPath("Download", "a.mp4"),
        )
    }

    // ---- SAF document ids ----

    @Test
    fun docIdsDecoded() {
        assertEquals(
            "primary:Download",
            RealPath.docIdOfTreeUri(
                "content://com.android.externalstorage.documents/tree/primary%3ADownload",
            ),
        )
        assertEquals(
            "primary:Download/视频/x.mp4",
            RealPath.docIdOfDocumentUri(
                "content://com.android.externalstorage.documents/document/" +
                    "primary%3ADownload%2F%E8%A7%86%E9%A2%91%2Fx.mp4",
            ),
        )
        assertNull(
            RealPath.docIdOfDocumentUri("content://media/external/downloads/123"),
        )
        assertNull(RealPath.docIdOfTreeUri(""))
    }

    @Test
    fun percentDecodeKeepsPlusAndUtf8() {
        assertEquals("a/b c+d", RealPath.percentDecode("a%2Fb%20c+d"))
        assertEquals("abc", RealPath.percentDecode("abc"))
        assertEquals("100%", RealPath.percentDecode("100%"))
        assertEquals("视频", RealPath.percentDecode("%E8%A7%86%E9%A2%91"))
    }

    @Test
    fun safRealPathOnlyForPrimaryVolume() {
        assertEquals(
            "/storage/emulated/0/Download/视频/x.mp4",
            RealPath.safRealPath("primary:Download/视频/x.mp4"),
        )
        // Any other volume: no path is stated, never invented.
        assertNull(RealPath.safRealPath("1234-5678:Download/x.mp4"))
        assertNull(RealPath.safRealPath(null))
        assertNull(RealPath.safRealPath(""))
        assertNull(RealPath.safRealPath("primary:"))
    }

    @Test
    fun safRelativePathNeedsTheSameTree() {
        assertEquals(
            "子文件夹/x.mp4",
            RealPath.safRelativePath("primary:Download", "primary:Download/子文件夹/x.mp4"),
        )
        assertNull(
            RealPath.safRelativePath("primary:Download", "primary:Other/x.mp4"),
        )
        assertNull(RealPath.safRelativePath(null, "primary:Download/x.mp4"))
        assertEquals("", RealPath.safRelativePath("primary:Download", "primary:Download"))
    }

    // ---- the task row ----

    @Test
    fun taskPathPublic() {
        assertEquals(
            "/storage/emulated/0/Download/视频/x.mp4",
            RealPath.taskPath(
                customDir = false, customName = "",
                treeDocId = null, fileDocId = null,
                mediaRelativePath = "Download/视频/", fileName = "x.mp4",
            ),
        )
    }

    @Test
    fun taskPathSafRealWhenProven() {
        assertEquals(
            "/storage/emulated/0/Download/子文件夹/x.mp4",
            RealPath.taskPath(
                customDir = true, customName = "Download",
                treeDocId = "primary:Download",
                fileDocId = "primary:Download/子文件夹/x.mp4",
                mediaRelativePath = null, fileName = "x.mp4",
            ),
        )
    }

    @Test
    fun taskPathSafFallsBackToCustomFolderForm() {
        assertEquals(
            "自定义文件夹：U盘/子文件夹/x.mp4",
            RealPath.taskPath(
                customDir = true, customName = "U盘",
                treeDocId = "1234-5678:Download",
                fileDocId = "1234-5678:Download/子文件夹/x.mp4",
                mediaRelativePath = null, fileName = "x.mp4",
            ),
        )
        assertEquals(
            "自定义文件夹：Download",
            RealPath.taskPath(
                customDir = true, customName = "Download",
                treeDocId = "primary:Download", fileDocId = null,
                mediaRelativePath = null, fileName = "x.mp4",
            ),
        )
    }

    // ---- the directory label ----

    @Test
    fun directoryPath() {
        assertEquals(
            "/storage/emulated/0/Download/",
            RealPath.directoryPath(false, "", null),
        )
        assertEquals(
            "/storage/emulated/0/Download/",
            RealPath.directoryPath(true, "Download", "primary:Download"),
        )
        assertEquals(
            "自定义文件夹：U盘",
            RealPath.directoryPath(true, "U盘", "1234-5678:Download"),
        )
    }

    // ---- middle ellipsis ----

    @Test
    fun middleEllipsisKeepsHeadAndTail() {
        val short = "/storage/emulated/0/Download/视频/x.mp4"
        assertEquals(short, RealPath.middleEllipsis(short))
        val long = "/storage/emulated/0/Download/" +
            "很长的文件夹名/".repeat(12) + "xxx.mp4"
        assertTrue(long.length > 120)
        val cut = RealPath.middleEllipsis(long)
        assertTrue(cut.length <= 120)
        assertTrue(cut.startsWith("/storage/emulated/0/Download/"))
        assertTrue(cut.endsWith("很长的文件夹名/xxx.mp4"))
        assertTrue("…" in cut)
    }

    @Test
    fun middleEllipsisKeepsALongFileName() {
        val longName = "a".repeat(200) + ".mp4"
        val cut = RealPath.middleEllipsis("/storage/emulated/0/Download/$longName")
        assertTrue(cut.startsWith("/storage/emulated/0/Download/"))
        assertTrue(cut.endsWith(".mp4"))
        assertTrue(cut.length <= 120)
    }
}
