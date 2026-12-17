package phim275.tv.com.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import phim275.tv.com.data.TsDisguise

/**
 * Bóc phần "ảnh giả" dán ở đầu đoạn phim (xem [TsDisguise]) trước khi dữ liệu tới bộ tách luồng của ExoPlayer.
 *
 * Chỉ đụng tới yêu cầu lấy trọn một file từ byte 0 mà phản hồi mở đầu bằng chữ ký ảnh VÀ ngay sau đó có luồng TS thật;
 * mọi thứ khác (playlist, MP4, khóa giải mã, phụ đề, ảnh thật) đi qua nguyên vẹn. ExoPlayer xin tiếp từ giữa đoạn (sau
 * lỗi đường truyền) thì vị trí được cộng lại phần đã bóc, nhờ bảng nhớ dùng chung của [Factory].
 */
@OptIn(UnstableApi::class)
class DisguisedTsDataSource private constructor(
    private val upstream: DataSource,
    private val memo: Memo,
) : DataSource {

    /** Số byte ảnh giả đã bóc ở đầu mỗi địa chỉ (để xin tiếp từ giữa đoạn cho đúng chỗ). */
    class Memo(private val onStripped: (bytes: Int) -> Unit) {
        private val skips = object : LinkedHashMap<String, Int>(64, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean = size > MAX_URLS
        }
        private var lastReported = -1

        @Synchronized
        fun skipOf(url: String): Int = skips[url] ?: 0

        fun remember(url: String, skip: Int) {
            val report = synchronized(this) {
                skips[url] = skip
                (skip != lastReported).also { lastReported = skip }
            }
            if (report) onStripped(skip)
        }

        /** Lần này địa chỉ trả về dữ liệu sạch (hoặc ảnh thật) → bỏ số byte nhớ từ trước, kẻo lần xin giữa đoạn lệch chỗ. */
        @Synchronized
        fun forget(url: String) {
            skips.remove(url)
        }
    }

    class Factory(private val upstream: DataSource.Factory, onStripped: (bytes: Int) -> Unit) : DataSource.Factory {
        private val memo = Memo(onStripped)
        override fun createDataSource(): DataSource = DisguisedTsDataSource(upstream.createDataSource(), memo)
    }

    // Phần đã đọc dò ở đầu, trả lại cho trình phát trước khi đọc tiếp từ [upstream].
    private var held: ByteArray? = null
    private var heldPos = 0
    private var heldEnd = 0

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        held = null
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            return upstream.open(dataSpec)
        }
        val url = dataSpec.uri.toString()
        if (dataSpec.position > 0) {
            val skip = memo.skipOf(url)
            return upstream.open(if (skip > 0) dataSpec.buildUpon().setPosition(dataSpec.position + skip).build() else dataSpec)
        }
        val length = upstream.open(dataSpec)
        var buffer = ByteArray(FIRST_BYTES)
        var n = fill(buffer, 0, TsDisguise.HEAD_BYTES)
        if (!TsDisguise.looksLikeImage(buffer, n)) {
            memo.forget(url)
            hold(buffer, 0, n)
            return length
        }
        // Mở đầu là ảnh: đọc thêm tới khi thấy luồng TS thật, hoặc hết phần được phép dò.
        var skip = -1
        var from = 0
        while (true) {
            skip = TsDisguise.findTsStart(buffer, n, from)
            if (skip >= 0 || n >= TsDisguise.PROBE_BYTES) break
            from = TsDisguise.nextProbeFrom(n)
            if (n == buffer.size) buffer = buffer.copyOf(minOf(buffer.size * 4, TsDisguise.PROBE_BYTES))
            val read = upstream.read(buffer, n, buffer.size - n)
            if (read == C.RESULT_END_OF_INPUT) break
            n += read
        }
        if (skip <= 0) { // ảnh thật, hoặc luồng vốn đã sạch
            memo.forget(url)
            hold(buffer, 0, n)
            return length
        }
        memo.remember(url, skip)
        hold(buffer, skip, n)
        return if (length == C.LENGTH_UNSET.toLong()) length else maxOf(0L, length - skip)
    }

    /** Đọc cho đủ [want] byte vào đầu [buffer] (ít hơn nếu hết dữ liệu); trả về số byte đã có. */
    private fun fill(buffer: ByteArray, have: Int, want: Int): Int {
        var n = have
        while (n < want) {
            val read = upstream.read(buffer, n, want - n)
            if (read == C.RESULT_END_OF_INPUT) break
            n += read
        }
        return n
    }

    private fun hold(buffer: ByteArray, from: Int, to: Int) {
        if (to > from) {
            held = buffer
            heldPos = from
            heldEnd = to
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        val head = held ?: return upstream.read(buffer, offset, length)
        val n = minOf(length, heldEnd - heldPos)
        System.arraycopy(head, heldPos, buffer, offset, n)
        heldPos += n
        if (heldPos >= heldEnd) held = null
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        held = null
        upstream.close()
    }

    private companion object {
        const val FIRST_BYTES = 4 * 1024
        const val MAX_URLS = 600
    }
}
