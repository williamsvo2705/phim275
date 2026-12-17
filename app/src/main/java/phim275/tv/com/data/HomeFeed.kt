package phim275.tv.com.data

import org.json.JSONArray
import org.json.JSONObject

/**
 * Nội dung trang chủ, dựng từ chính lịch sử xem của người dùng (app không có kho phim riêng):
 * "Xem tiếp" (phim đang xem dở + tập kế của bộ vừa xem xong), "Phim đã lưu", "Vừa mở", "Trang phim".
 * Thuần Kotlin, có unit test.
 */
object HomeFeed {
    /** Mở trang rồi tự phát toàn màn hình (xem tiếp đúng chỗ). */
    const val KIND_PLAY = "play"
    /** Mở tập kế tiếp của bộ vừa xem xong, tự phát toàn màn hình. */
    const val KIND_NEXT = "next"
    /** Chỉ mở trang. */
    const val KIND_OPEN = "open"

    data class Card(
        val url: String,
        val title: String,
        val sub: String,
        val image: String = "",
        val progress: Double = 0.0,
        val kind: String = KIND_OPEN,
        val host: String = "",
        val timeMs: Long = 0L,
    )

    data class Site(val url: String, val name: String, val sub: String)

    data class Feed(val continueWatching: List<Card>, val saved: List<Card>, val recent: List<Card>, val sites: List<Site>)

    val DEFAULT_SITES = listOf(
        Site("https://cobephim.my/", "Cobephim", "Phim bộ, phim lẻ"),
        Site("https://cobelink.xyz/", "Cobelink", "Link mới nhất của CôBePhim"),
        Site("https://bit.ly/yanhh3d", "YanHH3D", "Hoạt hình 3D Trung Quốc"),
    )

    private const val MAX_CONTINUE = 12
    private const val MAX_SAVED = 18
    private const val MAX_RECENT = 12
    private const val MAX_AUTO_SITES = 5
    private const val MIN_SITE_VISITS = 3

    private val NOT_A_SITE = Regex("""^(?:www\.)?(?:google|bing|duckduckgo|coccoc|yahoo|startpage)\.|(?:^|\.)phim275\.vercel\.app$|^localhost$|^\d+\.\d+\.\d+\.\d+$""")

    fun hostOf(url: String): String =
        url.substringAfter("://", "").substringBefore('/').substringBefore('?').substringBefore('#')
            .substringAfterLast('@').substringBefore(':').lowercase().removePrefix("www.")

    private fun usableTitle(title: String?, url: String): Boolean =
        !title.isNullOrBlank() && title != url && !LinkStore.isErrorTitle(title)

    /** Một ứng viên cho hàng "Xem tiếp": thẻ, bộ phim của nó và số tập (nếu biết). */
    private class Candidate(val series: String, val card: Card, val episode: Int?)

    /** Mới mở vài giây rồi thoát: chưa thành "xem dở" (chưa có thẻ riêng), cũng chưa phải xem xong. */
    private fun barelyOpened(p: Playback): Boolean =
        p.positionSec < PlaybackCodec.MIN_RESUME_SEC && !PlaybackCodec.isFinished(p.positionSec, p.durationSec)

    fun build(
        history: List<Link>,
        bookmarks: List<Link>,
        playback: Map<String, Playback>,
        meta: Map<String, PageMeta>,
    ): Feed {
        val titleByKey = HashMap<String, String>()
        for (link in history) {
            val key = PlaybackCodec.key(link.url)
            if (key !in titleByKey && usableTitle(link.title, link.url)) titleByKey[key] = link.title
        }
        fun titleFor(key: String): String? = titleByKey[key] ?: meta[key]?.title?.takeIf { usableTitle(it, key) }
        fun episodeLabel(n: Int?) = if (n != null && n > 0) "Tập $n" else null

        // ── Xem tiếp ──
        val candidates = ArrayList<Candidate>()
        for ((key, p) in playback) {
            if (!LinkStore.isRecordable(key) || p.positionSec < PlaybackCodec.MIN_RESUME_SEC || PlaybackCodec.isFinished(p.positionSec, p.durationSec)) continue
            val host = hostOf(key)
            val m = meta[key]
            val clean = TitleCleaner.clean(titleFor(key) ?: continue, host)
            val ep = m?.episode?.takeIf { it > 0 } ?: clean.episode
            val left = "Còn " + PlaybackCodec.formatTime(p.durationSec - p.positionSec)
            val sub = listOfNotNull(episodeLabel(ep), left).joinToString(" · ")
            candidates += Candidate("$host|${TitleCleaner.seriesKey(clean.name)}",
                Card(key, clean.name, sub, m?.image.orEmpty(), p.fraction, KIND_PLAY, host, p.timeMs), ep)
        }
        // Các tập đã xem xong của từng bộ (số tập → lần xem xong gần nhất): mốc để bỏ những thẻ đã thành chuyện cũ.
        val finishedEpisodes = HashMap<String, HashMap<Int, Long>>()
        for ((key, m) in meta) {
            if (m.finishedMs <= 0) continue
            val host = hostOf(key)
            val clean = TitleCleaner.clean(titleFor(key) ?: continue, host)
            val series = "$host|${TitleCleaner.seriesKey(clean.name)}"
            val ep = m.episode.takeIf { it > 0 } ?: clean.episode
            if (ep != null && ep > 0) {
                val bySeries = finishedEpisodes.getOrPut(series) { HashMap() }
                bySeries[ep] = maxOf(bySeries[ep] ?: 0L, m.finishedMs)
            }
            if (m.nextUrl.isEmpty()) continue
            val nextKey = PlaybackCodec.key(m.nextUrl)
            // Tập kế đã xem dở (đã có thẻ riêng) hoặc đã xem xong → không mời nữa. Mới mở vài giây rồi thoát thì chưa
            // có thẻ riêng: vẫn mời, kẻo cả bộ phim tụt về một tập cũ còn dở từ trước.
            val next = playback[nextKey]
            if (nextKey == key || (next != null && !barelyOpened(next)) || (meta[nextKey]?.finishedMs ?: 0L) > 0L) continue
            val label = m.nextLabel.ifBlank { episodeLabel(ep?.plus(1)) ?: "Tập tiếp theo" }
            candidates += Candidate(series, Card(m.nextUrl, clean.name, "$label · chưa xem", m.image, 0.0, KIND_NEXT, host, m.finishedMs), ep?.plus(1))
        }
        // Sau thời điểm của thẻ, người xem đã xem xong một tập ở phía sau nó → thẻ là chuyện cũ (tập bỏ dở, tập bị
        // nhảy cóc từ trước): không mời lại. Không biết số tập (phim lẻ) thì giữ nguyên.
        fun stale(c: Candidate): Boolean {
            val episode = c.episode ?: return false
            return finishedEpisodes[c.series]?.any { (ep, atMs) -> ep > episode && atMs > c.card.timeMs } == true
        }
        val seenSeries = HashSet<String>()
        val continueWatching = candidates.filterNot { stale(it) }
            .sortedByDescending { it.card.timeMs }
            .filter { seenSeries.add(it.series) }
            .map { it.card }
            .take(MAX_CONTINUE)
        val continueKeys = continueWatching.map { PlaybackCodec.key(it.url) }.toSet()

        // ── Phim đã lưu ──
        val saved = bookmarks.take(MAX_SAVED).map { link ->
            val key = PlaybackCodec.key(link.url)
            val host = hostOf(link.url)
            val clean = TitleCleaner.clean(link.title.takeIf { usableTitle(it, link.url) } ?: titleFor(key) ?: host, host)
            Card(link.url, clean.name.ifBlank { host }, listOfNotNull(episodeLabel(clean.episode), host).joinToString(" · "), meta[key]?.image.orEmpty(), host = host, timeMs = link.timeMs)
        }

        // ── Vừa mở ──
        val recentSeen = HashSet(seenSeries)
        val recent = ArrayList<Card>()
        for (link in history) {
            if (recent.size >= MAX_RECENT) break
            val key = PlaybackCodec.key(link.url)
            if (key in continueKeys || !usableTitle(link.title, link.url)) continue
            val host = hostOf(link.url)
            if (NOT_A_SITE.containsMatchIn(host)) continue
            val clean = TitleCleaner.clean(link.title, host)
            if (clean.name.isBlank() || !recentSeen.add("$host|${TitleCleaner.seriesKey(clean.name)}")) continue
            recent += Card(link.url, clean.name, listOfNotNull(episodeLabel(clean.episode), host).joinToString(" · "), meta[key]?.image.orEmpty(), host = host, timeMs = link.timeMs)
        }

        // ── Trang phim: mặc định + các trang hay mở ──
        val defaultHosts = DEFAULT_SITES.map { hostOf(it.url) }.toSet()
        val auto = history.map { hostOf(it.url) }
            .filter { it.isNotEmpty() && it !in defaultHosts && !NOT_A_SITE.containsMatchIn(it) }
            .groupingBy { it }.eachCount()
            .filter { it.value >= MIN_SITE_VISITS }
            .entries.sortedByDescending { it.value }
            .take(MAX_AUTO_SITES)
            .map { Site("https://${it.key}/", it.key, "Hay xem") }
        return Feed(continueWatching, saved, recent, DEFAULT_SITES + auto)
    }

    private fun cardJson(c: Card): JSONObject {
        val o = JSONObject().put("u", c.url).put("t", c.title).put("s", c.sub).put("h", c.host)
        if (c.image.isNotEmpty()) o.put("i", c.image)
        if (c.progress > 0) o.put("p", Math.round(c.progress * 1000) / 1000.0)
        if (c.kind != KIND_OPEN) o.put("k", c.kind)
        return o
    }

    /** JSON gửi cho trang chủ: { cw, fav, rec, sites } (+ các trường của app do nơi gọi thêm vào). */
    fun toJson(feed: Feed): JSONObject {
        fun cards(list: List<Card>) = JSONArray().also { arr -> list.forEach { arr.put(cardJson(it)) } }
        val sites = JSONArray()
        feed.sites.forEach { sites.put(JSONObject().put("u", it.url).put("t", it.name).put("s", it.sub)) }
        return JSONObject()
            .put("cw", cards(feed.continueWatching))
            .put("fav", cards(feed.saved))
            .put("rec", cards(feed.recent))
            .put("sites", sites)
    }
}
