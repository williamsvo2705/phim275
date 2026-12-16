package phim275.tv.com.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Link(val url: String, val title: String, val timeMs: Long)

/** Mã hóa danh sách liên kết thành JSON (tách riêng để unit test). */
object LinkCodec {
    fun encode(links: List<Link>): String {
        val arr = JSONArray()
        links.forEach { arr.put(JSONObject().put("u", it.url).put("t", it.title).put("d", it.timeMs)) }
        return arr.toString()
    }

    fun decode(json: String?): List<Link> {
        if (json.isNullOrBlank()) return emptyList()
        return try {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val url = o.optString("u").takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                Link(url, o.optString("t", url), o.optLong("d", 0L))
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    /** Thêm lên đầu, bỏ bản trùng URL, giới hạn số lượng. */
    fun pushFront(links: List<Link>, link: Link, max: Int): List<Link> =
        (listOf(link) + links.filter { it.url != link.url }).take(max)
}

/** Danh sách liên kết lưu trong SharedPreferences (bookmark, lịch sử). */
class LinkStore(context: Context, private val key: String, private val max: Int) {
    private val prefs = context.applicationContext.getSharedPreferences("phim275_links", Context.MODE_PRIVATE)
    private var cache: List<Link>? = null

    fun all(): List<Link> = cache ?: LinkCodec.decode(prefs.getString(key, null)).also { cache = it }

    fun contains(url: String) = all().any { it.url == url }

    fun add(url: String, title: String?) {
        save(LinkCodec.pushFront(all(), Link(url, title?.takeIf { it.isNotBlank() } ?: url, System.currentTimeMillis()), max))
    }

    fun remove(url: String) = save(all().filter { it.url != url })

    fun clear() = save(emptyList())

    private fun save(links: List<Link>) {
        cache = links
        prefs.edit().putString(key, LinkCodec.encode(links)).apply()
    }

    companion object {
        fun bookmarks(context: Context) = LinkStore(context, "bookmarks", 200)
        fun history(context: Context) = LinkStore(context, "history", 300)

        /** Không lưu trang nội bộ vào lịch sử. */
        fun isRecordable(url: String?): Boolean =
            url != null && (url.startsWith("http://") || url.startsWith("https://"))

        private val ERROR_TITLE = Regex(
            """^(?:\(?\d{3}\)?\s*[-:–]?\s*)?(?:not found|forbidden|bad gateway|service unavailable|server error|page not found|gateway time-?out|too many requests)\b""" +
                """|^(?:error|lỗi)\s*\d{3,4}\b|^\d{3}\s*(?:not found|forbidden|error)\b|không tìm thấy trang|trang không tồn tại""" +
                """|^(?:just a moment|attention required|access denied|checking your browser|one moment|please wait|vui lòng chờ|ddos-guard)""" +
                // Trang lỗi của Cloudflare ("example.com | 522: Connection timed out"), trang chặn của nhà mạng, trang lỗi của app.
                """|\|\s*5\d\d\s*:|^sorry, the website|^this site can.?t be reached|^problem loading page|^privacy error""" +
                """|^(?:không kết nối được|không mở được trang|không tìm thấy trang web|trang tải quá lâu|mất kết nối mạng|kết nối không an toàn|địa chỉ không hợp lệ)$""",
            RegexOption.IGNORE_CASE,
        )

        /** Tiêu đề trang lỗi / trang chặn bot ("404 Not Found", "Lỗi 404", "Just a moment…") → không đưa vào "Xem tiếp". */
        fun isErrorTitle(title: String?): Boolean = title != null && ERROR_TITLE.containsMatchIn(title.trim())
    }
}
