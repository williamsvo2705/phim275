package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TitleCleanerTest {

    private fun clean(title: String, host: String? = null) = TitleCleaner.clean(title, host)

    @Test fun `bỏ tên trang, chữ quảng cáo và tách số tập`() {
        assertEquals(CleanTitle("Vân Chi Vũ", 12), clean("Xem phim Vân Chi Vũ Tập 12 Vietsub + Thuyết Minh | Cobephim", "cobephim.my"))
        assertEquals(CleanTitle("Thanh Gươm Diệt Quỷ", 5), clean("Thanh Gươm Diệt Quỷ - Tập 5 - Motchill", "motchilltv.app"))
        assertEquals(CleanTitle("One Piece", 1100), clean("One Piece Tập 1100 VietSub HD | Đảo Hải Tặc", "example.tv"))
        assertEquals(CleanTitle("Mục Thần Ký", 100), clean("Mục Thần Ký Tập 100", null))
    }

    @Test fun `phim lẻ không có số tập`() {
        assertEquals(CleanTitle("Squid Game 2 (2024)", null), clean("Phim Squid Game 2 (2024) Full HD Vietsub - PhimMoi", "phimmoi.net"))
        assertEquals(CleanTitle("Avatar 2", null), clean("Avatar 2 | Xem phim online", "abc.tv"))
        assertNull(clean("Bác Sĩ X").episode)
    }

    @Test fun `gạch nối trong tên phim không bị cắt`() {
        assertEquals("Spider-Man: No Way Home", clean("Spider-Man: No Way Home | PhimHay", "phimhay.co").name)
        assertEquals("X-Men 97", clean("Xem phim X-Men 97 Tập 3", null).name)
    }

    @Test fun `số tập viết nhiều kiểu`() {
        assertEquals(7, clean("Tên Phim Tap 07").episode)
        assertEquals(3, clean("Tên Phim - Episode 3").episode)
        assertEquals(15, clean("Tên Phim EP.15 Vietsub").episode)
        assertEquals(8, clean("TÊN PHIM TẬP 8").episode)
        assertEquals(5, clean("Tên Phim Tập 5/24").episode)
        assertEquals("Tên Phim", clean("Tên Phim Tập 5/24").name)
        assertEquals(CleanTitle("Tên Phim", 9), clean("Tập 9 - Tên Phim"))
    }

    @Test fun `tiêu đề chỉ có tên trang thì giữ lại, tiêu đề rỗng không lỗi`() {
        assertEquals("Cobephim", clean("Cobephim", "cobephim.my").name)
        assertEquals("", clean("").name)
        assertEquals("", TitleCleaner.clean(null).name)
    }

    @Test fun `khóa gộp bộ phim không phân biệt dấu và hoa thường`() {
        assertEquals("van chi vu", TitleCleaner.seriesKey("Vân Chi Vũ"))
        assertEquals(TitleCleaner.seriesKey("VÂN CHI VŨ!"), TitleCleaner.seriesKey("vân  chi vũ"))
        assertEquals("dao hai tac", TitleCleaner.seriesKey("Đảo Hải Tặc"))
    }
}
