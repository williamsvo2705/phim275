package phim275.tv.com.data

import java.text.Normalizer

/** Tên phim gọn và số tập (null = không rõ / phim lẻ) tách từ tiêu đề trang. */
data class CleanTitle(val name: String, val episode: Int?)

/**
 * Tiêu đề trang phim thường lẫn tên trang và chữ quảng cáo: "Xem phim Vân Chi Vũ Tập 12 Vietsub + Thuyết Minh | Cobephim".
 * Trang chủ cần tên gọn ("Vân Chi Vũ") + số tập (12) để hiện như một ứng dụng xem phim và gộp các tập cùng bộ.
 * Thuần Kotlin, có unit test.
 */
object TitleCleaner {
    private const val EDGE_L = """(?<![\p{L}\p{N}])"""
    private const val EDGE_R = """(?![\p{L}\p{N}])"""

    /** Dấu ngăn giữa tên phim và tên trang: " | ", " - ", " – ", " • "… (gạch nối không có khoảng trắng thuộc về tên phim). */
    private val SEPARATOR = Regex("""\s*[|•»]\s*|\s+[-–—:·]\s+|\s+[-–—]$""")

    private val EPISODE = Regex(
        EDGE_L + """(?:tập|tap|episode|ep\.?)\s*0*(\d{1,4})""" + EDGE_R + """(?:\s*[-/]\s*\d{1,4}""" + EDGE_R + ")?",
        RegexOption.IGNORE_CASE,
    )

    private val PREFIX = Regex("""^(?:xem\s+phim|xem|phim)\s+(?=\S{2})""", RegexOption.IGNORE_CASE)

    private val NOISE = Regex(
        EDGE_L + "(?:" +
            """viet\s?sub|việt\s?sub|vietsub|thuyết\s+minh|thuyet\s+minh|lồng\s+tiếng|long\s+tieng|eng\s?sub|phụ\s+đề|""" +
            """full\s?hd|fhd|uhd|hd|4k|2k|1080p|720p|480p|bản\s+đẹp|ban\s+dep|trọn\s+bộ|tron\s+bo|full|online|""" +
            """mới\s+nhất|moi\s+nhat|miễn\s+phí|mien\s+phi|chất\s+lượng\s+cao|tm|raw""" +
            ")" + EDGE_R,
        RegexOption.IGNORE_CASE,
    )

    /** Cả đoạn chỉ là lời giới thiệu của trang, không phải tên phim. */
    private val SITE_PHRASE = Regex(
        """^(?:xem\s+phim|phim\s+(?:hay|mới|moi|online|hd|bộ|lẻ)|trang\s+chủ|home|watch\s+online|xem\s+online)""",
        RegexOption.IGNORE_CASE,
    )
    private val DOMAIN = Regex("""^[\w-]+(?:\.[\w-]+)*\.[a-z]{2,}$""", RegexOption.IGNORE_CASE)
    private val EMPTY_BRACKETS = Regex("""\(\s*\)|\[\s*]|\{\s*\}""")
    private val STRAY = Regex("""\s*\+\s*|\s{2,}""")
    private val EDGE_PUNCT = Regex("""^[\s\-–—:|·,.+/]+|[\s\-–—:|·,+/]+$""")
    private val MARKS = Regex("""\p{M}+""")
    private val NON_ALNUM = Regex("""[^a-z0-9]+""")

    /** Bỏ dấu tiếng Việt, về chữ thường. */
    fun fold(s: String): String =
        MARKS.replace(Normalizer.normalize(s, Normalizer.Form.NFD), "").replace('đ', 'd').replace('Đ', 'D').lowercase()

    /** Khóa gộp các tập của cùng một bộ phim ("Vân Chi Vũ" → "van chi vu"). */
    fun seriesKey(name: String): String = NON_ALNUM.replace(fold(name), " ").trim()

    private fun squash(s: String) = NON_ALNUM.replace(fold(s), "")

    /** Nhãn chính của tên miền: "www.cobephim.my" → "cobephim". */
    private fun hostLabel(host: String?): String {
        val parts = host.orEmpty().lowercase().removePrefix("www.").split('.').filter { it.isNotEmpty() }
        return squash(parts.dropLast(1).maxByOrNull { it.length } ?: parts.firstOrNull().orEmpty())
    }

    private fun isSitePart(part: String, label: String): Boolean {
        val sq = squash(part)
        if (sq.isEmpty()) return true
        if (DOMAIN.matches(part.trim())) return true
        if (label.length >= 4 && (sq == label || (sq.length <= label.length + 6 && sq.contains(label)) || (sq.length >= 4 && label.contains(sq)))) return true
        return SITE_PHRASE.containsMatchIn(part.trim()) && EPISODE.find(part) == null && part.trim().split(Regex("""\s+""")).size <= 6
    }

    private fun tidy(s: String): String {
        var out = NOISE.replace(s, " ")
        out = EMPTY_BRACKETS.replace(out, " ")
        out = STRAY.replace(out, " ")
        out = EDGE_PUNCT.replace(out, "")
        return out.trim()
    }

    fun clean(title: String?, host: String? = null): CleanTitle {
        val raw = Normalizer.normalize(title.orEmpty(), Normalizer.Form.NFC).replace(NBSP, ' ').trim()
        if (raw.isEmpty()) return CleanTitle("", null)
        val label = hostLabel(host)
        val parts = raw.split(SEPARATOR).map { it.trim() }.filter { it.isNotEmpty() }
        var kept = parts.filterNot { isSitePart(it, label) }
        if (kept.isEmpty()) kept = parts.take(1)
        val episode = kept.firstNotNullOfOrNull { EPISODE.find(it) }?.groupValues?.get(1)?.toIntOrNull()

        // Tên phim: đoạn đầu tiên còn chữ sau khi bỏ số tập và chữ quảng cáo.
        var name = ""
        for (part in kept) {
            var p = PREFIX.replace(part, "")
            val m = EPISODE.find(p)
            if (m != null) {
                val before = p.substring(0, m.range.first)
                // "Vân Chi Vũ Tập 12 Vietsub" → lấy phần trước số tập; "Tập 12 Vân Chi Vũ" → lấy phần sau.
                p = if (tidy(before).length >= 2) before else p.substring(m.range.last + 1)
            }
            p = tidy(p)
            if (p.length >= 2) {
                name = p
                break
            }
        }
        if (name.isEmpty()) name = tidy(PREFIX.replace(kept.first(), "")).ifEmpty { raw }
        return CleanTitle(name.take(MAX_NAME), episode?.takeIf { it > 0 })
    }

    private const val MAX_NAME = 90
    private val NBSP = Char(0xA0)
}
