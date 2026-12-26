package eu.kanade.tachiyomi.data.local

private val ARCHIVE_EXT_REGEX = Regex("""\.(cbz|cbr|cb7|cbt|zip|rar|7z|tar|pdf|epub)$""", RegexOption.IGNORE_CASE)
private val TRAILING_VOLUME_REGEXES = listOf(
    Regex("""[\s\u3000\-_~～—–·・:：]+$"""),
    Regex("""(?:第\s*\d+\s*[话話卷册冊回集部篇]|[（(\[【]\s*\d+\s*[）)\]】])$"""),
    Regex(
        """(?:\b(?:vol\.?|volume|ch\.?|chapter|ep\.?|episode|part|pt\.?|no\.?)\s*\d+|#\s*\d+)$""",
        RegexOption.IGNORE_CASE,
    ),
    Regex("""(?:[\s\u3000\-_~～—–·・]+(?:[上中下前後]\s*篇?|\d{1,3}))$"""),
)
private val ILLEGAL_FILENAME_CHARS_REGEX = Regex("""[<>:"/\\|?*\u0000-\u001f]+""")
private val TRAILING_PREFIX_SEPARATORS_REGEX = Regex("""[\s\u3000\-_~～—–·・:：(\[（【《「『〈]+$""")

/** 清洗目录名中的非法文件名字符并去掉末尾空格/句点。 */
fun sanitizeLocalFolderName(raw: String): String {
    return raw
        .replace(ILLEGAL_FILENAME_CHARS_REGEX, " ")
        .replace(Regex("""\s+"""), " ")
        .trim()
        .trimEnd('.', ' ')
}

/** 剥离篇名尾部的常见话数/卷号/上下篇后缀，便于提取同系列公共前缀。 */
fun stripVolumeSuffix(raw: String): String {
    var cur = raw.trim().replace(ARCHIVE_EXT_REGEX, "").trim()
    repeat(6) {
        var next = cur
        for (regex in TRAILING_VOLUME_REGEXES) {
            next = next.replace(regex, "").trim()
        }
        if (next == cur) return cur
        cur = next
    }
    return cur
}

/**
 * 为「两张或多张单篇叠放新建合集」生成默认目录名（与 PC 端 `suggestFolderName` 保持同口径）：
 * 先剥离尾部卷号后求最长公共前缀；前缀不足 2 字符时回退目标卡片清理后的标题。
 */
fun suggestLocalFolderName(
    titles: List<String>,
    fallbackTitle: String? = null,
    defaultName: String = "新建合集",
): String {
    val cleaned = titles.map(::stripVolumeSuffix).filter { it.isNotEmpty() }
    if (cleaned.size >= 2) {
        var prefix = cleaned.first()
        for (i in 1 until cleaned.size) {
            val other = cleaned[i]
            val maxLen = minOf(prefix.length, other.length)
            var j = 0
            while (j < maxLen && prefix[j] == other[j]) {
                j++
            }
            prefix = prefix.substring(0, j)
            if (prefix.isEmpty()) break
        }
        val trimmed = sanitizeLocalFolderName(prefix.replace(TRAILING_PREFIX_SEPARATORS_REGEX, ""))
        if (trimmed.length >= 2) {
            return trimmed
        }
    }
    val fallback = sanitizeLocalFolderName(stripVolumeSuffix(fallbackTitle ?: titles.firstOrNull().orEmpty()))
    return fallback.ifEmpty { defaultName }
}
