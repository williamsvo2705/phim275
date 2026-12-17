package phim275.tv.com.player

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import phim275.tv.com.data.ReadAheadPolicy
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.Locale
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Tải trước các đoạn phim HLS sắp tới bằng vài kết nối song song, cất tạm ra đĩa; trình phát đọc lại từ đó.
 *
 * ExoPlayer tải lần lượt từng đoạn: đoạn sau chỉ bắt đầu khi đoạn trước xong. Với kho phim "mượn" (Google Drive, CDN
 * quảng cáo…) mỗi đoạn mất cả giây máy chủ mới trả lời, thỉnh thoảng một yêu cầu bị treo hàng chục giây, có đoạn mất
 * hẳn — mạng nhà nhanh mấy phim vẫn đứng. Ở đây:
 *  - vài đoạn kế tiếp tải cùng lúc → thời gian chờ máy chủ của các đoạn chồng lên nhau thay vì nối đuôi nhau;
 *  - máy chủ im lặng quá vài giây → gọi thêm một kết nối cho cùng đoạn, bên nào trả lời trước thì dùng;
 *  - đứt hoặc ngừng gửi giữa chừng → tải tiếp từ byte đang dở bằng kết nối mới, không tải lại từ đầu;
 *  - đoạn mất hẳn (404/410) → trả cho trình phát một đoạn rỗng: phim nhảy qua vài giây thay vì kẹt cứng.
 *
 * Chỉ nhận các yêu cầu lấy trọn một đoạn có trong danh sách [setPlaylist]; mọi yêu cầu khác (playlist, khóa giải mã,
 * file MP4, đoạn theo khoảng byte) đi thẳng xuống [upstream] như không có lớp này.
 */
@OptIn(UnstableApi::class)
class SegmentReadAhead private constructor(
    private val upstream: DataSource.Factory,
    private val dir: File,
    private val listener: Listener,
) {
    /** Gọi từ luồng nền. */
    interface Listener {
        /** Đoạn thứ [index] mất trên máy chủ, trình phát đã nhận đoạn rỗng thay thế. */
        fun onSegmentSkipped(index: Int)
        fun onReadAheadLog(message: String)
    }

    val factory = DataSource.Factory { Source() }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val io: ExecutorService = Executors.newCachedThreadPool { Thread(it, "phim275-readahead").apply { isDaemon = true } }
    private val timer: ScheduledExecutorService =
        Executors.newSingleThreadScheduledExecutor { Thread(it, "phim275-readahead-timer").apply { isDaemon = true } }

    // Mọi trường dưới đây chỉ đọc / ghi khi giữ [lock].
    private val transferListeners = ArrayList<TransferListener>()
    private var urls: List<String> = emptyList()
    private var indexOf: Map<String, Int> = emptyMap()
    private val entries = HashMap<Int, Entry>()
    private var playhead = -1
    private var fileSeq = 0
    private var okCount = 0
    private val skipped = HashSet<Int>()
    private var cooldownUntilMs = 0L
    /** Số lần bị từ chối trong lúc đang mở hơn một kết nối (xem [ReadAheadPolicy.blamesParallel]). */
    private var refusals = 0
    /** Máy chủ không chịu tải song song → tới hết tập chỉ tải trước từng đoạn một, không gọi thêm kết nối. */
    private var singleOnly = false
    /** Mọi lần bị từ chối (để thống kê), số lần liên tiếp chưa xen được lần tải nào thành công, và lần gần nhất. */
    private var refusalsSeen = 0
    private var refusalStreak = 0
    private var lastRefusalMs = 0L
    /** Vừa bị từ chối: tới mốc này không mở thêm yêu cầu tải trước nào (đoạn trình phát đang chờ thì vẫn xin). */
    private var holdUntilMs = 0L
    private var disabled = false
    private var disabledWhy = ""
    private var released = false
    private var lastDirectUrl: String? = null
    /** Địa chỉ đang được trình phát tải thẳng (không qua bộ tải trước) — đoạn đầu tiên thường đi đường này. */
    private val directInFlight = HashSet<String>()
    /** Máy chủ thường mất bao lâu mới bắt đầu trả lời (trung bình trượt). */
    private var avgOpenMs = 800L
    private var lastPumpMs = 0L
    private var hedges = 0
    private var resumes = 0

    /** Mạng dư sức so với tốc độ phim cần — xem [setAmple]. */
    private var ample = false
    private var ampleLogged = false
    /** Trình phát đang thiếu đệm (mới mở, vừa tua, đứng hình) — xem [setUrgent]. */
    private var urgent = true
    private var urgentSinceMs = SystemClock.uptimeMillis()
    // Đo xem tải song song có nhanh hơn không: byte nhận được lúc chỉ một kết nối đang nhận / lúc nhiều kết nối cùng nhận.
    private var activeBodies = 0
    private var meterAtMs = 0L
    private var soloBytes = 0L
    private var soloMs = 0L
    private var multiBytes = 0L
    private var multiMs = 0L
    /** Kết luận hiện tại: tải song song có nhanh hơn một kết nối không (null = chưa đủ số liệu). */
    private var parallelWins: Boolean? = null

    private inner class Entry(val index: Int, val url: String) {
        val file = File(dir, "${fileSeq++}.seg")
        var written = 0L
        var length = C.LENGTH_UNSET.toLong()
        var headers: Map<String, List<String>> = emptyMap()
        var done = false
        /** Lỗi sau khi đã thử lại đủ số lần ([missing] = đoạn không còn trên máy chủ). */
        var error: IOException? = null
        var missing = false
        /** Đã báo lỗi "mất hẳn" cho trình phát (không được phép bỏ qua) — lần xin sau sẽ hỏi lại máy chủ. */
        var reported = false
        var settledAtMs = 0L
        var failures = 0
        var notFound = 0
        var retryAtMs = 0L
        var winner: Attempt? = null
        val attempts = ArrayList<Attempt>()
        var readers = 0
        var evicted = false
        /** Lúc kết nối được chọn bắt đầu nhận dữ liệu, và số byte đã có khi đó — để ước thời gian còn lại. */
        var bodySinceMs = 0L
        var bodyFromBytes = 0L
        /** Lần gần nhất nhận thêm được byte nào. */
        var progressAtMs = 0L
        /** Số byte đã có ở lần nối tiếp (vì máy chủ im lặng) gần nhất, và số lần nối tiếp liên tiếp không mang về gì. */
        var resumedAtBytes = -1L
        var fruitlessResumes = 0
        /** Tăng mỗi lần mở một lượt tải mới (không tính kết nối gọi thêm) — lịch gọi thêm của lượt cũ tự hủy. */
        var round = 0
    }

    /** Hỏng ở phía máy mình (không ghi được file tạm), không phải lỗi mạng. */
    private class StorageException(cause: IOException) : IOException("Không ghi được file tạm: ${cause.message}", cause)

    /** Danh sách địa chỉ các đoạn của tập đang phát theo đúng thứ tự (rỗng = không tải trước). Gọi từ luồng chính. */
    fun setPlaylist(list: List<String>) {
        lock.withLock {
            if (released || list == urls) return
            for (entry in entries.values.toList()) {
                entries.remove(entry.index)
                if (entry.readers == 0) evict(entry)
            }
            urls = list
            indexOf = HashMap<String, Int>(list.size * 2).also { map -> list.forEachIndexed { i, url -> map[url] = i } }
            skipped.clear()
            // Đoạn đầu tiên thường được xin trước khi danh sách tới đây → tải trước luôn từ đoạn kế nó.
            playhead = lastDirectUrl?.let { indexOf[it] }?.plus(1)?.takeIf { it < list.size } ?: -1
            // Tính giờ "cần gấp" từ lúc có danh sách, không phải từ lúc trình phát mới dựng (trang trả playlist chậm).
            if (urgent) urgentSinceMs = SystemClock.uptimeMillis()
            pump()
        }
    }

    /**
     * Trình phát báo đang thiếu đệm hay đã đủ. Thiếu đệm → dồn băng thông cho đoạn đang cần (trừ khi đã biết tải song
     * song nhanh hơn); đủ đệm → tải song song thoải mái. Gọi từ luồng chính.
     */
    fun setUrgent(value: Boolean) {
        lock.withLock {
            if (released || value == urgent) return
            urgent = value
            urgentSinceMs = SystemClock.uptimeMillis()
            changed.signalAll()
            pump()
        }
    }

    /**
     * Trình phát báo mạng dư sức so với tốc độ phim cần ([ReadAheadPolicy.linkIsAmple]) → tải song song ngay cả lúc đệm
     * thấp, để một kết nối lỡ chậm không kéo cả phim đứng theo. Gọi từ luồng chính.
     */
    fun setAmple(value: Boolean) {
        lock.withLock {
            if (released || value == ample) return
            ample = value
            if (value && !ampleLogged) {
                ampleLogged = true
                log("Mạng dư sức so với phim → tải song song ngay cả lúc đệm thấp")
            }
            pump()
        }
    }

    /** Lúc này các đoạn nhận dữ liệu lần lượt theo thứ tự (true) hay song song (false)? */
    private fun ordered(now: Long): Boolean = urgent && ReadAheadPolicy.orderedWhenUrgent(parallelWins, now - urgentSinceMs, ample)

    /** Ghi [bytes] vừa nhận vào đúng cột (một kết nối / nhiều kết nối) theo số kết nối đang nhận từ lần ghi trước. */
    private fun meter(now: Long, bytes: Int) {
        val dt = (now - meterAtMs).coerceIn(0, 5_000)
        meterAtMs = now
        if (activeBodies == 1) {
            soloMs += dt
            soloBytes += bytes
        } else if (activeBodies >= 2) {
            multiMs += dt
            multiBytes += bytes
        }
        // Số liệu gần đây nặng ký hơn (tốc độ máy chủ đổi theo giờ).
        if (soloMs > METER_WINDOW_MS) {
            soloMs /= 2
            soloBytes /= 2
        }
        if (multiMs > METER_WINDOW_MS) {
            multiMs /= 2
            multiBytes /= 2
        }
        val helps = ReadAheadPolicy.parallelHelps(soloBytes, soloMs, multiBytes, multiMs, parallelWins)
        if (helps != parallelWins) {
            parallelWins = helps
            val solo = soloBytes * 8.0 / soloMs / 1000
            val multi = multiBytes * 8.0 / multiMs / 1000
            log(String.format(Locale.US, "Một kết nối ~%.1f Mb/giây, song song ~%.1f Mb/giây → %s", solo, multi,
                if (helps == true) "tải song song cả khi đệm thấp" else "đệm thấp thì dồn cho đoạn đang cần"))
        }
    }

    /** Ước lượng (ms) đoạn đang tải này còn bao lâu nữa thì xong; âm = chưa ước được. */
    private fun remainingMs(entry: Entry, now: Long): Long {
        if (entry.winner == null || entry.length == C.LENGTH_UNSET.toLong()) return -1
        val elapsed = now - entry.bodySinceMs
        val got = entry.written - entry.bodyFromBytes
        if (elapsed < RATE_SAMPLE_MS || got <= 0) return -1
        return (entry.length - entry.written).coerceAtLeast(0) * elapsed / got
    }

    /** Một dòng cho bảng thông số, null = chưa có gì để nói. */
    fun stats(): String? {
        lock.withLock {
            if (urls.isEmpty()) return null
            if (disabled) return "Tải trước: tắt ($disabledWhy)"
            var ready = 0
            var readyBytes = 0L
            var loading = 0
            for (entry in entries.values) {
                if (entry.done) {
                    ready++
                    readyBytes += entry.written
                } else if (entry.attempts.isNotEmpty()) {
                    loading++
                }
            }
            val parts = ArrayList<String>(4)
            parts += "Tải trước: $ready đoạn sẵn (${String.format(Locale.US, "%.0f", readyBytes / 1_048_576.0)} MB), $loading đang tải"
            if (hedges > 0) parts += "gọi lại $hedges"
            if (resumes > 0) parts += "nối tiếp $resumes"
            if (refusalsSeen > 0) parts += "máy chủ từ chối $refusalsSeen lần" + if (singleOnly) " (tải từng đoạn một)" else ""
            if (skipped.isNotEmpty()) parts += "bỏ qua ${skipped.size} đoạn hỏng"
            return parts.joinToString(" · ")
        }
    }

    /** Trong [ms] mili giây vừa qua máy chủ có từ chối yêu cầu nào không (403 / 429 / 5xx)? */
    fun refusedWithin(ms: Long): Boolean =
        lock.withLock { lastRefusalMs != 0L && SystemClock.uptimeMillis() - lastRefusalMs <= ms }

    fun release() {
        lock.withLock {
            if (released) return
            released = true
            for (entry in entries.values) cancelAttempts(entry)
            entries.clear()
            changed.signalAll()
        }
        timer.shutdownNow()
        io.shutdown()
        // Xóa file tạm ngoài luồng chính; luồng tải nào còn kẹt trong một lần đọc mạng sẽ tự xóa file của nó khi thoát.
        Thread({ dir.deleteRecursively() }, "phim275-readahead-clean").start()
    }

    // ───────────────────────────── Lập lịch (đang giữ lock) ─────────────────────────────

    private fun log(message: String) = listener.onReadAheadLog(message)

    /** Nhật ký chi tiết từng đoạn — chỉ bật khi đang dò lỗi ([TRACE]). */
    private fun trace(message: () -> String) {
        if (TRACE) listener.onReadAheadLog(message())
    }

    private fun stateOf(entry: Entry?, now: Long): ReadAheadPolicy.State = when {
        entry == null -> ReadAheadPolicy.State.IDLE
        entry.done || entry.error != null -> ReadAheadPolicy.State.SETTLED
        entry.attempts.isNotEmpty() || entry.retryAtMs > now -> ReadAheadPolicy.State.BUSY
        else -> ReadAheadPolicy.State.IDLE
    }

    private fun pump() {
        if (released || playhead < 0 || urls.isEmpty()) return
        val now = SystemClock.uptimeMillis()
        var loading = 0
        var readyBytes = 0L
        for (entry in entries.values) {
            if (entry.attempts.isNotEmpty()) loading++
            if (entry.done && entry.index > playhead) readyBytes += entry.written
        }
        lastPumpMs = now
        val careful = disabled || singleOnly || now < cooldownUntilMs
        // Vừa bị từ chối: tạm ngưng mở yêu cầu tải trước mới, chỉ xin đoạn trình phát đang ngồi chờ.
        val hold = now < holdUntilMs
        // Đã tắt: chỉ còn phục vụ nốt đoạn trình phát đang đọc dở qua lớp này.
        var parallel = if (disabled || hold) 0 else if (careful) 1 else ReadAheadPolicy.PARALLEL
        if (!careful && ordered(now)) {
            // Đệm thấp: tải lần lượt, chỉ gửi yêu cầu đoạn kế khi mọi đoạn đang tải đều sắp xong.
            var mayOpen = directInFlight.none { it in indexOf }
            if (mayOpen) {
                for (entry in entries.values) {
                    if (entry.attempts.isNotEmpty() && !ReadAheadPolicy.mayOpenNext(remainingMs(entry, now), avgOpenMs)) {
                        mayOpen = false
                        break
                    }
                }
            }
            parallel = minOf(parallel, if (mayOpen) loading + 1 else loading)
        }
        val start = ReadAheadPolicy.toStart(
            playhead, urls.size, loading, readyBytes, parallel,
            window = if (disabled || hold) 0 else ReadAheadPolicy.WINDOW_SEGMENTS,
            demanded = (entries[playhead]?.readers ?: 0) > 0,
        ) { stateOf(entries[it], now) }
        for (index in start) {
            val entry = entries.getOrPut(index) { Entry(index, urls[index]) }
            startAttempt(entry, hedge = false)
        }
    }

    private fun pumpLater(delayMs: Long) {
        if (released) return
        try {
            timer.schedule({ lock.withLock { pump() } }, delayMs + 20, TimeUnit.MILLISECONDS)
        } catch (_: RuntimeException) { // vừa đóng
        }
    }

    private fun startAttempt(entry: Entry, hedge: Boolean) {
        val attempt = Attempt(entry)
        entry.attempts += attempt
        try {
            io.execute(attempt)
        } catch (_: RuntimeException) {
            entry.attempts -= attempt
            return
        }
        if (!hedge) scheduleHedge(entry, ++entry.round, 0)
    }

    /** Máy chủ im lặng quá lâu → thêm một kết nối cho cùng đoạn (tối đa ba kết nối một đoạn). */
    private fun scheduleHedge(entry: Entry, round: Int, step: Int) {
        val after = ReadAheadPolicy.HEDGE_AFTER_MS
        if (step >= after.size || released) return
        val delay = after[step] - if (step > 0) after[step - 1] else 0L
        try {
            timer.schedule({
                lock.withLock {
                    if (released || entry.evicted || entry.done || entry.error != null || entry.round != round) return@withLock
                    if (entry.winner != null || entry.attempts.isEmpty() || entry.attempts.size > step + 1) return@withLock
                    if (disabled || singleOnly || SystemClock.uptimeMillis() < cooldownUntilMs) return@withLock
                    hedges++
                    log("Đoạn ${entry.index + 1}: máy chủ chưa trả lời sau ${after[step] / 1000} giây → gọi thêm một kết nối")
                    startAttempt(entry, hedge = true)
                    scheduleHedge(entry, round, step + 1)
                }
            }, delay, TimeUnit.MILLISECONDS)
        } catch (_: RuntimeException) { // vừa đóng
        }
    }

    /** Kết nối đang nhận dữ liệu mà im bặt quá lâu → bỏ nó, nối tiếp từ byte đang dở bằng một kết nối mới. */
    private fun watchBody(entry: Entry, attempt: Attempt, delayMs: Long) {
        if (released) return
        try {
            timer.schedule({
                lock.withLock {
                    if (released || entry.evicted || entry.done || entry.winner !== attempt || attempt.cancelled) return@withLock
                    val now = SystemClock.uptimeMillis()
                    val idle = now - entry.progressAtMs
                    if (idle < ReadAheadPolicy.BODY_STALL_MS) {
                        watchBody(entry, attempt, ReadAheadPolicy.BODY_STALL_MS - idle)
                        return@withLock
                    }
                    // Kết nối cũ còn kẹt trong lần đọc mạng; khi thoát ra nó thấy cancelled và tự đóng.
                    attempt.cancelled = true
                    stopReceiving(attempt, now)
                    entry.attempts.remove(attempt)
                    entry.winner = null
                    entry.fruitlessResumes =
                        ReadAheadPolicy.fruitlessResumes(entry.fruitlessResumes, entry.written, entry.resumedAtBytes)
                    entry.resumedAtBytes = entry.written
                    if (ReadAheadPolicy.giveUpResuming(entry.fruitlessResumes)) {
                        // Nối tiếp mấy lần liền vẫn không nhích: báo cho trình phát như một lần quá hạn đọc thường lệ
                        // (nó tự thử lại rồi nạp lại), chứ không nối mãi để người xem chờ vô hạn mà không có thông báo.
                        entry.error = HttpDataSource.HttpDataSourceException(
                            "Máy chủ ngừng gửi dữ liệu giữa chừng",
                            DataSpec.Builder().setUri(entry.url).setPosition(entry.written).build(),
                            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
                            HttpDataSource.HttpDataSourceException.TYPE_READ,
                        )
                        entry.settledAtMs = now
                        log("Đoạn ${entry.index + 1}: nối tiếp ${entry.fruitlessResumes} lần vẫn không nhận thêm được dữ liệu → báo lỗi cho trình phát")
                        pump()
                    } else {
                        log("Đoạn ${entry.index + 1}: máy chủ ngừng gửi giữa chừng ${idle / 1000} giây → nối tiếp bằng kết nối mới")
                        startAttempt(entry, hedge = false)
                    }
                    changed.signalAll()
                }
            }, delayMs + 50, TimeUnit.MILLISECONDS)
        } catch (_: RuntimeException) { // vừa đóng
        }
    }

    private fun stopReceiving(attempt: Attempt, now: Long) {
        if (!attempt.receiving) return
        attempt.receiving = false
        meter(now, 0)
        activeBodies--
    }

    private fun disable(why: String, message: String) {
        if (disabled) return
        disabled = true
        disabledWhy = why
        log(message)
    }

    private fun cancelAttempts(entry: Entry) {
        for (attempt in entry.attempts) attempt.cancelled = true
        entry.attempts.clear()
        entry.winner = null
    }

    private fun evict(entry: Entry) {
        entry.evicted = true
        cancelAttempts(entry)
        if (entries[entry.index] === entry) entries.remove(entry.index)
        entry.file.delete()
    }

    private fun inWindow(index: Int) = index >= playhead && index <= playhead + ReadAheadPolicy.WINDOW_SEGMENTS

    /** Một lần tải vừa hỏng. [won] = lần này đã là lần được chọn (đang nhận dữ liệu). */
    private fun onAttemptFailed(attempt: Attempt, won: Boolean, e: IOException) {
        val entry = attempt.entry
        if (attempt.cancelled || released || entry.evicted) return
        if (!won && (entry.winner != null || entry.attempts.any { it !== attempt })) return // kết nối khác lo tiếp
        val now = SystemClock.uptimeMillis()
        val status = (e as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: 0
        val orphan = entries[entry.index] !== entry // playlist đã đổi, chỉ còn trình phát đang đọc dở
        when {
            orphan -> entry.error = e
            !won && ReadAheadPolicy.isMissing(status) -> {
                entry.notFound++
                if (entry.notFound >= ReadAheadPolicy.NOT_FOUND_CONFIRM) {
                    entry.error = e
                    entry.missing = true
                    log("Đoạn ${entry.index + 1} không còn trên máy chủ (HTTP $status)")
                } else {
                    entry.retryAtMs = now + ReadAheadPolicy.NOT_FOUND_RETRY_MS
                    pumpLater(ReadAheadPolicy.NOT_FOUND_RETRY_MS)
                }
            }
            else -> {
                entry.failures++
                val patient = ReadAheadPolicy.isThrottle(status)
                if (ReadAheadPolicy.isRefusal(status)) {
                    // Số kết nối đang mở tới máy chủ lúc bị từ chối: gồm cả lần này (chưa gỡ khỏi attempts) và đoạn
                    // trình phát đang tự tải thẳng.
                    val open = entries.values.sumOf { it.attempts.size } + directInFlight.count { it in indexOf }
                    refusalsSeen++
                    refusalStreak++
                    lastRefusalMs = now
                    cooldownUntilMs = now + ReadAheadPolicy.COOLDOWN_MS
                    val hold = ReadAheadPolicy.refusalHoldMs(refusalStreak)
                    holdUntilMs = now + hold
                    pumpLater(hold)
                    log("Đoạn ${entry.index + 1}: máy chủ từ chối (HTTP $status), lần ${entry.failures} · đang mở $open kết nối")
                    if (ReadAheadPolicy.blamesParallel(open) && !singleOnly && ++refusals > ReadAheadPolicy.MAX_REFUSALS) {
                        singleOnly = true
                        log("Máy chủ từ chối nhiều lần lúc tải song song (HTTP $status) → từ giờ tải trước từng đoạn một")
                    }
                }
                if (entry.failures >= if (patient) ReadAheadPolicy.MAX_THROTTLE_FAILURES else ReadAheadPolicy.MAX_FAILURES) {
                    entry.error = e
                    log("Đoạn ${entry.index + 1}: tải hỏng ${entry.failures} lần (${describe(e)})")
                } else {
                    val delay = if (patient) {
                        ReadAheadPolicy.throttleRetryDelayMs(entry.failures, waited = entry.readers > 0, retryAfterSec = retryAfterSec(e))
                    } else {
                        ReadAheadPolicy.retryDelayMs(entry.failures)
                    }
                    entry.retryAtMs = now + delay
                    pumpLater(delay)
                }
            }
        }
        if (entry.error != null) entry.settledAtMs = now
        changed.signalAll()
    }

    /** Tên lớp lỗi của Media3 bị rút gọn trong bản phát hành ("yt") → lỗi HTTP thì ghi thẳng mã trạng thái. */
    private fun describe(e: IOException): String =
        (e as? HttpDataSource.InvalidResponseCodeException)?.let { "HTTP ${it.responseCode}" } ?: "${e.javaClass.simpleName}: ${e.message}"

    /** Máy chủ bảo chờ bao nhiêu giây (tiêu đề Retry-After dạng số); 0 = không nói. */
    private fun retryAfterSec(e: IOException): Int {
        val headers = (e as? HttpDataSource.InvalidResponseCodeException)?.headerFields ?: return 0
        for (header in headers) {
            val name: String? = header.key
            if (name.equals("Retry-After", ignoreCase = true)) return header.value.firstOrNull()?.trim()?.toIntOrNull() ?: 0
        }
        return 0
    }

    /** Không ghi được file tạm (đĩa đầy / hỏng): thôi tải trước, trình phát thử lại sẽ đi thẳng xuống mạng. */
    private fun onStorageFailed(attempt: Attempt, e: StorageException) {
        disable("không ghi được file tạm", "${e.message} → thôi tải trước, tải thẳng như thường")
        val entry = attempt.entry
        if (attempt.cancelled || released || entry.evicted) return
        entry.error = e
        entry.settledAtMs = SystemClock.uptimeMillis()
        changed.signalAll()
    }

    // ───────────────────────────── Một lần tải ─────────────────────────────

    private inner class Attempt(val entry: Entry) : Runnable {
        @Volatile
        var cancelled = false
        /** Đang là kết nối nhận dữ liệu của đoạn (đã tính vào [activeBodies]). Chỉ đọc / ghi khi giữ lock. */
        var receiving = false

        override fun run() {
            val source = upstream.createDataSource()
            var out: RandomAccessFile? = null
            var won = false
            val startedMs = SystemClock.uptimeMillis()
            try {
                val offset = lock.withLock {
                    if (cancelled || released) return
                    for (transferListener in transferListeners) source.addTransferListener(transferListener)
                    entry.written
                }
                val length = source.open(DataSpec.Builder().setUri(entry.url).setPosition(offset).build())
                lock.withLock {
                    if (cancelled || released || entry.winner != null || entry.written != offset) return
                    entry.winner = this
                    won = true
                    receiving = true
                    if (offset == 0L) entry.headers = source.responseHeaders
                    if (length != C.LENGTH_UNSET.toLong()) entry.length = offset + length
                    for (other in entry.attempts) if (other !== this) other.cancelled = true
                    entry.attempts.retainAll { it === this }
                    okCount++
                    refusalStreak = 0
                    if (offset > 0) resumes++
                    val now = SystemClock.uptimeMillis()
                    entry.bodySinceMs = now
                    entry.bodyFromBytes = offset
                    entry.progressAtMs = now
                    meter(now, 0)
                    activeBodies++
                    watchBody(entry, this, ReadAheadPolicy.BODY_STALL_MS)
                    val waited = now - startedMs
                    avgOpenMs = (avgOpenMs * 3 + waited.coerceAtMost(MAX_OPEN_SAMPLE_MS)) / 4
                    trace { "· đoạn ${entry.index + 1}: máy chủ trả lời sau ${waited}ms, dài ${entry.length} byte, từ byte $offset" }
                    if (waited >= SLOW_OPEN_MS) log("Đoạn ${entry.index + 1}: máy chủ trả lời sau ${waited / 100 / 10.0} giây")
                    changed.signalAll()
                }
                // Ghi đúng vị trí byte (không "ghi nối đuôi"): kết nối bị bỏ vì im lặng có lỡ ghi thêm vài byte cuối
                // thì cũng rơi đúng chỗ kết nối mới sẽ ghi lại y hệt, file không bao giờ lệch.
                val file = try {
                    RandomAccessFile(entry.file, "rw").also {
                        out = it
                        it.seek(offset)
                    }
                } catch (e: IOException) {
                    throw StorageException(e)
                }
                val buffer = ByteArray(BUFFER_BYTES)
                while (true) {
                    if (cancelled) return
                    val n = source.read(buffer, 0, buffer.size)
                    if (n == C.RESULT_END_OF_INPUT) break
                    if (n <= 0) continue
                    try {
                        file.write(buffer, 0, n)
                    } catch (e: IOException) {
                        throw StorageException(e)
                    }
                    lock.withLock {
                        if (cancelled || released) return
                        val now = SystemClock.uptimeMillis()
                        meter(now, n)
                        if (entry.written == offset) trace { "· đoạn ${entry.index + 1}: lần nhận đầu $n byte" }
                        entry.written += n
                        entry.progressAtMs = now
                        changed.signalAll()
                        // Đang tải lần lượt: đoạn này sắp xong thì tới lúc gửi yêu cầu cho đoạn kế.
                        if (urgent && now - lastPumpMs >= PUMP_EVERY_MS) pump()
                    }
                }
                lock.withLock {
                    if (cancelled || released) return
                    entry.done = true
                    entry.length = entry.written
                    entry.failures = 0
                    trace { "· đoạn ${entry.index + 1}: tải xong ${entry.written} byte sau ${SystemClock.uptimeMillis() - startedMs}ms" }
                    changed.signalAll()
                }
            } catch (e: StorageException) {
                lock.withLock { onStorageFailed(this, e) }
            } catch (e: IOException) {
                lock.withLock { onAttemptFailed(this, won, e) }
            } catch (e: RuntimeException) {
                lock.withLock { onAttemptFailed(this, won, IOException(e)) }
            } finally {
                try {
                    source.close()
                } catch (_: Exception) {
                }
                try {
                    out?.close()
                } catch (_: Exception) {
                }
                lock.withLock {
                    stopReceiving(this, SystemClock.uptimeMillis())
                    entry.attempts.remove(this)
                    if (entry.winner === this && !entry.done) entry.winner = null
                    if (released || entry.evicted) entry.file.delete()
                    pump()
                    changed.signalAll()
                }
            }
        }
    }

    // ───────────────────────────── Phía trình phát ─────────────────────────────

    /** Đoạn trình phát vừa xin: lấy (hoặc tạo) mục tải của nó và dời cửa sổ tải trước tới đó. null = không thuộc danh sách. */
    private fun acquire(spec: DataSpec): Entry? {
        lock.withLock {
            return acquireLocked(spec)
        }
    }

    private fun acquireLocked(spec: DataSpec): Entry? {
        if (released) return null
        val url = spec.uri.toString()
        val index = indexOf[url]
        if (index == null || disabled || spec.httpMethod != DataSpec.HTTP_METHOD_GET || spec.length != C.LENGTH_UNSET.toLong()) {
            lastDirectUrl = url
            return null
        }
        playhead = index
        for (entry in entries.values.toList()) if (!inWindow(entry.index) && entry.readers == 0) evict(entry)
        val now = SystemClock.uptimeMillis()
        var entry = entries[index]
        if (entry != null && entry.error != null) {
            // Trình phát xin lại sau lỗi: lỗi đường truyền → thử tiếp từ chỗ đang dở; "mất hẳn" mà đã phải báo lỗi
            // (không được bỏ qua) → hỏi lại máy chủ nếu kết luận đã cũ, biết đâu chỉ là trục trặc nhất thời.
            if (!entry.missing) {
                entry.error = null
                entry.failures = 0
                entry.retryAtMs = 0
                entry.resumedAtBytes = -1
                entry.fruitlessResumes = 0
            } else if (entry.reported && now - entry.settledAtMs > MISSING_RECHECK_MS) {
                evict(entry)
                entry = null
            }
        }
        if (entry == null) {
            entry = Entry(index, urls[index])
            entries[index] = entry
        }
        entry.readers++
        // Đoạn này đang thong thả chờ xin lại (bị bảo "chậm lại" lúc còn là tải trước) mà trình phát đã tới ngồi chờ → xin lại sớm.
        if (entry.retryAtMs > now + DEMAND_RETRY_MS) {
            entry.retryAtMs = now + DEMAND_RETRY_MS
            pumpLater(DEMAND_RETRY_MS)
        }
        pump()
        return entry
    }

    /** Trình phát đọc xong (hoặc bỏ dở) một đoạn. [consumed] = đã đọc trọn → dời cửa sổ tải trước sang đoạn kế. */
    private fun unpin(entry: Entry, consumed: Boolean) {
        lock.withLock {
            entry.readers--
            if (entry.readers > 0) return
            val current = entries[entry.index] === entry
            if (consumed && current && playhead <= entry.index) playhead = entry.index + 1
            if (consumed || !current || !inWindow(entry.index)) evict(entry)
            pump()
        }
    }

    private fun missingRun(index: Int): Int {
        var run = 1
        var i = index - 1
        while (i in skipped) {
            run++
            i--
        }
        return run
    }

    private fun await(ms: Long) {
        try {
            changed.await(ms, TimeUnit.MILLISECONDS)
        } catch (_: InterruptedException) { // ExoPlayer hủy lần tải (tua, đóng)
            Thread.currentThread().interrupt()
            throw InterruptedIOException()
        }
    }

    private inner class Source : DataSource {
        private val network = upstream.createDataSource()
        private var direct = false
        private var entry: Entry? = null
        private var input: RandomAccessFile? = null
        private var position = 0L
        private var empty = false
        private var uri: Uri? = null
        private var directUrl: String? = null
        private var served = 0L

        override fun addTransferListener(transferListener: TransferListener) {
            lock.withLock { if (transferListener !in transferListeners) transferListeners += transferListener }
            network.addTransferListener(transferListener)
        }

        override fun open(dataSpec: DataSpec): Long {
            uri = dataSpec.uri
            val entry = acquire(dataSpec)
            served = 0
            if (entry == null) {
                direct = true
                val url = dataSpec.uri.toString()
                directUrl = url
                val listed = lock.withLock {
                    directInFlight += url
                    indexOf[url]
                }
                trace { "→ tải thẳng ${listed?.let { "đoạn ${it + 1}" } ?: "…${url.takeLast(36)}"} từ byte ${dataSpec.position}" }
                return network.open(dataSpec)
            }
            this.entry = entry
            position = dataSpec.position
            val askedMs = SystemClock.uptimeMillis()
            val decideBy = askedMs + SKIP_DECISION_MS
            val length = lock.withLock {
                while (true) {
                    if (released) throw IOException("Trình phát đã đóng")
                    if (entry.winner != null || entry.done || position < entry.written) break
                    val error = entry.error
                    if (error != null) {
                        if (!entry.missing) throw error
                        // Chưa đoạn nào tải được: chờ các đoạn kế trả lời đã, kẻo nhầm "địa chỉ hết hạn" thành "mất một đoạn".
                        val othersPending = entries.values.any { it !== entry && it.attempts.isNotEmpty() && it.winner == null }
                        if (okCount == 0 && othersPending && SystemClock.uptimeMillis() < decideBy) {
                            await(300)
                            continue
                        }
                        val before = skipped.size - if (entry.index in skipped) 1 else 0
                        if (!ReadAheadPolicy.maySkipMissing(okCount, missingRun(entry.index), before, urls.size)) {
                            entry.reported = true
                            throw error
                        }
                        skipped += entry.index
                        empty = true
                        break
                    }
                    await(500)
                }
                trace {
                    "→ trình phát đọc đoạn ${entry.index + 1} từ byte $position: đã có ${entry.written}/${entry.length} byte" +
                        "${if (entry.done) " (đủ)" else ""}${if (empty) " (bỏ qua)" else ""}, chờ ${SystemClock.uptimeMillis() - askedMs}ms"
                }
                if (empty) 0L else if (entry.length != C.LENGTH_UNSET.toLong()) maxOf(0L, entry.length - position) else C.LENGTH_UNSET.toLong()
            }
            if (empty) listener.onSegmentSkipped(entry.index)
            return length
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (direct) return network.read(buffer, offset, length).also { if (it > 0) served += it }
            if (length == 0) return 0
            val entry = this.entry
            if (empty || entry == null) return C.RESULT_END_OF_INPUT
            val available = lock.withLock {
                while (true) {
                    if (released) throw IOException("Trình phát đã đóng")
                    if (position < entry.written) break
                    if (entry.done) return C.RESULT_END_OF_INPUT
                    entry.error?.let { throw it }
                    await(500)
                }
                minOf(length.toLong(), entry.written - position).toInt()
            }
            val file = input ?: RandomAccessFile(entry.file, "r").also {
                it.seek(position)
                input = it
            }
            val n = file.read(buffer, offset, available)
            if (n < 0) throw IOException("File tạm của đoạn ${entry.index + 1} bị hụt")
            if (served == 0L) {
                trace { "· đoạn ${entry.index + 1}: trình phát đọc lần đầu $n byte (xin $length), mở đầu ${buffer.copyOfRange(offset, offset + minOf(n, 4)).joinToString("") { "%02x".format(it) }}" }
            }
            served += n
            position += n
            return n
        }

        override fun getUri(): Uri? = if (direct) network.uri else uri

        override fun getResponseHeaders(): Map<String, List<String>> {
            if (direct) return network.responseHeaders
            val entry = this.entry ?: return emptyMap()
            return lock.withLock { entry.headers }
        }

        override fun close() {
            if (direct) {
                direct = false
                try {
                    network.close()
                } finally {
                    lock.withLock {
                        directUrl?.let { directInFlight -= it }
                        directUrl = null
                        pump()
                    }
                    trace { "← xong tải thẳng: $served byte" }
                }
                return
            }
            try {
                input?.close()
            } catch (_: IOException) {
            }
            input = null
            val entry = this.entry ?: return
            this.entry = null
            val consumed = empty || lock.withLock { entry.done && position >= entry.written }
            empty = false
            trace { "← trình phát đóng đoạn ${entry.index + 1}: đã đọc $served byte, ${if (consumed) "trọn đoạn" else "còn dở"}" }
            unpin(entry, consumed)
        }
    }

    companion object {
        /** Bật để ghi nhật ký từng đoạn (dò lỗi trên máy thật); bản phát hành để tắt. */
        private const val TRACE = false
        private const val BUFFER_BYTES = 64 * 1024
        private const val METER_WINDOW_MS = 20_000L
        private const val RATE_SAMPLE_MS = 250L
        private const val PUMP_EVERY_MS = 150L
        private const val MAX_OPEN_SAMPLE_MS = 5_000L
        private const val SLOW_OPEN_MS = 3_000L
        private const val SKIP_DECISION_MS = 8_000L
        private const val MISSING_RECHECK_MS = 5_000L
        private const val DEMAND_RETRY_MS = 500L

        /**
         * null = không tải trước được (ổ đĩa gần đầy / không tạo được thư mục tạm) → dùng thẳng [upstream].
         * Dọn luôn file tạm còn sót của lần phát trước (app bị tắt giữa chừng).
         */
        fun create(context: Context, upstream: DataSource.Factory, listener: Listener): SegmentReadAhead? {
            return try {
                val root = File(context.cacheDir, "readahead")
                root.listFiles()?.forEach { it.deleteRecursively() }
                val dir = File(root, java.lang.Long.toString(System.nanoTime(), 36))
                if (!dir.mkdirs() || root.usableSpace < ReadAheadPolicy.MIN_FREE_BYTES) {
                    dir.delete()
                    null
                } else {
                    SegmentReadAhead(upstream, dir, listener)
                }
            } catch (_: RuntimeException) {
                null
            }
        }
    }
}
