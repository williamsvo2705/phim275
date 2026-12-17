package phim275.tv.com.data

import kotlin.math.abs
import kotlin.math.roundToInt

/** Các quyết định của trình phát mượt tách khỏi Android để unit test. */
object PlayerPolicy {

    // ── Khung hình ──
    enum class Aspect(val label: String) {
        /** Giữ nguyên tỉ lệ, thấy trọn khung hình (có thể còn viền đen). */
        FIT("Vừa khít"),
        /** Giữ nguyên tỉ lệ, phóng to cho kín màn hình (mất một phần rìa). */
        ZOOM("Phóng to"),
        /** Kéo giãn cho kín màn hình (hình bị méo). */
        STRETCH("Kéo giãn"),
        ;

        fun next(): Aspect = entries[(ordinal + 1) % entries.size]
    }

    /** Kích thước (rộng, cao) của mặt video trong màn hình [screenW]×[screenH] cho video tỉ lệ [ratio] (rộng / cao). */
    fun surfaceSize(screenW: Int, screenH: Int, ratio: Float, aspect: Aspect): Pair<Int, Int> {
        if (screenW <= 0 || screenH <= 0 || ratio <= 0f || !ratio.isFinite()) return screenW to screenH
        val screenRatio = screenW.toFloat() / screenH
        return when (aspect) {
            Aspect.STRETCH -> screenW to screenH
            Aspect.FIT -> if (ratio >= screenRatio) screenW to (screenW / ratio).roundToInt() else (screenH * ratio).roundToInt() to screenH
            Aspect.ZOOM -> if (ratio >= screenRatio) (screenH * ratio).roundToInt() to screenH else screenW to (screenW / ratio).roundToInt()
        }
    }

    // ── Khớp tần số quét của màn hình với phim ──
    data class DisplayMode(val id: Int, val width: Int, val height: Int, val refreshRate: Float)

    /** Lệch tương đối giữa tần số quét và bội số nguyên gần nhất của tốc độ khung hình (0 = khớp tuyệt đối). */
    fun cadenceMismatch(refreshRate: Float, fps: Float): Float {
        if (refreshRate <= 0f || fps <= 0f) return Float.MAX_VALUE
        val multiple = (refreshRate / fps).roundToInt()
        if (multiple < 1) return Float.MAX_VALUE
        return abs(refreshRate - multiple * fps) / refreshRate
    }

    /**
     * Chế độ màn hình nên chuyển sang để phim [fps] hình/giây chạy đều nhịp (24 → 24/48/72/120Hz, 25 → 50/100Hz…):
     * cùng độ phân giải với chế độ hiện tại, ưu tiên khớp nhất rồi tới tần số quét cao nhất.
     * null = chế độ hiện tại đã khớp, hoặc màn hình không có chế độ phù hợp.
     */
    fun pickDisplayMode(modes: List<DisplayMode>, currentId: Int, fps: Float): Int? {
        if (!fps.isFinite() || fps < 10f || fps > 130f) return null
        val current = modes.firstOrNull { it.id == currentId } ?: return null
        if (cadenceMismatch(current.refreshRate, fps) < CADENCE_TOLERANCE) return null
        return modes.asSequence()
            .filter { it.width == current.width && it.height == current.height }
            .map { it to cadenceMismatch(it.refreshRate, fps) }
            .filter { it.second < CADENCE_TOLERANCE }
            .sortedWith(compareBy<Pair<DisplayMode, Float>> { (it.second * 10_000).roundToInt() }.thenByDescending { it.first.refreshRate })
            .firstOrNull()?.first?.id
    }

    /** 59,94Hz với phim 30 hình/giây (lệch 0,1%) coi như đã khớp — không đáng một lần màn hình chớp đen. */
    const val CADENCE_TOLERANCE = 0.002f

    private val STANDARD_FPS = floatArrayOf(24f, 25f, 30f, 48f, 50f, 60f)

    /**
     * Luồng HLS thường không ghi tốc độ khung hình → đếm số khung thật trong vài giây rồi quy về mức chuẩn gần nhất
     * (23,976 và 24 coi là một: cùng khớp với các chế độ màn hình như nhau). Lệch quá 2% = đo chưa tin được → null.
     */
    fun snapFrameRate(measured: Float): Float? {
        if (!measured.isFinite() || measured <= 0f) return null
        val nearest = STANDARD_FPS.minBy { abs(it - measured) }
        return nearest.takeIf { abs(it - measured) / it <= 0.02f }
    }

    // ── Bỏ qua đoạn mở đầu ──
    const val SKIP_INTRO_SEC = 85
    /** Nút "Bỏ qua mở đầu" chỉ hiện ở mấy phút đầu của phim / tập đủ dài. */
    fun canSkipIntro(positionSec: Double, durationSec: Double): Boolean =
        durationSec >= 15 * 60 && positionSec < 5 * 60 && positionSec + SKIP_INTRO_SEC < durationSec - 60

    // ── Tự thử lại khi mạng chập chờn ──
    val RETRY_DELAYS_MS = longArrayOf(800, 2_000, 4_000, 7_000)

    /** Thời gian chờ trước lần thử lại thứ [attempt] (1, 2, …), hoặc null = thôi, báo lỗi. */
    fun retryDelayMs(attempt: Int): Long? = RETRY_DELAYS_MS.getOrNull(attempt - 1)

    /** Vì sao phải nạp lại — để câu thông báo nói đúng chỗ hỏng (mạng nhà nhanh mà báo "mạng chập chờn" là báo oan). */
    enum class RetryCause { NETWORK, SERVER, PLAYER }

    /** [errorCode] = PlaybackException.errorCode của Media3 (2001/2002: không nối được / quá hạn; 2003–2005: máy chủ trả sai). */
    fun retryCause(errorCode: Int): RetryCause = when (errorCode) {
        2001, 2002 -> RetryCause.NETWORK
        2003, 2004, 2005 -> RetryCause.SERVER
        else -> RetryCause.PLAYER
    }

    fun retryNotice(errorCode: Int, attempt: Int): String {
        val what = when (retryCause(errorCode)) {
            RetryCause.NETWORK -> "Mạng chập chờn · đang kết nối lại"
            RetryCause.SERVER -> "Máy chủ phim trả lỗi · đang thử lại"
            RetryCause.PLAYER -> "Trình phát gặp trục trặc · đang nạp lại"
        }
        return "$what ($attempt/${RETRY_DELAYS_MS.size})…"
    }

    // ── "Bạn vẫn đang xem chứ?" ──
    /** Tự chuyển quá ngần này tập liên tiếp mà không ai bấm remote → hỏi lại trước khi phát tiếp. */
    const val STILL_WATCHING_AFTER = 3
    fun shouldAskStillWatching(autoAdvances: Int): Boolean = autoAdvances >= STILL_WATCHING_AFTER

    // ── Hẹn giờ tắt ──
    val SLEEP_MINUTES = listOf(15, 30, 45, 60, 90)

    fun sleepLabel(remainingMs: Long): String {
        val minutes = ((remainingMs + 59_999) / 60_000).coerceAtLeast(1)
        return "còn $minutes phút"
    }

    /** "21:45" — giờ phim kết thúc nếu xem liền tới hết ở tốc độ [speed]. */
    fun endsAtMinutes(nowMinutesOfDay: Int, remainingSec: Double, speed: Double): Int {
        val left = if (speed > 0) remainingSec / speed else remainingSec
        return ((nowMinutesOfDay + (left / 60.0).roundToInt()) % (24 * 60) + 24 * 60) % (24 * 60)
    }
}
