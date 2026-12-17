package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import phim275.tv.com.data.ReadAheadPolicy.State

class ReadAheadPolicyTest {

    private fun start(
        playhead: Int, total: Int = 100, loading: Int = 0, readyBytes: Long = 0, parallel: Int = 3,
        window: Int = 5, states: Map<Int, State> = emptyMap(),
    ) = ReadAheadPolicy.toStart(playhead, total, loading, readyBytes, parallel, window) { states[it] ?: State.IDLE }

    @Test
    fun `luc dau tai doan dang doc va hai doan ke`() {
        assertEquals(listOf(10, 11, 12), start(10))
    }

    @Test
    fun `khong vuot so ket noi song song`() {
        // đoạn 10 và 11 đang tải → chỉ còn một chỗ, dành cho đoạn gần nhất chưa tải
        assertEquals(listOf(12), start(10, loading = 2, states = mapOf(10 to State.BUSY, 11 to State.BUSY)))
        assertEquals(emptyList<Int>(), start(10, loading = 3, states = mapOf(10 to State.BUSY, 11 to State.BUSY, 12 to State.BUSY)))
    }

    @Test
    fun `doan trinh phat dang doc luon duoc tai du da het cho`() {
        // tua tới đoạn 40 trong lúc ba đoạn cũ còn đang tải dở
        assertEquals(listOf(40), start(40, loading = 3))
        // …và dù phần tải sẵn đã đầy
        assertEquals(listOf(40), start(40, readyBytes = ReadAheadPolicy.WINDOW_BYTES))
    }

    @Test
    fun `bo qua doan da xong va khong ra ngoai cua so`() {
        val done = (10..13).associateWith { State.SETTLED }
        assertEquals(listOf(14, 15), start(10, states = done))
        val all = (10..15).associateWith { State.SETTLED }
        assertEquals(emptyList<Int>(), start(10, states = all)) // đoạn 16 nằm ngoài cửa sổ 5 đoạn
    }

    @Test
    fun `cuoi tap va ngoai danh sach`() {
        assertEquals(listOf(98, 99), start(98))
        assertEquals(emptyList<Int>(), start(100))
        assertEquals(emptyList<Int>(), start(-1))
    }

    @Test
    fun `may chu tu choi thi chi tai mot doan`() {
        assertEquals(listOf(10), start(10, parallel = 1))
        assertEquals(emptyList<Int>(), start(10, parallel = 1, loading = 1, states = mapOf(10 to State.BUSY)))
        // đã tắt tải trước (cửa sổ 0): chỉ đoạn đang đọc
        assertEquals(listOf(10), start(10, parallel = 1, window = 0))
    }

    @Test
    fun `phan loai ma tra loi`() {
        assertTrue(ReadAheadPolicy.isMissing(404))
        assertTrue(ReadAheadPolicy.isMissing(410))
        assertFalse(ReadAheadPolicy.isMissing(403))
        assertTrue(ReadAheadPolicy.isRefusal(429))
        assertTrue(ReadAheadPolicy.isRefusal(403))
        assertTrue(ReadAheadPolicy.isRefusal(503))
        assertFalse(ReadAheadPolicy.isRefusal(404))
        assertFalse(ReadAheadPolicy.isRefusal(0)) // rớt mạng, hết giờ
    }

    @Test
    fun `chi bo qua doan mat khi luong con song`() {
        // 163 đoạn, vài đoạn 404 rải rác như kho thật
        assertTrue(ReadAheadPolicy.maySkipMissing(okCount = 20, missingRun = 1, skipped = 0, total = 163))
        assertTrue(ReadAheadPolicy.maySkipMissing(okCount = 20, missingRun = 3, skipped = 5, total = 163))
        // chưa đoạn nào tải được → có thể địa chỉ đã hết hạn: phải báo lỗi
        assertFalse(ReadAheadPolicy.maySkipMissing(okCount = 0, missingRun = 1, skipped = 0, total = 163))
        // mất cả chuỗi dài
        assertFalse(ReadAheadPolicy.maySkipMissing(okCount = 20, missingRun = 4, skipped = 3, total = 163))
        // đã bỏ qua quá nhiều (hơn 10% số đoạn)
        assertFalse(ReadAheadPolicy.maySkipMissing(okCount = 100, missingRun = 1, skipped = 16, total = 163))
        // tập ngắn vẫn cho bỏ vài đoạn
        assertTrue(ReadAheadPolicy.maySkipMissing(okCount = 5, missingRun = 1, skipped = 3, total = 12))
        assertFalse(ReadAheadPolicy.maySkipMissing(okCount = 5, missingRun = 1, skipped = 4, total = 12))
    }

    @Test
    fun `thu lai gian dan`() {
        assertEquals(500L, ReadAheadPolicy.retryDelayMs(1))
        assertEquals(1_000L, ReadAheadPolicy.retryDelayMs(2))
        assertEquals(500L, ReadAheadPolicy.retryDelayMs(0))
        assertTrue(ReadAheadPolicy.HEDGE_AFTER_MS[0] < ReadAheadPolicy.HEDGE_AFTER_MS[1])
    }

    @Test
    fun `tai song song co nhanh hon khong`() {
        // chưa đủ số liệu
        assertNull(ReadAheadPolicy.parallelHelps(soloBytes = 1_000_000, soloMs = 1_000, multiBytes = 9_000_000, multiMs = 3_000))
        assertNull(ReadAheadPolicy.parallelHelps(soloBytes = 3_000_000, soloMs = 3_000, multiBytes = 0, multiMs = 0))
        // máy chủ bóp từng kết nối: một kết nối 1 MB/giây, ba kết nối 2,6 MB/giây
        assertEquals(true, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 7_800_000, 3_000))
        // đường truyền là chỗ nghẽn: song song vẫn chừng ấy
        assertEquals(false, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 3_100_000, 3_000))
        assertEquals(false, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 3_900_000, 3_000)) // nhanh hơn 30% chưa đáng
    }

    @Test
    fun `da ket luan thi chi doi y khi so do lech han`() {
        // quanh ngưỡng (nhanh hơn 30–50%): giữ kết luận cũ
        assertEquals(true, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 3_900_000, 3_000, previous = true))
        assertEquals(false, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 4_500_000, 3_000, previous = false))
        // lệch hẳn: đổi
        assertEquals(false, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 3_300_000, 3_000, previous = true))
        assertEquals(true, ReadAheadPolicy.parallelHelps(3_000_000, 3_000, 5_400_000, 3_000, previous = false))
        // chưa đủ số liệu: giữ
        assertEquals(true, ReadAheadPolicy.parallelHelps(1_000_000, 1_000, 0, 0, previous = true))
        assertEquals(false, ReadAheadPolicy.parallelHelps(1_000_000, 1_000, 0, 0, previous = false))
    }

    @Test
    fun `dem thap thi don cho doan dang can tru khi song song nhanh hon`() {
        assertTrue(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = null, urgentForMs = 0))
        assertTrue(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = null, urgentForMs = 11_000))
        // lần lượt mãi vẫn thiếu đệm → thử song song
        assertFalse(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = null, urgentForMs = 12_000))
        assertFalse(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = true, urgentForMs = 0))
        assertTrue(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = false, urgentForMs = 60_000))
    }

    @Test
    fun `doan dau cua so chi bat buoc khi trinh phat dang cho no`() {
        // Trình phát đang tự tải thẳng đoạn trước đó, đang dồn băng thông (parallel = 0) → chưa xin đoạn nào.
        assertEquals(
            emptyList<Int>(),
            ReadAheadPolicy.toStart(playhead = 1, total = 10, loading = 0, readyBytes = 0, parallel = 0, demanded = false) {
                ReadAheadPolicy.State.IDLE
            },
        )
        // Trình phát đang ngồi chờ đoạn đó → tải ngay dù hết suất.
        assertEquals(
            listOf(1),
            ReadAheadPolicy.toStart(playhead = 1, total = 10, loading = 0, readyBytes = 0, parallel = 0, demanded = true) {
                ReadAheadPolicy.State.IDLE
            },
        )
        // Không ai chờ nhưng còn suất → vẫn tải trước như thường.
        assertEquals(
            listOf(1, 2),
            ReadAheadPolicy.toStart(playhead = 1, total = 10, loading = 1, readyBytes = 0, parallel = 3, demanded = false) {
                ReadAheadPolicy.State.IDLE
            },
        )
    }

    @Test
    fun `dem thap thi xin doan ke khi doan truoc sap xong`() {
        // máy chủ thường mất 0,8 giây mới trả lời → xin đoạn kế khi đoạn trước còn chừng ấy nữa là xong
        assertTrue(ReadAheadPolicy.mayOpenNext(remainingMs = 600, openMs = 800))
        assertTrue(ReadAheadPolicy.mayOpenNext(remainingMs = 1_000, openMs = 800))
        assertFalse(ReadAheadPolicy.mayOpenNext(remainingMs = 2_500, openMs = 800))
        // chưa ước được thời gian còn lại (chưa có phản hồi / không rõ kích thước) → chờ
        assertFalse(ReadAheadPolicy.mayOpenNext(remainingMs = -1, openMs = 800))
        assertTrue(ReadAheadPolicy.mayOpenNext(remainingMs = 0, openMs = 0))
    }

    @Test
    fun `goi y doi muc chat luong khi dung hinh nhieu lan`() {
        val now = 1_000_000L
        val three = listOf(now - 100_000, now - 50_000, now - 1_000)
        assertTrue(ReadAheadPolicy.shouldHintOtherQuality(three, now, lastHintMs = 0, hasOtherQuality = true))
        // trang chỉ có một mức → không có gì để gợi ý
        assertFalse(ReadAheadPolicy.shouldHintOtherQuality(three, now, lastHintMs = 0, hasOtherQuality = false))
        // mới gợi ý xong
        assertFalse(ReadAheadPolicy.shouldHintOtherQuality(three, now, lastHintMs = now - 60_000, hasOtherQuality = true))
        // hai lần thì chưa
        assertFalse(ReadAheadPolicy.shouldHintOtherQuality(three.drop(1), now, lastHintMs = 0, hasOtherQuality = true))
        // lần cũ đã ngoài 3 phút
        assertFalse(ReadAheadPolicy.shouldHintOtherQuality(listOf(now - 400_000, now - 50_000, now - 1_000), now, 0, true))
    }

    @Test
    fun `mang du suc so voi phim thi tai song song ca luc dem thap`() {
        // Phim ~7 Mb/giây, mạng đo được 58 Mb/giây: dư sức.
        assertTrue(ReadAheadPolicy.linkIsAmple(bandwidthBps = 58_000_000, mediaBitrateBps = 7_000_000))
        // Mạng chỉ gấp đôi tốc độ phim: chia ba thì đoạn đang cần về chậm hơn cả tốc độ xem.
        assertFalse(ReadAheadPolicy.linkIsAmple(bandwidthBps = 14_000_000, mediaBitrateBps = 7_000_000))
        // Chưa đo được gì thì chưa kết luận.
        assertFalse(ReadAheadPolicy.linkIsAmple(bandwidthBps = 58_000_000, mediaBitrateBps = 0))
        assertFalse(ReadAheadPolicy.linkIsAmple(bandwidthBps = 0, mediaBitrateBps = 7_000_000))
        // Dư sức thì không dè sẻn nữa, kể cả khi số đo cũ bảo "tải song song không nhanh hơn" hay chưa có số đo.
        assertFalse(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = false, urgentForMs = 0, ample = true))
        assertFalse(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = null, urgentForMs = 0, ample = true))
        // Không dư sức: giữ nguyên cách quyết định cũ.
        assertTrue(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = false, urgentForMs = 0, ample = false))
        assertTrue(ReadAheadPolicy.orderedWhenUrgent(parallelHelps = null, urgentForMs = 3_000, ample = false))
    }

    @Test
    fun `bi tu choi luc chi mo mot ket noi thi khong do tai song song`() {
        assertFalse(ReadAheadPolicy.blamesParallel(connectionsOpen = 1))
        assertTrue(ReadAheadPolicy.blamesParallel(connectionsOpen = 2))
        assertTrue(ReadAheadPolicy.blamesParallel(connectionsOpen = 3))
    }

    @Test
    fun `may chu bao cham lai thi cho roi xin lai chu khong bo cuoc`() {
        assertTrue(ReadAheadPolicy.isThrottle(429))
        assertTrue(ReadAheadPolicy.isThrottle(503))
        assertFalse(ReadAheadPolicy.isThrottle(403)) // địa chỉ hết hạn: chờ cũng vô ích
        assertFalse(ReadAheadPolicy.isThrottle(404))
        assertFalse(ReadAheadPolicy.isThrottle(0))
        assertTrue(ReadAheadPolicy.MAX_THROTTLE_FAILURES > ReadAheadPolicy.MAX_FAILURES)
        // Trình phát đang chờ đoạn này: xin lại nhanh, giãn dần, không quá 4 giây một lần.
        assertEquals(listOf(500L, 1_000L, 2_000L, 4_000L, 4_000L), (1..5).map { ReadAheadPolicy.throttleRetryDelayMs(it, waited = true) })
        // Chỉ là tải trước: thong thả hơn hẳn.
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 8_000L), (1..4).map { ReadAheadPolicy.throttleRetryDelayMs(it, waited = false) })
        // Máy chủ tự bảo chờ bao lâu thì nghe theo, nhưng không để người xem chờ quá 10 giây vì một con số vô lý.
        assertEquals(3_000L, ReadAheadPolicy.throttleRetryDelayMs(1, waited = true, retryAfterSec = 3))
        assertEquals(10_000L, ReadAheadPolicy.throttleRetryDelayMs(1, waited = true, retryAfterSec = 3_600))
        assertEquals(4_000L, ReadAheadPolicy.throttleRetryDelayMs(4, waited = true, retryAfterSec = 1))
        assertEquals(500L, ReadAheadPolicy.throttleRetryDelayMs(1, waited = true, retryAfterSec = -5))
    }

    @Test
    fun `vua bi tu choi thi tam ngung tai truoc gian dan`() {
        assertEquals(listOf(1_000L, 2_000L, 4_000L, 8_000L, 8_000L), (1..5).map { ReadAheadPolicy.refusalHoldMs(it) })
        assertEquals(1_000L, ReadAheadPolicy.refusalHoldMs(0))
    }

    @Test
    fun `may chu tra loi roi im lang mai thi thoi noi tiep`() {
        // Lần im lặng đầu tiên (đã có 4000 byte): nối tiếp, chưa tính là vô ích.
        var fruitless = ReadAheadPolicy.fruitlessResumes(previous = 0, written = 4_000, writtenAtLastResume = -1)
        assertEquals(0, fruitless)
        assertFalse(ReadAheadPolicy.giveUpResuming(fruitless))
        // Kết nối mới cũng im lặng, không thêm byte nào → một lần vô ích, vẫn thử tiếp.
        fruitless = ReadAheadPolicy.fruitlessResumes(fruitless, written = 4_000, writtenAtLastResume = 4_000)
        assertEquals(1, fruitless)
        assertFalse(ReadAheadPolicy.giveUpResuming(fruitless))
        // Lần nữa vẫn vậy → thôi, báo lỗi.
        fruitless = ReadAheadPolicy.fruitlessResumes(fruitless, written = 4_000, writtenAtLastResume = 4_000)
        assertTrue(ReadAheadPolicy.giveUpResuming(fruitless))
    }

    @Test
    fun `noi tiep ma nhich duoc thi dem lai tu dau`() {
        // Hai lần im lặng nhưng lần nào nối tiếp cũng mang về thêm dữ liệu → đường truyền chỉ chập chờn, cứ nối tiếp.
        val afterProgress = ReadAheadPolicy.fruitlessResumes(previous = 1, written = 9_000, writtenAtLastResume = 4_000)
        assertEquals(0, afterProgress)
        assertFalse(ReadAheadPolicy.giveUpResuming(afterProgress))
        // Đoạn chưa nhận được byte nào (0) mà cũng chưa nối tiếp lần nào (−1) → không tính nhầm là vô ích.
        assertEquals(0, ReadAheadPolicy.fruitlessResumes(previous = 0, written = 0, writtenAtLastResume = -1))
    }
}
