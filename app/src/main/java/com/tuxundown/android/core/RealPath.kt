package com.tuxundown.android.core

/**
 * v9.3.0 Step C: the task's REAL file path for the detail card
 * (design card §4 — "保存位置" shows a real path, never the
 * generic folder label).
 *
 * The facts, by location:
 * - Public Download folder: the MediaStore RELATIVE_PATH the
 *   entry lives in ("Download/" or "Download/<子文件夹>/")
 *   under the primary shared volume's root.
 * - SAF custom folder: the task's document Uri carries its own
 *   document id ("primary:Download/<子文件夹>/xxx.mp4"); only
 *   the primary volume maps to a filesystem path the app may
 *   state. Any other volume has no path this app can vouch for,
 *   so the display falls back to "自定义文件夹：<名>/<相对路径>"
 *   instead of inventing a /storage/... path.
 *
 * Pure: no Context, no ContentResolver — the Android side
 * ([PublicStorage.realLocationPath]) only supplies the inputs
 * (the MediaStore relative path, the Uri texts).
 */
object RealPath {

    /** The physical root of the public Download folder. */
    const val PUBLIC_DOWNLOAD_ROOT = "/storage/emulated/0/Download/"

    /**
     * The real path of a file in the public Download folder, from
     * the MediaStore RELATIVE_PATH the entry lives in. A blank or
     * missing relative path means the Download root itself.
     */
    fun publicPath(relativePath: String?, fileName: String): String {
        val rel = relativePath?.trim()?.trimStart('/') ?: ""
        val base = when {
            rel.isBlank() -> "Download/"
            rel.endsWith("/") -> rel
            else -> "$rel/"
        }
        return "/storage/emulated/0/" + base + fileName
    }

    /**
     * The document id inside a SAF tree Uri text
     * (".../tree/primary%3ADownload"), %-decoded — or null when
     * the text is not a SAF tree Uri.
     */
    fun docIdOfTreeUri(uriText: String): String? = docIdAfter(uriText, "/tree/")

    /**
     * The document id inside a SAF document Uri text
     * (".../document/primary%3ADownload%2Fxxx.mp4"), %-decoded —
     * or null when the text is not a SAF document Uri (a
     * MediaStore Uri has no document id).
     */
    fun docIdOfDocumentUri(uriText: String): String? = docIdAfter(uriText, "/document/")

    private fun docIdAfter(uriText: String, marker: String): String? {
        val idx = uriText.indexOf(marker)
        if (idx < 0) return null
        val raw = uriText.substring(idx + marker.length)
            .substringBefore('?').substringBefore('#')
        if (raw.isBlank()) return null
        return percentDecode(raw)
    }

    /**
     * %-decoding that keeps '+' a plus (java.net.URLDecoder would
     * turn it into a space — a file name may legitimately hold
     * one) and decodes %XX UTF-8 sequences. A stray '%' with no
     * two hex digits after it stays literal.
     */
    fun percentDecode(text: String): String {
        if ('%' !in text) return text
        val bytes = ArrayList<Byte>(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            if (c == '%' && i + 2 < text.length) {
                val hi = text[i + 1].digitToIntOrNull(16)
                val lo = text[i + 2].digitToIntOrNull(16)
                if (hi != null && lo != null) {
                    bytes.add(((hi shl 4) or lo).toByte())
                    i += 3
                    continue
                }
            }
            bytes.addAll(c.toString().toByteArray(Charsets.UTF_8).toList())
            i++
        }
        return String(bytes.toByteArray(), Charsets.UTF_8)
    }

    /**
     * A SAF file's REAL filesystem path, when its document id
     * proves one: only the primary volume maps to a path
     * ("/storage/emulated/0/..."). Any other volume (SD card,
     * USB) returns null — the caller falls back to the
     * "自定义文件夹：<名>/<相对路径>" form instead of inventing one.
     */
    fun safRealPath(fileDocId: String?): String? {
        if (fileDocId.isNullOrBlank()) return null
        val volume = fileDocId.substringBefore(':', "")
        val path = fileDocId.substringAfter(':', "")
        if (volume != "primary" || path.isBlank()) return null
        return "/storage/emulated/0/" + path.trimStart('/')
    }

    /**
     * The file's path relative to its SAF tree root
     * ("子文件夹/xxx.mp4"), or null when the file is not provably
     * under that tree (no tree, or a document id from elsewhere).
     */
    fun safRelativePath(treeDocId: String?, fileDocId: String?): String? {
        if (treeDocId.isNullOrBlank() || fileDocId.isNullOrBlank()) return null
        if (fileDocId == treeDocId) return ""
        val prefix = "$treeDocId/"
        if (!fileDocId.startsWith(prefix)) return null
        return fileDocId.removePrefix(prefix)
    }

    /**
     * The task's display path: the public Download path with
     * subfolders in full, or the SAF tree's real path when the
     * document id proves one, else "自定义文件夹：<名>/<相对路径>".
     * Never invents a /storage/... path.
     */
    fun taskPath(
        customDir: Boolean,
        customName: String,
        treeDocId: String?,
        fileDocId: String?,
        mediaRelativePath: String?,
        fileName: String,
    ): String {
        if (customDir) {
            safRealPath(fileDocId)?.let { return it }
            val rel = safRelativePath(treeDocId, fileDocId)
            return if (customName.isNotBlank()) {
                if (!rel.isNullOrBlank()) "自定义文件夹：$customName/$rel"
                else "自定义文件夹：$customName"
            } else {
                rel ?: "自定义文件夹"
            }
        }
        return publicPath(mediaRelativePath, fileName)
    }

    /**
     * The download DIRECTORY's display path (files page header):
     * the real dir path, never the generic folder label. The
     * bare "自定义文件夹：<名>" form survives only for a
     * non-primary SAF volume, where no real path exists at all.
     */
    fun directoryPath(customDir: Boolean, customName: String, treeDocId: String?): String {
        if (!customDir) return PUBLIC_DOWNLOAD_ROOT
        val real = safRealPath(treeDocId)
        if (real != null) return if (real.endsWith("/")) real else "$real/"
        return if (customName.isNotBlank()) "自定义文件夹：$customName" else "自定义文件夹"
    }

    /**
     * Middle ellipsis for a path too long for three lines (design
     * card §4): the head keeps the root prefix, the tail keeps the
     * last directory + the file name, the middle goes. Short paths
     * come back untouched; a path whose file name alone outruns
     * the budget keeps the name's tail.
     */
    fun middleEllipsis(path: String, maxChars: Int = 120): String {
        if (maxChars < 24 || path.length <= maxChars) return path
        val mark = "…"
        // Head: the root prefix — up to 32 chars, backed off to a
        // '/' boundary so it never cuts a directory name in half.
        var head = path.take(32)
        val headSlash = head.lastIndexOf('/')
        if (headSlash >= 8) head = head.substring(0, headSlash + 1)
        // Tail: last directory + file name; if that alone is too
        // long, the file name itself is kept whole when it fits.
        val segments = path.split('/').filter { it.isNotEmpty() }
        val fileName = segments.lastOrNull() ?: return path
        val parent = segments.dropLast(1).lastOrNull()
        var tail = if (parent != null) "$parent/$fileName" else fileName
        val tailBudget = (maxChars - head.length - mark.length).coerceAtLeast(1)
        if (tail.length > tailBudget) {
            tail = if (fileName.length <= tailBudget) fileName
            else fileName.takeLast(tailBudget)
        }
        return head + mark + tail
    }
}
