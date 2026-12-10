package com.tuxundown.android.core

/**
 * v9.3.0 Step C: the "最佳连接数" short row (design card §3
 * 删旁白). The engine stores the whole sentence on the task
 * ("这个服务器上次的最佳连接数是 N，已直接用它下载，跳过试探。")
 * and old records already carry it, so the display translates
 * it: the capsule shows one short row "最佳连接数：N" and the
 * generic note line shows only what remains of the note. The
 * stored note itself is untouched — no migration, no rewrite of
 * history.
 */
object BestConnNote {

    private val LONG_SENTENCE =
        Regex("这个服务器上次的最佳连接数是\\s*(\\d+)\\s*，已直接用它下载，跳过试探。")
    private val SHORT_ROW = Regex("最佳连接数：\\s*(\\d+)")

    /** The remembered best connection count, or null when the note carries none. */
    fun hintOf(note: String): Int? =
        LONG_SENTENCE.find(note)?.groupValues?.get(1)?.toIntOrNull()
            ?: SHORT_ROW.find(note)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * [note] with the best-connections sentence taken out; any
     * other system note in the same string is left as-is (the
     * engine appends notes, so one record can carry several).
     */
    fun withoutHint(note: String): String {
        var out = LONG_SENTENCE.replace(note, "")
        out = SHORT_ROW.replace(out, "")
        return out.trim().replace(Regex(" {2,}"), " ")
    }
}
