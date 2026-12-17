package phim275.tv.com.data

/**
 * Nhận ra đoạn phim "đội lốt ảnh": nhiều trang phim cất đoạn video (MPEG-TS) trên kho ảnh / Google Drive bằng cách
 * dán một file ảnh PNG / JPEG nhỏ lên đầu mỗi đoạn. Trình duyệt bỏ qua được, còn bộ tách luồng của ExoPlayer chỉ chịu
 * được vài trăm byte rác: gặp phần đầu giả dài (vd. 941 byte, chỉ có đúng một byte trùng byte đồng bộ) thì có phát
 * được hay không tùy… lần đọc mạng đầu tiên của đoạn trả về bao nhiêu byte — lúc được lúc báo "không phải Transport
 * Stream", phim đứng dù mạng nhanh. Bóc phần ảnh giả đi thì luồng luôn bắt đầu bằng một gói TS sạch.
 *
 * Tách khỏi Android để unit test.
 */
object TsDisguise {
    const val PACKET_BYTES = 188
    private const val SYNC: Byte = 0x47

    /** Phải thấy ngần này gói liên tiếp mở đầu bằng byte đồng bộ mới tin là luồng TS thật. */
    const val PACKETS_TO_CONFIRM = 5

    /** Số byte đầu cần có để nhận dạng ảnh ([looksLikeImage]). */
    const val HEAD_BYTES = 12

    /** Chỉ dò trong ngần này byte đầu của đoạn; phần ảnh giả dài hơn thế thì để nguyên. */
    const val PROBE_BYTES = 64 * 1024

    /** [head] (dùng [n] byte đầu) có mở đầu bằng chữ ký của một định dạng ảnh không? */
    fun looksLikeImage(head: ByteArray, n: Int): Boolean {
        fun at(i: Int) = head[i].toInt() and 0xFF
        if (n >= 8 && at(0) == 0x89 && at(1) == 'P'.code && at(2) == 'N'.code && at(3) == 'G'.code &&
            at(4) == 0x0D && at(5) == 0x0A && at(6) == 0x1A && at(7) == 0x0A
        ) return true // PNG
        if (n >= 3 && at(0) == 0xFF && at(1) == 0xD8 && at(2) == 0xFF) return true // JPEG
        if (n >= 6 && at(0) == 'G'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == '8'.code &&
            (at(4) == '7'.code || at(4) == '9'.code) && at(5) == 'a'.code
        ) return true // GIF
        if (n >= 12 && at(0) == 'R'.code && at(1) == 'I'.code && at(2) == 'F'.code && at(3) == 'F'.code &&
            at(8) == 'W'.code && at(9) == 'E'.code && at(10) == 'B'.code && at(11) == 'P'.code
        ) return true // WebP
        if (n >= 6 && at(0) == 'B'.code && at(1) == 'M'.code) { // BMP: 4 byte kế là kích thước file, 4 byte sau nữa luôn 0
            return n >= 10 && at(6) == 0 && at(7) == 0 && at(8) == 0 && at(9) == 0
        }
        return false
    }

    /**
     * Vị trí gói TS thật đầu tiên trong [n] byte đầu của [data]: offset nhỏ nhất (từ [from] trở đi) mà tại đó và ở
     * [PACKETS_TO_CONFIRM] − 1 gói kế tiếp đều là byte đồng bộ. −1 = chưa thấy (chưa đủ dữ liệu, hoặc không phải TS).
     * Một byte 0x47 lẻ loi trong phần ảnh giả (chữ "G" của "PNG"…) không đánh lừa được phép dò này.
     */
    fun findTsStart(data: ByteArray, n: Int, from: Int = 0): Int {
        val last = n - (PACKETS_TO_CONFIRM - 1) * PACKET_BYTES - 1
        var o = maxOf(from, 0)
        while (o <= last) {
            if (data[o] == SYNC) {
                var k = 1
                while (k < PACKETS_TO_CONFIRM && data[o + k * PACKET_BYTES] == SYNC) k++
                if (k == PACKETS_TO_CONFIRM) return o
            }
            o++
        }
        return -1
    }

    /** Lần dò sau nên bắt đầu từ đâu khi mới có [n] byte mà chưa thấy: các vị trí trước đó đã chắc chắn bị loại. */
    fun nextProbeFrom(n: Int): Int = maxOf(0, n - (PACKETS_TO_CONFIRM - 1) * PACKET_BYTES)
}
