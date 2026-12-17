package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import phim275.tv.com.data.PlayerPolicy.Aspect
import phim275.tv.com.data.PlayerPolicy.DisplayMode

class PlayerPolicyTest {

    @Test
    fun `fit giu tron khung hinh trong man hinh`() {
        assertEquals(1920 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 16f / 9f, Aspect.FIT))
        assertEquals(1920 to 800, PlayerPolicy.surfaceSize(1920, 1080, 2.4f, Aspect.FIT)) // phim 21:9 → viền trên dưới
        assertEquals(1440 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 4f / 3f, Aspect.FIT)) // 4:3 → viền hai bên
    }

    @Test
    fun `zoom phu kin man hinh va giu ti le`() {
        assertEquals(2592 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 2.4f, Aspect.ZOOM))
        assertEquals(1920 to 1440, PlayerPolicy.surfaceSize(1920, 1080, 4f / 3f, Aspect.ZOOM))
        assertEquals(1920 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 16f / 9f, Aspect.ZOOM))
    }

    @Test
    fun `stretch luon bang man hinh va ti le la thi khong doi`() {
        assertEquals(1920 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 2.4f, Aspect.STRETCH))
        assertEquals(1920 to 1080, PlayerPolicy.surfaceSize(1920, 1080, 0f, Aspect.FIT))
        assertEquals(1920 to 1080, PlayerPolicy.surfaceSize(1920, 1080, Float.NaN, Aspect.ZOOM))
    }

    @Test
    fun `kieu khung hinh xoay vong`() {
        assertEquals(Aspect.ZOOM, Aspect.FIT.next())
        assertEquals(Aspect.STRETCH, Aspect.ZOOM.next())
        assertEquals(Aspect.FIT, Aspect.STRETCH.next())
    }

    private val tvModes = listOf(
        DisplayMode(1, 3840, 2160, 60f),
        DisplayMode(2, 3840, 2160, 50f),
        DisplayMode(3, 3840, 2160, 24f),
        DisplayMode(4, 3840, 2160, 23.976f),
        DisplayMode(5, 1920, 1080, 24f),
        DisplayMode(6, 3840, 2160, 59.94f),
    )

    @Test
    fun `phim 24 hinh chon che do 24Hz cung do phan giai`() {
        assertEquals(3, PlayerPolicy.pickDisplayMode(tvModes, 1, 24f))
        assertEquals(4, PlayerPolicy.pickDisplayMode(tvModes, 1, 23.976f))
    }

    @Test
    fun `phim 25 hinh chon 50Hz`() {
        assertEquals(2, PlayerPolicy.pickDisplayMode(tvModes, 1, 25f))
        assertEquals(2, PlayerPolicy.pickDisplayMode(tvModes, 1, 50f))
    }

    @Test
    fun `da khop thi khong doi che do`() {
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 1, 30f))
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 1, 60f))
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 6, 29.97f))
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 3, 24f))
    }

    @Test
    fun `uu tien tan so quet cao hon khi cung khop`() {
        val modes = listOf(DisplayMode(1, 1920, 1080, 60f), DisplayMode(2, 1920, 1080, 24f), DisplayMode(3, 1920, 1080, 120f))
        assertEquals(3, PlayerPolicy.pickDisplayMode(modes, 1, 24f))
    }

    @Test
    fun `man hinh chi co 60Hz hoac so lieu la thi giu nguyen`() {
        val only60 = listOf(DisplayMode(1, 1920, 1080, 60f))
        assertNull(PlayerPolicy.pickDisplayMode(only60, 1, 24f))
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 99, 24f)) // không biết chế độ hiện tại
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 1, 0f))
        assertNull(PlayerPolicy.pickDisplayMode(tvModes, 1, Float.NaN))
        assertNull(PlayerPolicy.pickDisplayMode(emptyList(), 1, 24f))
    }

    @Test
    fun `do lech nhip giua tan so quet va toc do khung hinh`() {
        assertEquals(0f, PlayerPolicy.cadenceMismatch(60f, 30f), 0.0001f)
        assertEquals(0f, PlayerPolicy.cadenceMismatch(120f, 24f), 0.0001f)
        assertTrue(PlayerPolicy.cadenceMismatch(60f, 24f) > 0.1f) // 2,5 lần → nhịp 3:2
        assertTrue(PlayerPolicy.cadenceMismatch(59.94f, 30f) < PlayerPolicy.CADENCE_TOLERANCE)
    }

    @Test
    fun `quy toc do khung hinh do duoc ve muc chuan`() {
        assertEquals(24f, PlayerPolicy.snapFrameRate(23.98f))
        assertEquals(24f, PlayerPolicy.snapFrameRate(24.1f))
        assertEquals(25f, PlayerPolicy.snapFrameRate(24.9f))
        assertEquals(30f, PlayerPolicy.snapFrameRate(29.97f))
        assertEquals(60f, PlayerPolicy.snapFrameRate(59.9f))
        assertNull(PlayerPolicy.snapFrameRate(22.5f)) // rớt khung / đang đệm → số đo không tin được
        assertNull(PlayerPolicy.snapFrameRate(27.3f))
        assertNull(PlayerPolicy.snapFrameRate(0f))
        assertNull(PlayerPolicy.snapFrameRate(Float.NaN))
    }

    @Test
    fun `nut bo qua mo dau chi hien o dau phim du dai`() {
        assertTrue(PlayerPolicy.canSkipIntro(10.0, 24 * 60.0))
        assertTrue(PlayerPolicy.canSkipIntro(4 * 60.0, 45 * 60.0))
        assertFalse(PlayerPolicy.canSkipIntro(6 * 60.0, 45 * 60.0)) // đã qua đoạn đầu
        assertFalse(PlayerPolicy.canSkipIntro(10.0, 5 * 60.0)) // video ngắn
        assertFalse(PlayerPolicy.canSkipIntro(10.0, 0.0)) // chưa biết độ dài
    }

    @Test
    fun `thu lai gian dan roi thoi`() {
        assertEquals(800L, PlayerPolicy.retryDelayMs(1))
        assertEquals(2_000L, PlayerPolicy.retryDelayMs(2))
        assertEquals(7_000L, PlayerPolicy.retryDelayMs(4))
        assertNull(PlayerPolicy.retryDelayMs(5))
        assertNull(PlayerPolicy.retryDelayMs(0))
    }

    @Test
    fun `hoi con xem khong sau vai tap tu chuyen`() {
        assertFalse(PlayerPolicy.shouldAskStillWatching(0))
        assertFalse(PlayerPolicy.shouldAskStillWatching(2))
        assertTrue(PlayerPolicy.shouldAskStillWatching(3))
    }

    @Test
    fun `nhan hen gio lam tron len phut`() {
        assertEquals("còn 30 phút", PlayerPolicy.sleepLabel(30 * 60_000L))
        assertEquals("còn 30 phút", PlayerPolicy.sleepLabel(29 * 60_000L + 1))
        assertEquals("còn 1 phút", PlayerPolicy.sleepLabel(5_000L))
        assertEquals("còn 1 phút", PlayerPolicy.sleepLabel(-5L))
    }

    @Test
    fun `gio ket thuc tinh theo toc do phat va qua nua dem`() {
        assertEquals(21 * 60 + 30, PlayerPolicy.endsAtMinutes(21 * 60, 30 * 60.0, 1.0))
        assertEquals(21 * 60 + 20, PlayerPolicy.endsAtMinutes(21 * 60, 30 * 60.0, 1.5))
        assertEquals(15, PlayerPolicy.endsAtMinutes(23 * 60 + 45, 30 * 60.0, 1.0))
    }

    @Test
    fun `thong bao nap lai noi dung cho hong`() {
        // 2001 / 2002: không nối được, quá hạn → đúng là chuyện mạng.
        assertEquals(PlayerPolicy.RetryCause.NETWORK, PlayerPolicy.retryCause(2001))
        assertEquals(PlayerPolicy.RetryCause.NETWORK, PlayerPolicy.retryCause(2002))
        // 2004: máy chủ trả 403 / 404 / 5xx.
        assertEquals(PlayerPolicy.RetryCause.SERVER, PlayerPolicy.retryCause(2004))
        // 3001 (luồng sai định dạng), 1003 (trình phát kẹt), 4003 (bộ giải mã) → không đổ cho mạng.
        assertEquals(PlayerPolicy.RetryCause.PLAYER, PlayerPolicy.retryCause(3001))
        assertEquals(PlayerPolicy.RetryCause.PLAYER, PlayerPolicy.retryCause(1003))
        assertEquals(PlayerPolicy.RetryCause.PLAYER, PlayerPolicy.retryCause(4003))
        assertEquals("Mạng chập chờn · đang kết nối lại (1/4)…", PlayerPolicy.retryNotice(2001, 1))
        assertEquals("Trình phát gặp trục trặc · đang nạp lại (2/4)…", PlayerPolicy.retryNotice(3001, 2))
    }
}
