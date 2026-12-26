package tachiyomi.domain.chapter.service

import java.math.BigInteger

/**
 * Normalizes explicit sequence markers near the end of a translated chapter title. Ambiguous,
 * embedded, or composite markers keep the original title and use the normal natural comparator.
 */
internal object ChapterTitleSortRules {

    fun sortKey(rawTitle: String): String {
        val title = normalizeFullwidthDigits(rawTitle)
        val candidates = markerPatterns
            .flatMap { pattern ->
                pattern.regex.findAll(title)
                    .filter { match -> markerIsOutsideMetadata(title, match.range.first, match.value) }
                    .mapNotNull { match -> pattern.toMarker(match) }
                    .toList()
            }
            .distinctBy(SequenceMarker::range)
        if (candidates.size != 1) return unnumberedTitleKey(title)

        val marker = candidates.single()
        var prefix = title.substring(0, marker.range.first)
        var tail = title.substring(marker.range.last + 1)
        if (isMatchingBracketPair(prefix.lastOrNull(), tail.firstOrNull())) {
            prefix = prefix.dropLast(1)
            tail = tail.drop(1)
        }
        return when {
            metadataTail.matches(tail) -> insertSubtitleZeroHalf(prefix) + marker.sortToken
            marker.allowSubtitleTail && startsWithSubtitleTail(tail) ->
                insertSubtitleZeroHalf(prefix) + marker.sortToken + tail
            else -> unnumberedTitleKey(title)
        }
    }

    private fun normalizeFullwidthDigits(title: String): String {
        if (title.none { it in '\uFF10'..'\uFF19' }) return title
        val sb = StringBuilder(title.length)
        for (ch in title) {
            sb.append(
                if (ch in '\uFF10'..'\uFF19') ('0'.code + (ch.code - 0xFF10)).toChar() else ch,
            )
        }
        return sb.toString()
    }

    private fun unnumberedTitleKey(title: String): String {
        val suffix = trailingMetadata.find(title)?.takeIf { it.range.first > 0 }
        val bodyEnd = suffix?.range?.first ?: title.length
        val rawBody = title.substring(0, bodyEnd)
        val tail = title.substring(bodyEnd)

        val body = insertSubtitleZeroHalf(rawBody)

        if (tail.isNotEmpty()) {
            val bodyTrimmed = body.trimEnd()
            // Never append "0" onto an existing trailing digit (e.g. "Series 7 [Uncensored]" must
            // stay 7, not become 70 and sort after "Series 14").
            // A trailing all-Roman ASCII word can be an English title fragment (for example "MIX").
            // Keep it untouched unless the strict suffix matcher above accepted it as a numeral.
            if (
                bodyTrimmed.isNotEmpty() &&
                !bodyTrimmed.last().isDigit() &&
                !romanLetterWordAtEnd.containsMatchIn(bodyTrimmed)
            ) {
                return bodyTrimmed + "0" + tail
            }
        }
        return body + tail
    }

    /**
     * Inserts a virtual `0.5` token before the first outside-brackets subtitle delimiter so that
     * unnumbered first entries with subtitles sort cleanly before numbered sequels while still
     * sorting after bare base entries:
     * `Base (0) < Base ～Subtitle～ (0.5) < Base 1 (1) < Base 2 (2) < ...`.
     */
    private fun insertSubtitleZeroHalf(rawBody: String): String {
        val subIdx = findSubtitleDelimiter(rawBody) ?: return rawBody
        val head = rawBody.substring(0, subIdx).trimEnd()
        val lastAlnum = head.lastOrNull(Char::isLetterOrDigit)
        if (
            head.isNotEmpty() &&
            lastAlnum != null &&
            !lastAlnum.isDigit() &&
            !romanLetterWordAtEnd.containsMatchIn(head)
        ) {
            return "$head 0.5 ${rawBody.substring(subIdx)}"
        }
        return rawBody
    }

    private fun findSubtitleDelimiter(body: String): Int? {
        var openRound = 0
        var openFullRound = 0
        var openSquare = 0
        var openCorner = 0
        var prev: Char? = null

        for (i in body.indices) {
            val ch = body[i]
            when (ch) {
                '(' -> openRound++
                ')' -> openRound--
                '（' -> openFullRound++
                '）' -> openFullRound--
                '[' -> openSquare++
                ']' -> openSquare--
                '【' -> openCorner++
                '】' -> openCorner--
            }
            val inBrackets = openRound > 0 || openFullRound > 0 || openSquare > 0 || openCorner > 0
            if (!inBrackets && i > 0) {
                if (ch == '～' || ch == '〜' || ch == '「' || ch == '『') {
                    return i
                }
                if (ch == '~' && (prev == null || prev.isWhitespace() || !prev.isDigit())) {
                    return i
                }
                if ((ch == '-' || ch == '－' || ch == '—' || ch == '–') && prev?.isWhitespace() == true) {
                    return i
                }
            }
            prev = ch
        }
        return null
    }

    private fun markerIsOutsideMetadata(title: String, markerStart: Int, marker: String): Boolean {
        val prefix = title.substring(0, markerStart)
        val openRound = prefix.count { it == '(' } - prefix.count { it == ')' }
        val openFullWidthRound = prefix.count { it == '（' } - prefix.count { it == '）' }
        val openSquare = prefix.count { it == '[' } - prefix.count { it == ']' }
        val openCorner = prefix.count { it == '【' } - prefix.count { it == '】' }
        val totalOpen = openRound + openFullWidthRound + openSquare + openCorner
        if (totalOpen <= 0) return true
        if (totalOpen != 1) return false

        // Tightly bracketed phase/episode labels such as "（前篇）", "【前篇】", "[后篇]", "【上】"
        // are meaningful. Numbers inside metadata such as "(COMIC X-EROS #32)" or composite labels
        // such as "【前篇+后篇】" must never become chapter sequence markers.
        val previous = title.getOrNull(markerStart - 1)
        val next = title.getOrNull(markerStart + marker.length)
        return (openRound == 1 && previous == '(' && next == ')') ||
            (openFullWidthRound == 1 && previous == '（' && next == '）') ||
            (openSquare == 1 && previous == '[' && next == ']') ||
            (openCorner == 1 && previous == '【' && next == '】')
    }

    private fun isMatchingBracketPair(open: Char?, close: Char?): Boolean {
        return (open == '(' && close == ')') ||
            (open == '（' && close == '）') ||
            (open == '[' && close == ']') ||
            (open == '【' && close == '】')
    }

    private fun startsWithSubtitleTail(tail: String): Boolean {
        val trimmed = tail.trimStart()
        val first = trimmed.firstOrNull() ?: return false
        if (first == '～' || first == '〜' || first == '~' || first == '「' || first == '『') {
            return true
        }
        return (first == '-' || first == '－' || first == '—' || first == '–') && trimmed.length < tail.length
    }

    private data class MarkerPattern(
        val regex: Regex,
        val toMarker: (MatchResult) -> SequenceMarker?,
    )

    private data class SequenceMarker(
        val range: IntRange,
        val sortToken: String,
        val allowSubtitleTail: Boolean = false,
    )

    private val markerPatterns = listOf(
        MarkerPattern(
            regex = Regex("第\\s*(\\d+|[零〇一二两三四五六七八九十百千万]+)\\s*([话話章回集部卷巻册冊])"),
            toMarker = { match ->
                val order = parseNumber(match.groupValues[1]) ?: return@MarkerPattern null
                val counter = when (match.groupValues[2]) {
                    "話" -> "话"
                    "巻" -> "卷"
                    "冊" -> "册"
                    else -> match.groupValues[2]
                }
                SequenceMarker(match.range, "第$order$counter")
            },
        ),
        MarkerPattern(
            regex = Regex("(?i)(?:^|(?<=[\\s_\\-~～—·・]))(ch(?:apter)?|vol(?:ume)?|part)\\.?\\s*(\\d+(?:\\.\\d+)?)"),
            toMarker = { match ->
                val label = match.groupValues[1].lowercase()
                val family = when {
                    label.startsWith("ch") -> "chapter"
                    label.startsWith("vol") -> "volume"
                    else -> "part"
                }
                decimalOrder(match.groupValues[2])?.let { order ->
                    SequenceMarker(match.range, "$family$order")
                }
            },
        ),
        MarkerPattern(
            regex = Regex("(?:^|(?<=[\\s_\\-~～—·・]))#\\s*(\\d+(?:\\.\\d+)?)"),
            toMarker = { match ->
                decimalOrder(match.groupValues[1])?.let { order ->
                    SequenceMarker(match.range, "number$order")
                }
            },
        ),
        MarkerPattern(
            regex = Regex(
                "序章|序篇|序幕|序編|序编|" +
                    "前篇|中篇|后篇|後篇|前編|中編|後編|前编|中编|后编|" +
                    "上篇|下篇|上卷|中卷|下卷|上巻|中巻|下巻|上册|中册|下册|上冊|中冊|下冊|" +
                    "前卷|前巻|后卷|後卷|後巻",
            ),
            toMarker = { match ->
                val order = when (match.value.first()) {
                    '序' -> 0
                    '前', '上' -> 1
                    '中' -> 2
                    else -> 3
                }
                SequenceMarker(match.range, "sequence$order", allowSubtitleTail = true)
            },
        ),
        MarkerPattern(
            regex = Regex("(?:^|(?<=[\\s（(\\[【_\\-~～—·・]))([上中下])(?=$|[\\s）)\\[\\]【】_\\-~～—·・])"),
            toMarker = { match ->
                val order = when (match.groupValues[1]) {
                    "上" -> 1
                    "中" -> 2
                    else -> 3
                }
                SequenceMarker(match.range, "sequence$order")
            },
        ),
        MarkerPattern(
            regex = Regex("(?<=[\\s（(\\[【_\\-—·・])([序破急])(?=$|[\\s）)\\[\\]【】_\\-—·・])"),
            toMarker = { match ->
                val order = when (match.groupValues[1]) {
                    "序" -> 0
                    "破" -> 2
                    else -> 3
                }
                SequenceMarker(match.range, "sequence$order")
            },
        ),
        MarkerPattern(
            regex = Regex("(?<=[\\s（(\\[【_\\-—·・])([壹贰貳叁參肆伍陆陸柒捌玖拾])(?=$|[\\s）)\\[\\]【】_\\-—·・])"),
            toMarker = { match ->
                formalChineseNumbers[match.groupValues[1].first()]?.let { order ->
                    SequenceMarker(match.range, order.toString())
                }
            },
        ),
        MarkerPattern(
            regex = Regex(
                "(?:(?<=[\\s_\\-~～—·・])" +
                    "((?=[XVI])X{0,3}(?:IX|IV|V?I{0,3}))|" +
                    "(?<=[㐀-䶿一-鿿豈-﫿ぁ-ヿ가-힯])(XII|XI|X|IX|VIII|VII|VI|V|IV|III|II|I))" +
                    "(?=$|[\\s（(\\[【_\\-~～—·・])",
            ),
            toMarker = { match ->
                val roman = match.groupValues[1].ifEmpty { match.groupValues[2] }
                romanOrder(roman)?.let { order ->
                    // A numeric token keeps "秘密花园X" and "秘密花园12" in one sequence.
                    SequenceMarker(match.range, order.toString())
                }
            },
        ),
    )

    private val metadataTail = Regex(
        "^[\\s）)_\\-~～—·・!！?？,，.。：:;；]*(?:(?:\\[[^]\\r\\n]*]|【[^】\\r\\n]*】|\\([^()\\r\\n]*\\)|（[^（）\\r\\n]*）)[\\s_\\-~～—·・!！?？,，.。：:;；]*)*$",
    )
    private val trailingMetadata = Regex(
        "(?:\\s*(?:\\[[^]\\r\\n]*]|【[^】\\r\\n]*】|\\([^()\\r\\n]*\\)|（[^（）\\r\\n]*）))+\\s*$",
    )
    private val romanLetterWordAtEnd = Regex("(?:^|[^A-Za-z])[MDCLXVI]+$")

    private fun parseNumber(value: String): BigInteger? {
        return value.toBigIntegerOrNull() ?: parseChineseNumber(value)?.toBigInteger()
    }

    private fun decimalOrder(value: String): BigInteger? {
        val parts = value.split('.', limit = 2)
        val whole = parts[0].toBigIntegerOrNull() ?: return null
        val fraction = parts.getOrNull(1)?.padEnd(6, '0')?.take(6)?.toBigIntegerOrNull() ?: BigInteger.ZERO
        return whole * DECIMAL_SCALE + fraction
    }

    private fun parseChineseNumber(value: String): Long? {
        if (value.isEmpty()) return null
        if (value.none(chineseUnits::containsKey)) {
            return value.fold(0L) { number, char ->
                number * 10 + (chineseDigits[char] ?: return null)
            }
        }
        var section = 0L
        var total = 0L
        var digit: Long? = null
        value.forEach { char ->
            val numeric = chineseDigits[char]
            if (numeric != null) {
                digit = numeric
                return@forEach
            }
            val unit = chineseUnits[char] ?: return null
            if (unit == 10_000L) {
                section += digit ?: 0L
                total += section * unit
                section = 0L
            } else {
                section += (digit ?: 1L) * unit
            }
            digit = null
        }
        return total + section + (digit ?: 0L)
    }

    private fun romanOrder(value: String): Int? {
        if (value.isEmpty() || value.any { it !in romanValues }) return null
        var total = 0
        value.forEachIndexed { index, char ->
            val current = romanValues.getValue(char)
            val next = value.getOrNull(index + 1)?.let(romanValues::getValue) ?: 0
            total += if (current < next) -current else current
        }
        return total.takeIf { it in 1..3999 && toRoman(it) == value }
    }

    private fun toRoman(value: Int): String {
        var remaining = value
        return buildString {
            romanTokens.forEach { (number, token) ->
                while (remaining >= number) {
                    append(token)
                    remaining -= number
                }
            }
        }
    }

    private val formalChineseNumbers = mapOf(
        '壹' to 1,
        '贰' to 2,
        '貳' to 2,
        '叁' to 3,
        '參' to 3,
        '肆' to 4,
        '伍' to 5,
        '陆' to 6,
        '陸' to 6,
        '柒' to 7,
        '捌' to 8,
        '玖' to 9,
        '拾' to 10,
    )
    private val chineseDigits = mapOf(
        '零' to 0L,
        '〇' to 0L,
        '一' to 1L,
        '二' to 2L,
        '两' to 2L,
        '三' to 3L,
        '四' to 4L,
        '五' to 5L,
        '六' to 6L,
        '七' to 7L,
        '八' to 8L,
        '九' to 9L,
    )
    private val chineseUnits = mapOf('十' to 10L, '百' to 100L, '千' to 1000L, '万' to 10_000L)
    private val romanValues = mapOf('I' to 1, 'V' to 5, 'X' to 10, 'L' to 50, 'C' to 100, 'D' to 500, 'M' to 1000)
    private val romanTokens = listOf(
        1000 to "M",
        900 to "CM",
        500 to "D",
        400 to "CD",
        100 to "C",
        90 to "XC",
        50 to "L",
        40 to "XL",
        10 to "X",
        9 to "IX",
        5 to "V",
        4 to "IV",
        1 to "I",
    )
    private val DECIMAL_SCALE = BigInteger.valueOf(1_000_000L)
}
