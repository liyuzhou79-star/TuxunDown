package com.tuxundown.android

import com.tuxundown.android.core.Backup
import com.tuxundown.android.core.FailureKind
import com.tuxundown.android.core.TaskRecord
import com.tuxundown.android.core.TaskStatus
import com.tuxundown.android.core.TaskStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.8: full-backup format — round trip + v1.4 legacy compat. */
class BackupTest {

    @Test
    fun buildParseRoundTrip() {
        val task = TaskRecord(
            url = "https://example.com/a.zip",
            fileName = "a.zip",
            status = TaskStatus.PAUSED,
            scheduleDaily = true,
            scheduledAt = 1_700_000_000_000,
        )
        val tasksJson = TaskStore.serialize(listOf(task))
        val settings = JSONObject().put("wifiOnly", true).put("maxConcurrent", 3)
        val text = Backup.build(tasksJson, settings, 1_700_000_000_000)
        val parsed = Backup.parse(text)
        assertNotNull(parsed.tasksJson)
        assertNotNull(parsed.settings)
        assertTrue(parsed.settings!!.getBoolean("wifiOnly"))
        assertEquals(3, parsed.settings.getInt("maxConcurrent"))
        val restored = TaskStore.deserialize(parsed.tasksJson!!)
        assertEquals(1, restored.size)
        assertEquals("a.zip", restored[0].fileName)
        // The v1.8 daily flag survives the round trip.
        assertTrue(restored[0].scheduleDaily)
        assertEquals(1_700_000_000_000, restored[0].scheduledAt)
    }

    @Test
    fun tailRaceEnabledSurvivesBuildParse() {
        // Audit round 68 (G1): the tail-race toggle must be
        // carried in the backup's settings shape verbatim.
        val tasksJson = TaskStore.serialize(
            listOf(TaskRecord(url = "https://example.com/d.bin", fileName = "d.bin"))
        )
        val settings = JSONObject().put("tailRaceEnabled", true)
        val parsed = Backup.parse(Backup.build(tasksJson, settings, 1_700_000_000_000))
        assertNotNull(parsed.settings)
        assertTrue(parsed.settings!!.getBoolean("tailRaceEnabled"))
    }

    @Test
    fun all46SettingsKeysSurviveBuildParse() {
        // Audit round 75 (Step A): the settings matrix — every
        // key DownloadCenter.settingsSnapshotJson writes (46,
        // verified against the code at v9.1.0 Step A) must ride
        // BOTH backup shapes verbatim. Values are deliberately
        // non-default, so a key dropped by the seam shows up
        // instead of silently reading back as a default. The
        // snapshot/apply seam itself needs Android prefs and
        // cannot run here; this pins the Backup seam, which is
        // the part a future "don't back up X" change could
        // break without touching DownloadCenter.
        val tasksJson = TaskStore.serialize(
            listOf(TaskRecord(url = "https://example.com/d.bin", fileName = "d.bin"))
        )
        val settings = JSONObject()
            .put("wifiOnly", true)
            .put("chargeOnlyDownload", true)
            .put("keepCpuAwake", false)
            .put("speedLimitKBps", 1024)
            .put("speedSchedEnabled", true)
            .put("speedSchedStartMin", 1380)
            .put("speedSchedEndMin", 420)
            .put("speedSchedLimitKBps", 512)
            .put("maxConcurrent", 3)
            .put("globalConnectionCap", 128)
            .put("autoRetryCount", 2)
            .put("trafficThresholdMB", 100)
            .put("dualChannel", true)
            .put("tailRaceEnabled", true)
            .put("userAgent", "TestAgent/1.0")
            .put("amoledBlack", true)
            .put("completeVibrate", false)
            .put("completeSound", true)
            .put("notifyQuietEnabled", true)
            .put("notifyQuietStartMin", 1380)
            .put("notifyQuietEndMin", 420)
            .put("autoInstallApk", true)
            .put("autoOpenFile", true)
            .put("autoVerifyHash", false)
            .put("autoReadChecksumFile", true)
            .put("autoExtractZip", true)
            .put("bootResume", true)
            .put("sortSubfolders", true)
            .put("archiveAfterDays", 30)
            .put("detailsExpanded", false)
            .put("cardShowAvgSpeed", false)
            .put("cardShowRetryCount", true)
            .put("cardShowCreatedAt", true)
            .put("cardShowHost", false)
            .put("cardShowChunks", true)
            .put("cardShowServerProfile", true)
            .put("sniffHistory", org.json.JSONArray(listOf(
                "https://example.com/a", "https://example.com/b",
            )))
            .put("sniffFilterKind", "zip")
            .put("sniffFilterMinMB", 10)
            .put("taskGroupBySite", true)
            .put("collapsedSites", org.json.JSONArray(listOf("example.com")))
            .put("proxyEnabled", true)
            .put("proxyType", 1)
            .put("proxyHost", "127.0.0.1")
            .put("proxyPort", 8080)
            .put("proxyUser", "user")
        assertEquals(46, settings.length())
        // The collapse_* namespace must never collide with a
        // snapshot key: expanded/collapsed is per-device chrome
        // that deliberately stays out of backups, so a shared
        // name would silently smuggle one into the other.
        val collapseKeys = com.tuxundown.android.core.CollapseSections.ALL
            .map { com.tuxundown.android.core.CollapseSections.prefKey(it) }
        for (k in collapseKeys) assertFalse(settings.has(k))
        for (text in listOf(
            Backup.build(tasksJson, settings, 1_700_000_000_000),
            Backup.buildMigration(tasksJson, settings, null, null, 1_700_000_000_000),
        )) {
            val s = Backup.parse(text).settings
            assertNotNull(s)
            assertEquals(46, s!!.length())
            assertTrue(s.getBoolean("wifiOnly"))
            assertTrue(s.getBoolean("chargeOnlyDownload"))
            assertFalse(s.getBoolean("keepCpuAwake"))
            assertEquals(1024, s.getInt("speedLimitKBps"))
            assertTrue(s.getBoolean("speedSchedEnabled"))
            assertEquals(1380, s.getInt("speedSchedStartMin"))
            assertEquals(420, s.getInt("speedSchedEndMin"))
            assertEquals(512, s.getInt("speedSchedLimitKBps"))
            assertEquals(3, s.getInt("maxConcurrent"))
            assertEquals(128, s.getInt("globalConnectionCap"))
            assertEquals(2, s.getInt("autoRetryCount"))
            assertEquals(100, s.getInt("trafficThresholdMB"))
            assertTrue(s.getBoolean("dualChannel"))
            assertTrue(s.getBoolean("tailRaceEnabled"))
            assertEquals("TestAgent/1.0", s.getString("userAgent"))
            assertTrue(s.getBoolean("amoledBlack"))
            assertFalse(s.getBoolean("completeVibrate"))
            assertTrue(s.getBoolean("completeSound"))
            assertTrue(s.getBoolean("notifyQuietEnabled"))
            assertEquals(1380, s.getInt("notifyQuietStartMin"))
            assertEquals(420, s.getInt("notifyQuietEndMin"))
            assertTrue(s.getBoolean("autoInstallApk"))
            assertTrue(s.getBoolean("autoOpenFile"))
            assertFalse(s.getBoolean("autoVerifyHash"))
            assertTrue(s.getBoolean("autoReadChecksumFile"))
            assertTrue(s.getBoolean("autoExtractZip"))
            assertTrue(s.getBoolean("bootResume"))
            assertTrue(s.getBoolean("sortSubfolders"))
            assertEquals(30, s.getInt("archiveAfterDays"))
            assertFalse(s.getBoolean("detailsExpanded"))
            assertFalse(s.getBoolean("cardShowAvgSpeed"))
            assertTrue(s.getBoolean("cardShowRetryCount"))
            assertTrue(s.getBoolean("cardShowCreatedAt"))
            assertFalse(s.getBoolean("cardShowHost"))
            assertTrue(s.getBoolean("cardShowChunks"))
            assertTrue(s.getBoolean("cardShowServerProfile"))
            assertEquals(2, s.getJSONArray("sniffHistory").length())
            assertEquals("https://example.com/b", s.getJSONArray("sniffHistory").getString(1))
            assertEquals("zip", s.getString("sniffFilterKind"))
            assertEquals(10, s.getInt("sniffFilterMinMB"))
            assertTrue(s.getBoolean("taskGroupBySite"))
            assertEquals(1, s.getJSONArray("collapsedSites").length())
            assertEquals("example.com", s.getJSONArray("collapsedSites").getString(0))
            assertTrue(s.getBoolean("proxyEnabled"))
            assertEquals(1, s.getInt("proxyType"))
            assertEquals("127.0.0.1", s.getString("proxyHost"))
            assertEquals(8080, s.getInt("proxyPort"))
            assertEquals("user", s.getString("proxyUser"))
            // The deliberate exclusions must not appear: proxy
            // password (credential), SAF folder, guide/clipboard
            // markers, speed-test history, collapse_* chrome.
            assertFalse(s.has("proxyPass"))
            assertFalse(s.has("downloadDirUri"))
            assertFalse(s.has("downloadDirName"))
            assertFalse(s.has("guideSeenVersion"))
            assertFalse(s.has("clipboardPrompted"))
            assertFalse(s.has("speedHistory"))
            for (k in collapseKeys) assertFalse(s.has(k))
        }
    }

    @Test
    fun legacyV14ArrayStillImports() {
        val tasksJson = TaskStore.serialize(
            listOf(TaskRecord(url = "https://example.com/b.bin", fileName = "b.bin"))
        )
        val parsed = Backup.parse(tasksJson)
        assertNotNull(parsed.tasksJson)
        assertNull(parsed.settings)
        assertEquals(1, TaskStore.deserialize(parsed.tasksJson!!).size)
    }

    @Test
    fun failureKindSurvivesEveryBackupShape() {
        // v5.0 (audit round 35): the v4.5 verdict field must
        // round-trip through BOTH backup shapes (v1 object and
        // v2 migration pack), not just through TaskStore alone.
        val task = TaskRecord(
            url = "https://example.com/c.bin",
            fileName = "c.bin",
            status = TaskStatus.FAILED,
        ).apply {
            failureKind = FailureKind.HTTP_GONE
            failureHttpCode = 410
        }
        val tasksJson = TaskStore.serialize(listOf(task))
        val settings = JSONObject()
        for (text in listOf(
            Backup.build(tasksJson, settings, 1_700_000_000_000),
            Backup.buildMigration(tasksJson, settings, null, null, 1_700_000_000_000),
        )) {
            val restored = TaskStore.deserialize(Backup.parse(text).tasksJson!!).single()
            assertEquals(FailureKind.HTTP_GONE, restored.failureKind)
            assertEquals(410, restored.failureHttpCode)
        }
    }

    @Test
    fun failureKindMissingInOldShapesDefaultsSafely() {
        // A pre-v4.5 record (no failureKind field at all),
        // carried by the bare v1.4 array shape: the field must
        // come back as the safe UNKNOWN default, never a crash
        // and never a guessed verdict.
        val oldJson = """[{"id":"old1","url":"https://e.com/f","status":"FAILED"}]"""
        val parsed = Backup.parse(oldJson)
        assertNotNull(parsed.tasksJson)
        val restored = TaskStore.deserialize(parsed.tasksJson!!).single()
        assertEquals(FailureKind.UNKNOWN, restored.failureKind)
        assertEquals(0, restored.failureHttpCode)
    }

    @Test
    fun garbageYieldsEmptyParsed() {
        assertNull(Backup.parse("not json at all").tasksJson)
        assertNull(Backup.parse("[broken").tasksJson)
        assertNull(Backup.parse("{}").tasksJson)
        assertNull(Backup.parse("{}").settings)
    }
}
