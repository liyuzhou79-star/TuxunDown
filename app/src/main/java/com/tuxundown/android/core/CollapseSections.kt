package com.tuxundown.android.core

/**
 * v8.8.0 Step C: default-collapsed data blocks.
 *
 * The user said the app shows too much advanced data (server
 * profile, per-connection detail, diagnostics, per-host
 * learning, …) for ordinary use. The data blocks on the task
 * detail card and on the statistics / diagnostics pages now
 * render as one header row (title + a useful one-line summary)
 * and expand on tap; the expanded state is remembered per
 * section in local prefs, never in backups (see
 * [DownloadCenter.isCollapseExpanded] — the keys are
 * deliberately absent from settingsJson / applySettingsJson).
 *
 * Pure: no Android, no prefs access here — the UI and
 * [DownloadCenter] own the storage, this file only owns the
 * key names, the defaults and the summary strings. The design
 * card is hidden/DESIGN-v8.8.0-collapse.md.
 */
object CollapseSections {

    // ---- task detail card ----
    const val TASK_SPEED_CHART = "taskSpeedChart"
    const val TASK_FULL_CHART = "taskFullChart"
    const val TASK_CHUNK_MAP = "taskChunkMap"
    const val TASK_CONN_DETAIL = "taskConnDetail"
    const val TASK_SERVER_PROFILE = "taskServerProfile"
    const val TASK_CONN_BUDGET = "taskConnBudget"
    // v9.3.0 Step C (design card §3): the detail card's
    // "更多操作" capsule — conn detail + server profile +
    // conn budget + speed cap + priority + retry count +
    // best-connections row + the seven action buttons.
    const val TASK_DETAIL_TOOLS = "taskDetailTools"

    // ---- statistics page ----
    const val STATS_HOST_MEMORY = "statsHostMemory"
    const val STATS_WEEK = "statsWeek"
    const val STATS_TOP_HOSTS = "statsTopHosts"
    const val STATS_FASTEST = "statsFastest"

    // ---- diagnostics page ----
    const val DIAG_HEALTH = "diagHealth"
    const val DIAG_MEMORY = "diagMemory"
    const val DIAG_SECURITY = "diagSecurity"
    const val DIAG_STORAGE = "diagStorage"
    const val DIAG_STATUS = "diagStatus"
    const val DIAG_POWER = "diagPower"
    const val DIAG_RESOURCE = "diagResource"
    const val DIAG_SELF_CHECK = "diagSelfCheck"
    const val DIAG_CONN_COMPARE = "diagConnCompare"

    val ALL: List<String> = listOf(
        TASK_SPEED_CHART, TASK_FULL_CHART, TASK_CHUNK_MAP,
        TASK_CONN_DETAIL, TASK_SERVER_PROFILE, TASK_CONN_BUDGET,
        TASK_DETAIL_TOOLS,
        STATS_HOST_MEMORY, STATS_WEEK, STATS_TOP_HOSTS, STATS_FASTEST,
        DIAG_HEALTH, DIAG_MEMORY, DIAG_SECURITY, DIAG_STORAGE,
        DIAG_STATUS, DIAG_POWER, DIAG_RESOURCE, DIAG_SELF_CHECK,
        DIAG_CONN_COMPARE,
    )

    /** The SharedPreferences key for [key]'s expanded state. */
    fun prefKey(key: String): String = "collapse_$key"

    /**
     * Every section defaults to COLLAPSED — including for users
     * upgrading from older builds, who have no `collapse_*`
     * keys at all. Unknown keys collapse too: a typo must hide
     * data, never reveal it.
     */
    fun defaultExpanded(key: String): Boolean = false

    fun isKnown(key: String): Boolean = key in ALL
}

/**
 * The one-line summaries on the collapsed rows. Each function
 * only picks / joins / truncates what its inputs already say —
 * nothing is probed, fetched or newly computed here (the
 * full-chart peak/average reuses FullSpeedHistory.summary's
 * already-computed line at the call site).
 */
object CollapseSummaries {

    /** Cut [text] to [maxChars] characters, marking the cut. */
    fun ellipsize(text: String, maxChars: Int): String {
        if (maxChars <= 0) return ""
        if (text.length <= maxChars) return text
        if (maxChars <= 1) return text.take(maxChars)
        return text.take(maxChars - 1) + "…"
    }

    /**
     * v9.3.0 Step C (design card §3 删旁白): the server-profile
     * summary is just the peak — "峰值连接 85". The resume state
     * is no longer read out here; it still sits in the profile's
     * own rows, nothing is lost. No peak row → the first row,
     * shortened (the old fallback); no rows at all → null.
     */
    fun profileSummary(rows: List<ServerProfile.Row>): String? {
        if (rows.isEmpty()) return null
        rows.firstOrNull { it.label == "实际峰值连接：" }?.let { row ->
            // The value is "N 条" — keep the number only.
            val n = row.value.trim().removeSuffix("条").trim()
            if (n.isNotEmpty()) return "峰值连接 $n"
        }
        val first = rows.first()
        return ellipsize("${first.label}${first.value}", 32)
    }

    /**
     * v9.3.0 Step C (design card §3 删旁白): "N 条 · X/秒" —
     * the "连接" word and the "· 每秒刷新" tail are gone; the
     * count and the summed speed are the whole summary.
     */
    fun connDetailSummary(connInfos: List<ConnInfo>): String {
        if (connInfos.isEmpty()) return ""
        val total = connInfos.sumOf { it.speedBps.coerceAtLeast(0) }
        return "${connInfos.size} 条 · ${Format.speed(total)}"
    }

    /**
     * v9.3.0 Step C (design card §3): the "更多操作" capsule's
     * one-line summary — short by design. Default names the five
     * things inside; a set checksum hash replaces the first
     * segment with "已设校验哈希".
     */
    fun moreActionsSummary(hasHash: Boolean): String {
        val parts = mutableListOf("连接", "服务器", "限速", "优先级", "操作")
        if (hasHash) parts[0] = "已设校验哈希"
        return parts.joinToString("、")
    }

    /** Chunk-map summary; the count row stays visible above it. */
    fun chunkMapSummary(done: Int, total: Int, connections: Int): String =
        "已完成 $done/$total 块 · $connections 条连接"

    /** HLS segment-map summary. */
    fun hlsChunkSummary(done: Int, total: Int): String =
        "已合并 $done/$total 段"

    /**
     * Health-check summary, over plain counts (the caller
     * counts [HealthCheck.Result]s by level — one line each).
     * [total] is the number of items the page lists (proxy /
     * thermal rows may be absent, so it is not a constant).
     * Zero-count levels are omitted — "3 项正常" reads cleaner
     * than "3 项正常 · 0 项注意 · 0 项异常".
     */
    fun healthSummary(
        ok: Int,
        warn: Int,
        bad: Int,
        total: Int,
        started: Boolean,
        running: Boolean,
    ): String {
        if (!started) return "还没检查，点「开始体检」"
        val checked = ok + warn + bad
        if (running) return "正在检查…已出 $checked 项"
        val parts = mutableListOf<String>()
        if (ok > 0) parts.add("$ok 项正常")
        if (warn > 0) parts.add("$warn 项注意")
        if (bad > 0) parts.add("$bad 项异常")
        if (checked < total) parts.add("${total - checked} 项没查成")
        if (parts.isEmpty()) return "共 $checked 项"
        return parts.joinToString(" · ")
    }

    /**
     * The shared summary for the diagnostics snapshot groups
     * （内存档位 / 安全现状 / 存储健康 / 任务状态分布 / 功耗 /
     * 资源） and the self-check results: the first row, values
     * shortened — the first row of each group is its most
     * general fact. Empty input means "not run yet" on the
     * self-check page; the snapshot groups never call this
     * empty (their whole group is absent then).
     */
    fun firstLineSummary(
        lines: List<Pair<String, String>>,
        maxValueChars: Int = 24,
    ): String {
        if (lines.isEmpty()) return "还没自检，点「开始自检」"
        val (label, value) = lines.first()
        return "$label${ellipsize(value, maxValueChars)}"
    }

    /** Self-check results: count + first line. */
    fun selfCheckSummary(lines: List<Pair<String, String>>): String {
        if (lines.isEmpty()) return "还没自检，点「开始自检」"
        return "共 ${lines.size} 项 · ${firstLineSummary(lines)}"
    }

    /** "已记住 N 个站 · 最佳连接数最高 X 条 …". */
    fun hostMemorySummary(entries: List<HostMemory.Entry>): String {
        if (entries.isEmpty()) return ""
        val maxThreads = entries.maxOfOrNull { it.threads } ?: 0
        val capped = entries.count { it.cap > 0 }
        val parts = mutableListOf("已记住 ${entries.size} 个站")
        if (maxThreads > 0) parts.add("最佳连接数最高 $maxThreads 条")
        if (capped > 0) parts.add("$capped 个站记了限流上限")
        return parts.joinToString(" · ")
    }

    /** "本周共 X · 有记录 N 天". */
    fun weekSummary(days: List<DaySeries.Day>): String {
        val total = days.sumOf { it.bytes.coerceAtLeast(0) }
        val withData = days.count { it.bytes > 0 }
        if (total <= 0) return "这 7 天还没有下载记录"
        return "本周共 ${Format.size(total)} · 有记录 $withData 天"
    }

    /** "第 1 名：host · X · N 个文件". */
    fun topHostsSummary(hosts: List<HostStats.Entry>): String {
        val first = hosts.firstOrNull() ?: return ""
        return "第 1 名：${first.host} · ${Format.size(first.bytes)} · ${first.count} 个文件"
    }

    /** "最快：名字 · X/s". */
    fun fastestSummary(entries: List<FastestRecords.Entry>): String {
        val first = entries.firstOrNull() ?: return ""
        return "最快：${first.name} · ${Format.speed(first.peakBps)}"
    }

    /**
     * Connection-compare results: the winning tier, or the
     * honest miss. The caller passes [ConnCompare.bestTier]'s
     * outcome (already computed at the call site) as plain
     * numbers, so this file never imports ConnCompare.
     */
    fun connCompareSummary(
        hasResults: Boolean,
        bestConnections: Int?,
        bestBps: Long,
    ): String {
        if (!hasResults) return ""
        if (bestConnections == null) return "各档都没测出速度"
        return "最快档：$bestConnections 条 · ${Format.speed(bestBps)}"
    }
}
