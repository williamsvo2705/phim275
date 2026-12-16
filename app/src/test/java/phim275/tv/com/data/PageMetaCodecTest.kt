package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageMetaCodecTest {

    @Test fun `mã hóa rồi giải mã giữ nguyên dữ liệu`() {
        val map = mapOf(
            "https://a.vn/tap-1" to PageMeta("https://img.vn/a.jpg", "Phim A Tập 1", 1, "https://a.vn/tap-2", "Tập 2", 99L, 5L),
            "https://b.vn" to PageMeta(timeMs = 7L),
        )
        assertEquals(map, PageMetaCodec.decode(PageMetaCodec.encode(map)))
    }

    @Test fun `dữ liệu hỏng trả về rỗng`() {
        assertTrue(PageMetaCodec.decode(null).isEmpty())
        assertTrue(PageMetaCodec.decode("{hỏng").isEmpty())
    }

    @Test fun `giữ các trang mới nhất khi vượt giới hạn`() {
        var map = emptyMap<String, PageMeta>()
        for (i in 1..5) map = PageMetaCodec.put(map, "https://a.vn/$i", PageMeta(timeMs = i.toLong()), max = 3)
        assertEquals(setOf("https://a.vn/3", "https://a.vn/4", "https://a.vn/5"), map.keys)
        // Ghi lại trang cũ → thành mới nhất, không bị loại.
        map = PageMetaCodec.put(map, "https://a.vn/3", PageMeta(timeMs = 9L), max = 3)
        map = PageMetaCodec.put(map, "https://a.vn/6", PageMeta(timeMs = 10L), max = 3)
        assertEquals(setOf("https://a.vn/3", "https://a.vn/5", "https://a.vn/6"), map.keys)
    }

    @Test fun `chỉ nhận ảnh bìa http ngắn gọn`() {
        assertEquals("https://img.vn/a.jpg", PageMetaCodec.usableImage(" https://img.vn/a.jpg "))
        assertEquals("", PageMetaCodec.usableImage("data:image/png;base64,AAAA"))
        assertEquals("", PageMetaCodec.usableImage("https://img.vn/" + "a".repeat(700)))
        assertEquals("", PageMetaCodec.usableImage(null))
    }
}
