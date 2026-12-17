package phim275.tv.com.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFeedTest {

    private val site = "https://cobephim.my"
    private fun ep(n: Int) = "$site/van-chi-vu/tap-$n"
    private fun title(n: Int) = "Xem phim Vân Chi Vũ Tập $n Vietsub | Cobephim"
    private fun watching(sec: Double, atMs: Long) = Playback(sec, 2700.0, atMs)

    @Test fun `phim xem dở hiện tên gọn, số tập, thời gian còn lại và ảnh bìa`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(3), title(3), 10)),
            bookmarks = emptyList(),
            playback = mapOf(ep(3) to watching(900.0, 10)),
            meta = mapOf(ep(3) to PageMeta(image = "https://img.vn/a.jpg", episode = 3)),
        )
        val card = feed.continueWatching.single()
        assertEquals("Vân Chi Vũ", card.title)
        assertEquals("Tập 3 · Còn 30:00", card.sub)
        assertEquals("https://img.vn/a.jpg", card.image)
        assertEquals(HomeFeed.KIND_PLAY, card.kind)
        assertEquals(900.0 / 2700.0, card.progress, 1e-9)
        assertTrue("phim đang xem dở không lặp lại ở hàng Vừa mở", feed.recent.isEmpty())
    }

    @Test fun `mỗi bộ phim một thẻ - tập xem gần nhất`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(4), title(4), 20), Link(ep(3), title(3), 10)),
            bookmarks = emptyList(),
            playback = mapOf(ep(3) to watching(900.0, 10), ep(4) to watching(300.0, 20)),
            meta = emptyMap(),
        )
        assertEquals(listOf(ep(4)), feed.continueWatching.map { it.url })
        assertEquals("Tập 4 · Còn 40:00", feed.continueWatching[0].sub)
    }

    @Test fun `xem xong một tập thì mời tập kế tiếp`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(5), title(5), 30)),
            bookmarks = emptyList(),
            playback = emptyMap(), // xem hết → vị trí đã bị xóa
            meta = mapOf(ep(5) to PageMeta(image = "https://img.vn/a.jpg", episode = 5, nextUrl = ep(6), nextLabel = "Tập 6", finishedMs = 40)),
        )
        val card = feed.continueWatching.single()
        assertEquals(ep(6), card.url)
        assertEquals(HomeFeed.KIND_NEXT, card.kind)
        assertEquals("Vân Chi Vũ", card.title)
        assertEquals("Tập 6 · chưa xem", card.sub)
    }

    @Test fun `tập kế đã xem dở hoặc xem xong thì không mời lại`() {
        val finished5 = PageMeta(episode = 5, nextUrl = ep(6), nextLabel = "Tập 6", finishedMs = 40)
        val started = HomeFeed.build(
            history = listOf(Link(ep(6), title(6), 50), Link(ep(5), title(5), 30)), bookmarks = emptyList(),
            playback = mapOf(ep(6) to watching(600.0, 50)), meta = mapOf(ep(5) to finished5),
        )
        assertEquals(listOf(HomeFeed.KIND_PLAY), started.continueWatching.map { it.kind })
        val done = HomeFeed.build(
            history = listOf(Link(ep(6), title(6), 50), Link(ep(5), title(5), 30)), bookmarks = emptyList(),
            playback = emptyMap(), meta = mapOf(ep(5) to finished5, ep(6) to PageMeta(episode = 6, finishedMs = 60)),
        )
        assertTrue(done.continueWatching.isEmpty())
    }

    @Test fun `tập kế mới mở vài giây rồi thoát thì vẫn được mời`() {
        val finished5 = PageMeta(image = "https://img.vn/a.jpg", episode = 5, nextUrl = ep(6), nextLabel = "Tập 6", finishedMs = 40)
        val feed = HomeFeed.build(
            history = listOf(Link(ep(6), title(6), 50), Link(ep(5), title(5), 30), Link(ep(2), title(2), 5)), bookmarks = emptyList(),
            // Tập 6 mới xem 12 giây; tập 2 bỏ dở từ trước khi xem xong tập 5.
            playback = mapOf(ep(6) to watching(12.0, 50), ep(2) to watching(900.0, 5)),
            meta = mapOf(ep(5) to finished5),
        )
        val card = feed.continueWatching.single()
        assertEquals(ep(6), card.url)
        assertEquals(HomeFeed.KIND_NEXT, card.kind)
        assertEquals("Tập 6 · chưa xem", card.sub)
    }

    @Test fun `đã xem xong tập sau thì không mời lại tập cũ còn dở hay tập bị nhảy cóc`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(9), title(9), 90), Link(ep(8), title(8), 80), Link(ep(5), title(5), 30), Link(ep(2), title(2), 5)),
            bookmarks = emptyList(),
            playback = mapOf(ep(2) to watching(900.0, 5)), // bỏ dở tập 2 từ lâu
            meta = mapOf(
                ep(5) to PageMeta(episode = 5, nextUrl = ep(6), nextLabel = "Tập 6", finishedMs = 40), // nhảy cóc tập 6, 7
                ep(8) to PageMeta(episode = 8, nextUrl = ep(9), nextLabel = "Tập 9", finishedMs = 85),
                ep(9) to PageMeta(episode = 9, finishedMs = 95), // tập mới nhất, chưa có tập kế
            ),
        )
        assertTrue("xem tới tập mới nhất rồi thì không còn gì để mời", feed.continueWatching.isEmpty())
        assertEquals("bộ phim vẫn nằm ở hàng Vừa mở", listOf(ep(9)), feed.recent.map { it.url })
    }

    @Test fun `xem lại dở một tập cũ sau khi đã xem tới tập sau thì vẫn hiện tập đang xem`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(2), title(2), 120), Link(ep(9), title(9), 90)), bookmarks = emptyList(),
            playback = mapOf(ep(2) to watching(900.0, 120)), // mới xem lại hôm nay
            meta = mapOf(ep(9) to PageMeta(episode = 9, finishedMs = 95)),
        )
        assertEquals(listOf(ep(2)), feed.continueWatching.map { it.url })
        // Đang xem dở tập 9, sau đó có người xem lại xong tập 3: tập 9 vẫn là chỗ đang xem.
        val later = HomeFeed.build(
            history = listOf(Link(ep(3), title(3), 130), Link(ep(9), title(9), 90)), bookmarks = emptyList(),
            playback = mapOf(ep(9) to watching(600.0, 90)),
            meta = mapOf(ep(3) to PageMeta(episode = 3, nextUrl = ep(4), finishedMs = 140), ep(4) to PageMeta(episode = 4, finishedMs = 20)),
        )
        assertEquals(listOf(ep(9)), later.continueWatching.map { it.url })
    }

    @Test fun `trang lỗi, trang chưa có tiêu đề và trang tìm kiếm không lên trang chủ`() {
        val feed = HomeFeed.build(
            history = listOf(
                Link("https://kkphim.vip/x", "Sorry, the website is blocked", 5),
                Link("https://motchilltv.app/y", "motchilltv.app | 522: Connection timed out", 4),
                Link("https://a.vn/z", "https://a.vn/z", 3),
                Link("https://www.google.com/search?q=phim", "phim - Tìm trên Google", 2),
                Link("https://phimhay.co/bac-si-x", "Bác Sĩ X | PhimHay", 1),
            ),
            bookmarks = emptyList(), playback = mapOf("https://kkphim.vip/x" to watching(500.0, 5)), meta = emptyMap(),
        )
        assertTrue(feed.continueWatching.isEmpty())
        assertEquals(listOf("Bác Sĩ X"), feed.recent.map { it.title })
    }

    @Test fun `phim đã lưu lấy ảnh bìa và tên gọn`() {
        val feed = HomeFeed.build(
            history = emptyList(),
            bookmarks = listOf(Link("https://phimhay.co/bac-si-x#top", "Bác Sĩ X | PhimHay", 1)),
            playback = emptyMap(),
            meta = mapOf("https://phimhay.co/bac-si-x" to PageMeta(image = "https://img.vn/b.jpg")),
        )
        val card = feed.saved.single()
        assertEquals("Bác Sĩ X", card.title)
        assertEquals("phimhay.co", card.sub)
        assertEquals("https://img.vn/b.jpg", card.image)
    }

    @Test fun `trang hay mở được thêm vào hàng Trang phim`() {
        val history = (1..4).map { Link("https://www.phimhay.co/p$it", "Phim $it", it.toLong()) } +
            Link("https://motlan.tv/a", "Một lần", 1)
        val sites = HomeFeed.build(history, emptyList(), emptyMap(), emptyMap()).sites
        assertTrue(sites.take(HomeFeed.DEFAULT_SITES.size) == HomeFeed.DEFAULT_SITES)
        assertTrue(sites.any { it.url == "https://phimhay.co/" })
        assertFalse(sites.any { it.url.contains("motlan") })
    }

    @Test fun `xuất JSON gọn cho trang chủ`() {
        val feed = HomeFeed.build(
            history = listOf(Link(ep(3), title(3), 10)), bookmarks = emptyList(),
            playback = mapOf(ep(3) to watching(900.0, 10)), meta = emptyMap(),
        )
        val json = HomeFeed.toJson(feed)
        val card = json.getJSONArray("cw").getJSONObject(0)
        assertEquals(ep(3), card.getString("u"))
        assertEquals("play", card.getString("k"))
        assertEquals(0.333, card.getDouble("p"), 1e-9)
        assertFalse(card.has("i"))
        assertEquals(HomeFeed.DEFAULT_SITES.size, json.getJSONArray("sites").length())
    }

    @Test fun `tách tên miền`() {
        assertEquals("cobephim.my", HomeFeed.hostOf("https://www.cobephim.my/phim/abc?x=1#y"))
        assertEquals("localhost", HomeFeed.hostOf("http://localhost:8765/a.html"))
        assertEquals("", HomeFeed.hostOf("không phải url"))
    }
}
