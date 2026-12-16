package phim275.tv.com.data

import org.json.JSONObject

/** Trạng thái trình phát video chính trên trang (do extension tvnav đọc trong frame có video). */
data class VideoInfo(
    /** "jwplayer", "hls.js" hoặc "html5" (chỉ chỉnh được tốc độ). */
    val engine: String,
    val rate: Double,
    /** Các mức chất lượng theo thứ tự của trình phát (có thể gồm "Tự động"); rỗng = trang không cho chọn. */
    val levels: List<String>,
    /** Chỉ số mức đang dùng trong [levels], -1 = không rõ. */
    val level: Int,
    /** Chiều cao khung hình thật đang phát (px), 0 = chưa biết. */
    val height: Int = 0,
    /** Vị trí và độ dài (giây); 0 = chưa biết / phát trực tiếp. */
    val time: Double = 0.0,
    val duration: Double = 0.0,
) {
    val currentLevelLabel: String? get() = levels.getOrNull(level)

    /** Có từ 2 mức trở lên mới cho chọn. */
    val canChooseLevel: Boolean get() = levels.size >= 2

    /** Độ phân giải đang phát: "720p", kèm "Tự động" nếu trình phát đang tự chọn. */
    val qualitySummary: String get() {
        val real = if (height > 0) "${height}p" else null
        val label = currentLevelLabel?.takeUnless { it.startsWith("Mức ") }
        return when {
            label == "Tự động" && real != null -> "Tự động · $real"
            label != null -> label
            real != null -> real
            else -> "—"
        }
    }
}

/** Nút chọn server / bản dịch / chất lượng trên trang ("Server 1", "Vietsub", "1080", "4K-"…). */
data class VideoSource(
    val label: String,
    val active: Boolean,
    /** Nút chất lượng: mỗi nút là một luồng riêng của trang (vd. YanHH3D: 1080 / 1080- / HD / 4K / 4K-). */
    val quality: Boolean = false,
    /** Vị trí của nút trong danh sách trang gửi về — gửi lại kèm nhãn khi chọn. */
    val index: Int = -1,
)

/** Tua bằng remote: giữ ◀ ▶ thì tua nhanh dần, cộng dồn rồi tua một lần khi buông phím (thuần, có unit test). */
object SeekPolicy {
    /** Số giây cộng thêm cho mỗi lần phím được gửi: lần bấm đầu 10 giây, giữ phím (lặp ~20 lần/giây) nhanh dần. */
    fun step(repeatCount: Int): Int = when {
        repeatCount <= 0 -> 10
        repeatCount < 20 -> 5
        repeatCount < 60 -> 15
        else -> 30
    }

    /** "+1:20", "−0:30" (dấu trừ thật để dễ đọc trên TV). */
    fun deltaLabel(deltaSec: Int): String {
        val sign = if (deltaSec < 0) "−" else "+"
        val a = kotlin.math.abs(deltaSec)
        return "$sign${a / 60}:%02d".format(a % 60)
    }

    /** "12:40 / 45:12"; chưa biết độ dài thì chỉ vị trí. */
    fun positionLabel(timeSec: Double, durationSec: Double): String =
        if (durationSec > 0) "${PlaybackCodec.formatTime(timeSec)} / ${PlaybackCodec.formatTime(durationSec)}"
        else PlaybackCodec.formatTime(timeSec)
}

/** Tùy chọn video: tốc độ, chất lượng (thuần, có unit test). */
object PlayerOptions {
    val RATES = listOf(0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0)

    /** 1.0 → "Bình thường", 1.25 → "1,25×", 2.0 → "2×". */
    fun rateLabel(rate: Double): String {
        if (kotlin.math.abs(rate - 1.0) < 0.001) return "Bình thường"
        val text = if (rate % 1.0 == 0.0) rate.toInt().toString() else "%.2f".format(java.util.Locale.US, rate).trimEnd('0').trimEnd('.')
        return text.replace('.', ',') + "×"
    }

    /** Tốc độ trong [RATES] gần với tốc độ thực nhất (trang có thể đặt 1.0000001…). */
    fun nearestRate(rate: Double): Double = RATES.minBy { kotlin.math.abs(it - rate) }

    /** Nhãn chất lượng của trình phát → tiếng Việt gọn ("Auto" → "Tự động", "1080p HD" giữ nguyên). */
    fun levelLabel(raw: String): String {
        val s = raw.trim()
        return when {
            s.isEmpty() -> "Không tên"
            s.equals("auto", ignoreCase = true) || s.equals("automatic", ignoreCase = true) -> "Tự động"
            else -> s
        }
    }

    /** Thứ tự hiển thị các mức: "Tự động" (và mức không có số) trước, rồi độ phân giải cao → thấp. */
    fun displayOrder(levels: List<String>): List<Int> {
        val number = { s: String -> Regex("""(\d{3,4})""").find(s)?.groupValues?.get(1)?.toIntOrNull() }
        return levels.indices.sortedWith(compareBy({ number(levels[it]) != null }, { -(number(levels[it]) ?: 0) }, { it }))
    }

    /** { sources: [{ l, a, q }] } → danh sách nguồn; ít hơn 2 nút thì không có gì để chọn. */
    fun parseSources(json: JSONObject?): List<VideoSource> {
        val arr = json?.optJSONArray("sources") ?: return emptyList()
        val out = (0 until arr.length()).mapNotNull { i ->
            val o = arr.optJSONObject(i) ?: return@mapNotNull null
            val label = o.optString("l").replace(Regex("\\s+"), " ").trim()
            if (label.isEmpty()) null else VideoSource(label, o.optBoolean("a"), o.optBoolean("q"), i)
        }
        return if (out.size >= 2) out else emptyList()
    }

    /** Giá trị hiển thị: các nút đang chọn ("Thuyết Minh · 1080"), không rõ thì "Chọn". */
    fun sourcesSummary(sources: List<VideoSource>): String =
        sources.filter { it.active }.joinToString(" · ") { it.label }.ifEmpty { "Chọn" }

    /** Các nút chất lượng của trang — từ 2 nút trở lên mới là một lựa chọn (mục "Chất lượng"). */
    fun qualitySources(sources: List<VideoSource>): List<VideoSource> =
        sources.filter { it.quality }.takeIf { it.size >= 2 }.orEmpty()

    /** Các nút còn lại (server, bản dịch) cho mục "Nguồn phát / bản dịch". */
    fun otherSources(sources: List<VideoSource>): List<VideoSource> =
        (if (qualitySources(sources).isEmpty()) sources else sources.filter { !it.quality }).takeIf { it.size >= 2 }.orEmpty()

    /** Lệnh chọn một nút gửi cho trang: vị trí + nhãn (trang dựng lại danh sách thì vẫn tìm đúng nút theo nhãn). */
    fun pick(source: VideoSource, fullscreen: Boolean = false): JSONObject =
        JSONObject().put("i", source.index).put("l", source.label).put("fs", fullscreen)

    fun parse(json: JSONObject?): VideoInfo? {
        if (json == null) return null
        val rate = json.optDouble("rate", Double.NaN)
        if (rate.isNaN() || rate <= 0) return null
        val arr = json.optJSONArray("levels")
        val levels = if (arr == null) emptyList() else (0 until arr.length()).map { levelLabel(arr.optString(it)) }
        val level = json.optInt("level", -1).takeIf { it in levels.indices } ?: -1
        return VideoInfo(
            json.optString("engine", "html5"), rate, levels, level, json.optInt("height", 0).coerceAtLeast(0),
            json.optDouble("time", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
            json.optDouble("duration", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
        )
    }
}
