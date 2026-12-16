package com.tuxundown.android

import com.tuxundown.android.core.SettingsSearch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * QUIC experiment Step 5: the settings search index must
 * cover every control of the old single settings page —
 * 45 main items + 10 sub-items = 55 — plus the 4 new entry
 * rows of the menu restructure （任务卡片显示入口、查看原始码、
 * 开放原始码许可、导出日志） = 59 entries, each pointing at a
 * real page and anchor, and keyword search must land on the
 * item the user named.
 */
class SettingsSearchTest {

    @Test
    fun indexCoversEveryOldControl() {
        assertEquals(59, SettingsSearch.ENTRIES.size)
        val ids = SettingsSearch.ENTRIES.map { it.id }
        assertEquals(ids.size, ids.toSet().size)
        val pages = setOf(
            "download", "network", "notify", "look",
            "cardfields", "storage", "advanced", "about",
        )
        assertTrue(SettingsSearch.ENTRIES.all { it.page in pages })
        assertTrue(SettingsSearch.ENTRIES.all { it.anchor.isNotBlank() })
        assertTrue(SettingsSearch.ENTRIES.all { it.title.isNotBlank() })
    }

    @Test
    fun everyPageHasEntries() {
        val byPage = SettingsSearch.ENTRIES.groupBy { it.page }
        assertEquals(8, byPage["download"]!!.size)
        assertEquals(16, byPage["network"]!!.size)
        assertEquals(7, byPage["notify"]!!.size)
        assertEquals(2, byPage["look"]!!.size)
        assertEquals(6, byPage["cardfields"]!!.size)
        assertEquals(6, byPage["storage"]!!.size)
        assertEquals(8, byPage["advanced"]!!.size)
        assertEquals(6, byPage["about"]!!.size)
    }

    @Test
    fun keywordLandsOnTheNamedItem() {
        fun ids(q: String) = SettingsSearch.search(q).map { it.id }
        assertTrue("speedLimit" in ids("限速"))
        assertTrue("schedOn" in ids("限速"))
        assertTrue("proxy" in ids("代理"))
        assertTrue("proxyPort" in ids("代理 端口"))
        assertEquals(listOf("quic"), ids("quic"))
        assertEquals(listOf("quic"), ids("HTTP3"))
        assertTrue("exportBackup" in ids("备份"))
        assertTrue("importBackup" in ids("备份"))
        assertEquals(listOf("amoled"), ids("深色"))
        assertTrue("autoVerify" in ids("校验"))
        assertTrue("wifiOnly" in ids("wifi"))
        assertTrue("checkUpdate" in ids("检查更新"))
        assertTrue("exportLog" in ids("日志"))
        assertTrue("downloadDir" in ids("保存位置"))
    }

    @Test
    fun quicLivesOnNetworkPageFirst() {
        val quic = SettingsSearch.ENTRIES.first { it.id == "quic" }
        assertEquals("network", quic.page)
        assertEquals("n-quic", quic.anchor)
        val network = SettingsSearch.ENTRIES.filter { it.page == "network" }
        assertEquals("quic", network.first().id)
    }

    @Test
    fun blankAndUnknownQueriesMatchNothing() {
        assertTrue(SettingsSearch.search("").isEmpty())
        assertTrue(SettingsSearch.search("   ").isEmpty())
        assertTrue(SettingsSearch.search("不存在的东西xyz").isEmpty())
    }
}
