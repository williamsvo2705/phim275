package phim275.tv.com.data

import android.content.Context
import org.json.JSONObject

/**
 * Thông tin của một trang đã mở, để trang chủ hiện như ứng dụng xem phim: ảnh bìa (og:image), tiêu đề, số tập,
 * và — khi đã xem hết tập này — tập kế tiếp để mời xem tiếp.
 */
data class PageMeta(
    val image: String = "",
    val title: String = "",
    val episode: Int = 0,
    /** Link + tên tập kế (trang báo qua tvnav); rỗng = không có / trang không dùng thẻ <a>. */
    val nextUrl: String = "",
    val nextLabel: String = "",
    /** Lúc xem hết video của trang này (0 = chưa). */
    val finishedMs: Long = 0L,
    val timeMs: Long = 0L,
)

/** Mã hóa / gộp thông tin trang (thuần, có unit test). */
object PageMetaCodec {
    fun encode(map: Map<String, PageMeta>): String {
        val o = JSONObject()
        map.forEach { (key, m) ->
            val e = JSONObject()
            if (m.image.isNotEmpty()) e.put("i", m.image)
            if (m.title.isNotEmpty()) e.put("t", m.title)
            if (m.episode > 0) e.put("e", m.episode)
            if (m.nextUrl.isNotEmpty()) e.put("n", m.nextUrl)
            if (m.nextLabel.isNotEmpty()) e.put("l", m.nextLabel)
            if (m.finishedMs > 0) e.put("f", m.finishedMs)
            e.put("d", m.timeMs)
            o.put(key, e)
        }
        return o.toString()
    }

    fun decode(json: String?): Map<String, PageMeta> {
        if (json.isNullOrBlank()) return emptyMap()
        return try {
            val o = JSONObject(json)
            val out = LinkedHashMap<String, PageMeta>()
            for (key in o.keys()) {
                val e = o.optJSONObject(key) ?: continue
                out[key] = PageMeta(
                    image = e.optString("i"), title = e.optString("t"), episode = e.optInt("e", 0),
                    nextUrl = e.optString("n"), nextLabel = e.optString("l"),
                    finishedMs = e.optLong("f", 0L), timeMs = e.optLong("d", 0L),
                )
            }
            out
        } catch (_: Exception) {
            emptyMap()
        }
    }

    /** Thay mục của [key] (đưa lên mới nhất), giữ tối đa [max] trang gần nhất. */
    fun put(map: Map<String, PageMeta>, key: String, meta: PageMeta, max: Int): Map<String, PageMeta> {
        val next = LinkedHashMap(map)
        next.remove(key)
        next[key] = meta
        if (next.size <= max) return next
        return next.entries.sortedByDescending { it.value.timeMs }.take(max).reversed().associateTo(LinkedHashMap()) { it.key to it.value }
    }

    /** Ảnh bìa dùng được: http(s), không quá dài (vài trang nhét cả ảnh base64 vào og:image). */
    fun usableImage(url: String?): String =
        url?.trim()?.takeIf { (it.startsWith("https://") || it.startsWith("http://")) && it.length <= MAX_IMAGE_URL }.orEmpty()

    const val MAX_IMAGE_URL = 600
}

/** Thông tin trang theo URL (bỏ #), lưu trong SharedPreferences. */
class PageMetaStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("phim275_meta", Context.MODE_PRIVATE)
    private var cache: Map<String, PageMeta>? = null

    fun all(): Map<String, PageMeta> = cache ?: PageMetaCodec.decode(prefs.getString(KEY, null)).also { cache = it }

    fun get(url: String): PageMeta? = all()[PlaybackCodec.key(url)]

    /** Sửa mục của [url] (tạo mới nếu chưa có); không ghi đĩa khi không đổi gì. */
    fun update(url: String, change: (PageMeta) -> PageMeta) {
        val key = PlaybackCodec.key(url)
        val old = all()[key] ?: PageMeta()
        val next = change(old)
        if (next == old) return
        save(PageMetaCodec.put(all(), key, next.copy(timeMs = System.currentTimeMillis()), MAX))
    }

    fun remove(url: String) {
        val key = PlaybackCodec.key(url)
        if (key in all()) save(LinkedHashMap(all()).apply { remove(key) })
    }

    fun clear() = save(emptyMap())

    private fun save(map: Map<String, PageMeta>) {
        cache = map
        prefs.edit().putString(KEY, PageMetaCodec.encode(map)).apply()
    }

    private companion object {
        const val KEY = "pages"
        const val MAX = 250
    }
}
