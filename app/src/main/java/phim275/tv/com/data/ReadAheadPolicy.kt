package phim275.tv.com.data

/**
 * Các quyết định của bộ tải trước đoạn phim (xem SegmentReadAhead), tách khỏi Android để unit test.
 *
 * Vì sao cần: nhiều trang phim đặt đoạn video ở kho "mượn" (Google Drive, CDN quảng cáo…): mỗi đoạn mất cả giây mới
 * bắt đầu trả dữ liệu, thỉnh thoảng một yêu cầu bị "ngủ quên" hàng chục giây, có đoạn mất hẳn (404). Tải lần lượt
 * từng đoạn như mặc định thì mạng nhà nhanh mấy phim vẫn đứng.
 */
object ReadAheadPolicy {
    /** Số đoạn tải cùng lúc, kể cả đoạn trình phát đang đọc. */
    const val PARALLEL = 3

    /**
     * Lúc đệm còn thấp (mới mở, vừa tua, đang đứng hình) mà chưa biết tải song song có nhanh hơn không thì tải lần
     * lượt: đường truyền hẹp mà chia ba thì đoạn đang cần về chậm gấp ba — mở phim lâu hơn hẳn. Nhưng không đợi đoạn
     * trước xong hẳn mới xin đoạn kế: gửi yêu cầu sớm đúng bằng thời gian máy chủ thường mất để bắt đầu trả lời
     * ([openMs]), dữ liệu đoạn kế về vừa lúc đoạn trước xong — không giành băng thông mà đường truyền cũng không nằm không.
     * [remainingMs] = ước lượng thời gian còn lại của (các) đoạn đang tải, âm = chưa ước được → chờ.
     */
    fun mayOpenNext(remainingMs: Long, openMs: Long): Boolean = remainingMs in 0..(openMs + OPEN_AHEAD_MARGIN_MS)
    private const val OPEN_AHEAD_MARGIN_MS = 200L

    /** Đệm của trình phát dưới mức này = đang cần gấp. */
    const val URGENT_BUFFER_MS = 10_000L

    /** Cần gấp quá ngần này mà tải lần lượt vẫn chưa đủ đệm → thử tải song song (có máy chủ bóp từng kết nối). */
    const val ORDERED_PATIENCE_MS = 12_000L

    private const val MIN_SAMPLE_MS = 2_000L
    private const val PARALLEL_GAIN = 1.4
    /** Đã kết luận rồi thì chỉ đổi ý khi số đo lệch hẳn sang phía kia (số đo quanh ngưỡng nhảy qua nhảy lại liên tục). */
    private const val PARALLEL_GAIN_KEEP = 1.2
    private const val PARALLEL_GAIN_FLIP = 1.7

    /**
     * Tải song song có nhanh hơn rõ rệt so với một kết nối không? So tốc độ lúc chỉ một kết nối nhận dữ liệu
     * ([soloBytes] trong [soloMs]) với tổng tốc độ lúc nhiều kết nối cùng nhận. [previous] = kết luận lần trước
     * (null = chưa có); chưa đủ số liệu thì giữ nguyên kết luận cũ.
     * true = máy chủ bóp theo từng kết nối (hoặc mạng nhà còn dư) → cứ tải song song; false = đường truyền là chỗ
     * nghẽn → khi cần gấp thì dồn cho đoạn đang cần.
     */
    fun parallelHelps(soloBytes: Long, soloMs: Long, multiBytes: Long, multiMs: Long, previous: Boolean? = null): Boolean? {
        if (soloMs < MIN_SAMPLE_MS || multiMs < MIN_SAMPLE_MS || soloBytes <= 0) return previous
        val gain = (multiBytes.toDouble() / multiMs) / (soloBytes.toDouble() / soloMs)
        return gain >= when (previous) {
            true -> PARALLEL_GAIN_KEEP
            false -> PARALLEL_GAIN_FLIP
            null -> PARALLEL_GAIN
        }
    }

    /**
     * Mạng dư sức: tốc độ đo được gấp ngần này lần tốc độ phim cần. Khi đó tải song song chẳng làm đoạn đang cần về
     * chậm đi bao nhiêu, còn tải lần lượt thì cả phim phụ thuộc vào đúng một kết nối — nó lỡ chậm (có lúc kho Google
     * chỉ cho một kết nối ~7 Mb/giây trong khi các kết nối khác vẫn 50) là hết đệm ngay lúc mới mở phim.
     */
    const val AMPLE_RATIO = 3.0
    fun linkIsAmple(bandwidthBps: Long, mediaBitrateBps: Long): Boolean =
        mediaBitrateBps > 0 && bandwidthBps >= AMPLE_RATIO * mediaBitrateBps

    /** Đang cần gấp: dồn băng thông cho đoạn đang cần (true) hay vẫn tải song song (false)? [ample] = mạng dư sức. */
    fun orderedWhenUrgent(parallelHelps: Boolean?, urgentForMs: Long, ample: Boolean = false): Boolean = when {
        ample -> false
        parallelHelps == true -> false
        parallelHelps == false -> true
        else -> urgentForMs < ORDERED_PATIENCE_MS
    }

    /** Tải sẵn tối đa ngần này đoạn sau đoạn trình phát đang đọc… */
    const val WINDOW_SEGMENTS = 5

    /** …và thôi mở thêm khi phần đã tải sẵn (chưa đọc) vượt ngần này byte. */
    const val WINDOW_BYTES = 96L * 1024 * 1024

    /** Ổ đĩa còn trống dưới mức này → không tải trước (tải thẳng như cũ). */
    const val MIN_FREE_BYTES = 256L * 1024 * 1024

    /**
     * Máy chủ chưa trả lời sau ngần này mili giây → gọi thêm một kết nối cho cùng đoạn; kết nối nào trả lời trước thì
     * dùng. Yêu cầu bị "ngủ quên" 30–40 giây là chuyện thường ở kho Google Drive, gọi lại thì được ngay.
     */
    val HEDGE_AFTER_MS = longArrayOf(4_000, 10_000)

    /**
     * Kết nối đang nhận dữ liệu mà im bặt quá ngần này mili giây → bỏ nó, nối tiếp từ byte đang dở bằng kết nối mới
     * (mặc định phải chờ hết 15 giây quá hạn đọc mới được thử lại).
     */
    const val BODY_STALL_MS = 6_000L

    /** Nối tiếp liên tiếp ngần này lần mà không nhận thêm được byte nào → thôi, báo lỗi cho trình phát. */
    const val MAX_FRUITLESS_RESUMES = 2

    /**
     * Số lần "nối tiếp vì máy chủ im lặng" liên tiếp không mang về byte nào, tính tới lần nối tiếp sắp làm:
     * [written] vẫn bằng [writtenAtLastResume] (−1 = chưa nối tiếp lần nào) → cộng một; đã nhích thêm → về 0.
     */
    fun fruitlessResumes(previous: Int, written: Long, writtenAtLastResume: Long): Int =
        if (written == writtenAtLastResume) previous + 1 else 0

    /** Máy chủ cứ trả lời rồi im lặng mãi: nối tiếp nữa chỉ làm người xem chờ vô hạn mà không có thông báo nào. */
    fun giveUpResuming(fruitless: Int): Boolean = fruitless >= MAX_FRUITLESS_RESUMES

    /** Lỗi đường truyền với một đoạn: tự thử lại ngần này lần (giãn dần) rồi mới báo cho trình phát. */
    const val MAX_FAILURES = 3
    fun retryDelayMs(failures: Int): Long = 500L * failures.coerceIn(1, 6)

    /** 404 / 410 phải gặp đủ ngần này lần mới coi là đoạn mất hẳn. */
    const val NOT_FOUND_CONFIRM = 2
    const val NOT_FOUND_RETRY_MS = 1_500L

    /** Máy chủ từ chối (403, 429, 5xx…) → trong ngần này mili giây chỉ tải một đoạn một lúc, không gọi thêm kết nối. */
    const val COOLDOWN_MS = 20_000L

    /**
     * Bị từ chối quá ngần này lần **trong lúc đang mở hơn một kết nối** → tới hết tập chỉ tải trước từng đoạn một (có
     * trang chỉ cho một kết nối). Bị từ chối cả khi chỉ mở một kết nối thì không phải tại tải song song — kho Google
     * của nhiều trang phim cứ xem liên tục chừng mười lăm phút là trả 429 vài lần, tải kiểu gì cũng vậy — nên không tính.
     */
    const val MAX_REFUSALS = 4
    fun blamesParallel(connectionsOpen: Int): Boolean = connectionsOpen > 1

    /** Máy chủ bảo "chậm lại" / đang lỗi tạm: chờ rồi xin lại thường là được (khác 403: địa chỉ hết hạn, xin mấy cũng vậy). */
    fun isThrottle(httpStatus: Int): Boolean = httpStatus == 429 || httpStatus in 500..599

    /** Một đoạn bị "chậm lại" liên tiếp ngần này lần mới báo lỗi cho trình phát (kiên nhẫn hơn lỗi đường truyền). */
    const val MAX_THROTTLE_FAILURES = 5

    /**
     * Bị "chậm lại" thì chờ bao lâu mới xin lại đoạn đó ([failures] = số lần hỏng liên tiếp, tính cả lần này). Trình
     * phát đang ngồi chờ ([waited]) → 0,5 → 1 → 2 → 4 giây; chỉ là tải trước, chưa ai cần → 2 → 4 → 8 giây cho máy chủ
     * nguôi. [retryAfterSec] = máy chủ tự bảo chờ bao lâu (tiêu đề Retry-After; 0 = không nói), nghe theo tối đa 10 giây.
     */
    fun throttleRetryDelayMs(failures: Int, waited: Boolean, retryAfterSec: Int = 0): Long {
        val own = if (waited) 500L shl (failures - 1).coerceIn(0, 3) else 2_000L shl (failures - 1).coerceIn(0, 2)
        return maxOf(own, retryAfterSec.coerceIn(0, MAX_RETRY_AFTER_SEC) * 1_000L)
    }
    private const val MAX_RETRY_AFTER_SEC = 10

    /**
     * Vừa bị từ chối: ngần này mili giây không mở thêm yêu cầu tải trước nào (đoạn trình phát đang chờ thì vẫn xin),
     * giãn dần 1 → 2 → 4 → 8 giây theo [streak] = số lần bị từ chối liên tiếp chưa xen được lần tải nào thành công.
     */
    fun refusalHoldMs(streak: Int): Long = 1_000L shl (streak - 1).coerceIn(0, 3)

    const val MAX_MISSING_RUN = 3

    enum class State {
        /** Chưa tải, hoặc đã tới giờ thử lại. */
        IDLE,
        /** Đang tải, hoặc đang chờ tới giờ thử lại. */
        BUSY,
        /** Đã tải xong, hoặc đã có kết luận (lỗi hẳn / mất hẳn). */
        SETTLED,
    }

    fun isMissing(httpStatus: Int): Boolean = httpStatus == 404 || httpStatus == 410

    /** Máy chủ từ chối chứ không phải mạng rớt: tải dồn dập hơn chỉ làm nó từ chối thêm. */
    fun isRefusal(httpStatus: Int): Boolean = httpStatus == 403 || httpStatus == 429 || httpStatus in 500..599

    /**
     * Những đoạn nên bắt đầu tải ngay, theo thứ tự ưu tiên. [playhead] = đoạn đầu cửa sổ tải trước, [total] = số
     * đoạn của tập, [loading] = số đoạn đang tải, [readyBytes] = phần đã tải sẵn chưa đọc.
     * [demanded] = trình phát đang ngồi chờ đúng đoạn [playhead] → đoạn đó luôn được tải, bất kể giới hạn. Còn khi
     * trình phát đang tự tải thẳng đoạn trước đó thì đoạn [playhead] cũng chỉ là "tải trước" như mọi đoạn khác.
     */
    fun toStart(
        playhead: Int, total: Int, loading: Int, readyBytes: Long, parallel: Int,
        window: Int = WINDOW_SEGMENTS, windowBytes: Long = WINDOW_BYTES, demanded: Boolean = true, state: (Int) -> State,
    ): List<Int> {
        if (playhead < 0 || playhead >= total) return emptyList()
        val out = ArrayList<Int>(maxOf(parallel, 1))
        val last = minOf(total - 1, playhead + window)
        for (i in playhead..last) {
            if (state(i) != State.IDLE) continue
            val must = demanded && i == playhead
            if (!must && (loading + out.size >= parallel || readyBytes >= windowBytes)) continue
            out += i
        }
        return out
    }

    /**
     * Đoạn mất hẳn trên máy chủ: bỏ qua (trình phát nhảy qua vài giây) hay báo lỗi? Chỉ bỏ qua khi chắc chắn luồng
     * còn sống ([okCount] đoạn khác đã tải được) và không phải mất cả chuỗi dài — địa chỉ hết hạn thì mọi đoạn đều
     * 404, lúc đó phải báo lỗi chứ không được lặng lẽ "phát" một bộ phim rỗng.
     * [missingRun] = số đoạn mất liên tiếp tính cả đoạn này, [skipped] = số đoạn đã bỏ qua trước đó.
     */
    fun maySkipMissing(okCount: Int, missingRun: Int, skipped: Int, total: Int): Boolean =
        okCount > 0 && missingRun <= MAX_MISSING_RUN && skipped < maxOf(4, total / 10)

    // ── Đứng hình giữa chừng ──
    /** Đứng hình quá ngần này lần trong [STALL_WINDOW_MS] → gợi ý đổi mức chất lượng khác của trang. */
    const val STALLS_BEFORE_HINT = 3
    const val STALL_WINDOW_MS = 3 * 60_000L
    const val STALL_HINT_EVERY_MS = 5 * 60_000L

    /** [stallTimes] = các mốc đứng hình (ms), [lastHintMs] = lần gợi ý gần nhất (0 = chưa). */
    fun shouldHintOtherQuality(stallTimes: List<Long>, nowMs: Long, lastHintMs: Long, hasOtherQuality: Boolean): Boolean {
        if (!hasOtherQuality) return false
        if (lastHintMs > 0 && nowMs - lastHintMs < STALL_HINT_EVERY_MS) return false
        return stallTimes.count { nowMs - it <= STALL_WINDOW_MS } >= STALLS_BEFORE_HINT
    }
}
