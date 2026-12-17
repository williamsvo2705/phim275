package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TsDisguiseTest {
    private val png = byteArrayOf(0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(), 0x0D, 0x0A, 0x1A, 0x0A)

    /** [header] byte ảnh giả (mở đầu bằng chữ ký PNG, không còn byte 0x47 nào khác) + [packets] gói TS. */
    private fun disguised(header: Int, packets: Int): ByteArray {
        val out = ByteArray(header + packets * TsDisguise.PACKET_BYTES) { 0x11 }
        png.copyInto(out)
        for (k in 0 until packets) out[header + k * TsDisguise.PACKET_BYTES] = 0x47
        return out
    }

    @Test
    fun `nhan ra chu ky anh`() {
        assertTrue(TsDisguise.looksLikeImage(png + ByteArray(4), 12))
        assertTrue(TsDisguise.looksLikeImage(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()), 4))
        assertTrue(TsDisguise.looksLikeImage("GIF89a......".toByteArray(), 12))
        assertTrue(TsDisguise.looksLikeImage("RIFF\u0001\u0002\u0003\u0004WEBP".toByteArray(Charsets.ISO_8859_1), 12))
        assertTrue(TsDisguise.looksLikeImage(byteArrayOf('B'.code.toByte(), 'M'.code.toByte(), 1, 2, 3, 4, 0, 0, 0, 0, 54, 0), 12))
    }

    @Test
    fun `khong nham playlist video hay luong TS sach thanh anh`() {
        assertFalse(TsDisguise.looksLikeImage("#EXTM3U\n#EXT-".toByteArray(), 12))
        assertFalse(TsDisguise.looksLikeImage(byteArrayOf(0, 0, 0, 0x20, 'f'.code.toByte(), 't'.code.toByte(), 'y'.code.toByte(), 'p'.code.toByte(), 0, 0, 0, 0), 12))
        assertFalse(TsDisguise.looksLikeImage(byteArrayOf(0x47, 0x40, 0x00, 0x10, 0, 0, 0, 0, 0, 0, 0, 0), 12))
        assertFalse(TsDisguise.looksLikeImage("WEBVTT\n\n00:0".toByteArray(), 12))
        assertFalse(TsDisguise.looksLikeImage("BMW i8 trail".toByteArray(), 12)) // "BM" nhưng không phải BMP
        assertFalse(TsDisguise.looksLikeImage(png, 4)) // chưa đủ byte để chắc
        assertFalse(TsDisguise.looksLikeImage(ByteArray(12), 0))
    }

    @Test
    fun `tim dung cho luong TS that bat dau sau phan anh gia`() {
        // Đúng như trang thật: 941 byte PNG, trong đó chỉ có chữ "G" ở byte 3 trùng byte đồng bộ.
        val data = disguised(header = 941, packets = 8)
        assertEquals(941, TsDisguise.findTsStart(data, data.size))
        // Luồng vốn sạch → bắt đầu ngay byte 0.
        val clean = ByteArray(6 * TsDisguise.PACKET_BYTES) { if (it % TsDisguise.PACKET_BYTES == 0) 0x47 else 0x11 }
        assertEquals(0, TsDisguise.findTsStart(clean, clean.size))
    }

    @Test
    fun `chua du nam goi thi chua ket luan`() {
        val data = disguised(header = 941, packets = 8)
        // Mới có phần ảnh + 4 gói rưỡi → chưa thấy đủ 5 byte đồng bộ cách đều.
        assertEquals(-1, TsDisguise.findTsStart(data, 941 + 4 * 188))
        assertEquals(941, TsDisguise.findTsStart(data, 941 + 4 * 188 + 1))
        // Dò tiếp từ chỗ đã loại vẫn ra cùng kết quả.
        assertEquals(941, TsDisguise.findTsStart(data, data.size, TsDisguise.nextProbeFrom(941 + 4 * 188)))
        assertEquals(-1, TsDisguise.findTsStart(data, 100))
    }

    @Test
    fun `vai byte 0x47 le loi khong danh lua duoc`() {
        val data = disguised(header = 941, packets = 8)
        data[200] = 0x47
        data[388] = 0x47 // cách 188 nhưng chỉ được 2 "gói"
        data[700] = 0x47
        assertEquals(941, TsDisguise.findTsStart(data, data.size))
        // Ảnh thật (không có luồng TS phía sau) → không bóc gì.
        val image = ByteArray(5000) { 0x22 }
        png.copyInto(image)
        image[1500] = 0x47
        assertEquals(-1, TsDisguise.findTsStart(image, image.size))
    }
}
