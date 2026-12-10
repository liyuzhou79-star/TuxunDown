package com.tuxundown.android.core

/**
 * v9.3.0 Step C: the add dialog's "更多选项" capsule (design
 * card §1) — the pure half. The dialog keeps three fields
 * single-line and folds filename + mirrors + the whole schedule
 * section into one capsule that starts folded every time the
 * dialog opens; this file owns the paste split, the one-line
 * summary and the batch toasts, so each is pinned by unit tests
 * instead of living inline in the Compose code.
 */
object AddDialogCapsule {

    /** A multi-line paste, split at the first line. */
    data class PasteSplit(val first: String, val rest: List<String>)

    /**
     * Split pasted text: null when it is a single link (or
     * blank) — nothing to split. Blank lines do not count.
     */
    fun splitPaste(text: String): PasteSplit? {
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        if (lines.size < 2) return null
        return PasteSplit(first = lines.first(), rest = lines.drop(1))
    }

    /**
     * The mirrors box is single-line now, so its entries can
     * arrive separated by newlines (pasted) or by spaces (a
     * paste whose newlines the field flattened) — split on any
     * whitespace run. URLs never hold a space, so no real mirror
     * is ever cut in half; blank entries drop out.
     */
    fun splitMirrors(text: String): List<String> =
        text.split(Regex("\\s+")).map { it.trim() }.filter { it.isNotBlank() }

    /**
     * The one-line summary on the collapsed capsule (design card
     * §1 摘要规则): the default sentence when all three are
     * empty, else the filled ones joined with " · " — filename
     * as typed, mirrors as a count, schedule as its start.
     */
    fun summary(
        nameText: String,
        mirrorsText: String,
        scheduleMode: Int,
        scheduleMin: Int,
        dailyTimeText: String,
    ): String {
        val parts = mutableListOf<String>()
        val name = nameText.trim()
        if (name.isNotEmpty()) parts.add("文件名：$name")
        val mirrorCount = splitMirrors(mirrorsText).size
        if (mirrorCount > 0) parts.add("镜像 $mirrorCount 个")
        if (scheduleMode == 1) {
            val hm = ScheduleTime.parseHhMm(dailyTimeText)
            parts.add(
                if (hm != null) "每天 %02d:%02d 开始".format(hm.first, hm.second)
                else "每天定时",
            )
        } else if (scheduleMin != 0) {
            parts.add(
                when (scheduleMin) {
                    30 -> "30分钟后开始"
                    60 -> "1小时后开始"
                    180 -> "3小时后开始"
                    else -> "${scheduleMin}分钟后开始"
                },
            )
        }
        if (parts.isEmpty()) return "保存文件名、镜像地址、预约开始（都可不填）"
        return parts.joinToString(" · ")
    }

    /**
     * The shared tail of the batch toasts — the honest suffixes
     * about what did not become a task. The leading phrase
     * differs per entry point (see below); the suffixes never do.
     */
    fun batchSuffixes(dupSkipped: Int, skipped: Int, thunderFailed: Int): String {
        var s = ""
        if (dupSkipped > 0) s += "，跳过了 $dupSkipped 个重复"
        if (skipped > 0) s += "，跳过 $skipped 个（网页资源需单独选）"
        if (thunderFailed > 0) s += "，$thunderFailed 个迅雷链接解不开"
        return s
    }

    /** The existing batch-done toast, verbatim. */
    fun batchDoneToast(created: Int, dupSkipped: Int, skipped: Int, thunderFailed: Int): String =
        "批量完成：新建 $created 个任务" + batchSuffixes(dupSkipped, skipped, thunderFailed)

    /**
     * The paste-batch toast (design card §1): N counts every
     * pasted line, the first line in the field included — it is
     * the batch's size, not the count of tasks already created
     * (the first line still waits for 开始）.
     */
    fun pasteBatchToast(totalLines: Int, dupSkipped: Int, skipped: Int, thunderFailed: Int): String =
        "已批量新建 $totalLines 个任务" + batchSuffixes(dupSkipped, skipped, thunderFailed)
}
