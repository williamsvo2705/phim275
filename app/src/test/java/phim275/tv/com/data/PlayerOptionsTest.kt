package phim275.tv.com.data

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerOptionsTest {

    @Test fun `tua nhanh dần khi giữ phím`() {
        assertEquals(10, SeekPolicy.step(0))
        // Giữ 1 giây (~20 lần lặp): 10 + 19×5 = 105 giây; giữ 3 giây (~60 lần): thêm 40×15 = 705 giây.
        assertEquals(105, (0 until 20).sumOf { SeekPolicy.step(it) })
        assertEquals(705, (0 until 60).sumOf { SeekPolicy.step(it) })
        assertEquals(30, SeekPolicy.step(200))
        assertEquals("+1:20", SeekPolicy.deltaLabel(80))
        assertEquals("−0:30", SeekPolicy.deltaLabel(-30))
        assertEquals("12:40 / 45:12", SeekPolicy.positionLabel(760.0, 2712.0))
        assertEquals("1:02:03 / 1:30:00", SeekPolicy.positionLabel(3723.0, 5400.0))
        assertEquals("0:05", SeekPolicy.positionLabel(5.0, 0.0))
    }

    @Test fun `nhãn tốc độ`() {
        assertEquals("Bình thường", PlayerOptions.rateLabel(1.0))
        assertEquals("2×", PlayerOptions.rateLabel(2.0))
        assertEquals("1,25×", PlayerOptions.rateLabel(1.25))
        assertEquals("0,5×", PlayerOptions.rateLabel(0.5))
        assertEquals("0,75×", PlayerOptions.rateLabel(0.75))
        assertEquals(1.25, PlayerOptions.nearestRate(1.2600001), 0.0)
        assertEquals(1.0, PlayerOptions.nearestRate(1.0000001), 0.0)
    }

    @Test fun `đọc vị trí phát`() {
        val info = PlayerOptions.parse(JSONObject().put("rate", 1.0).put("time", 760.5).put("duration", 2712.0))!!
        assertEquals(760.5, info.time, 0.0)
        assertEquals(2712.0, info.duration, 0.0)
        assertEquals(0.0, PlayerOptions.parse(JSONObject().put("rate", 1.0).put("duration", -5.0))!!.duration, 0.0)
    }

    @Test fun `đọc trạng thái JW Player`() {
        val json = JSONObject()
            .put("engine", "jwplayer").put("rate", 1.0)
            .put("levels", JSONArray(listOf("Auto", "1080p", "720p", "480p"))).put("level", 2)
        val info = PlayerOptions.parse(json)!!
        assertEquals(listOf("Tự động", "1080p", "720p", "480p"), info.levels)
        assertEquals("720p", info.currentLevelLabel)
        assertEquals("jwplayer", info.engine)
        assertEquals("720p", info.qualitySummary)
        assertEquals(true, info.canChooseLevel)
    }

    @Test fun `xếp mức chất lượng - tự động trước, cao xuống thấp`() {
        assertEquals(listOf(0, 2, 1), PlayerOptions.displayOrder(listOf("Tự động", "360p", "720p")))
        assertEquals(listOf(0, 1, 2, 3), PlayerOptions.displayOrder(listOf("Tự động", "1080p", "720p", "480p")))
        assertEquals(listOf(1, 0), PlayerOptions.displayOrder(listOf("480p", "Mức 2")))
    }

    @Test fun `tóm tắt chất lượng dùng độ phân giải thật`() {
        val auto = VideoInfo("jwplayer", 1.0, listOf("Tự động", "1080p", "720p"), 0, height = 1080)
        assertEquals("Tự động · 1080p", auto.qualitySummary)
        // Trình phát chỉ có 1 mức, không tên → dùng chiều cao khung hình.
        val single = VideoInfo("jwplayer", 1.0, listOf("Mức 1"), 0, height = 720)
        assertEquals("720p", single.qualitySummary)
        assertEquals(false, single.canChooseLevel)
        assertEquals("—", VideoInfo("html5", 1.0, emptyList(), -1).qualitySummary)
    }

    @Test fun `đọc nút nguồn phát trên trang`() {
        val json = JSONObject().put(
            "sources",
            JSONArray()
                .put(JSONObject().put("l", " Thuyết  Minh ").put("a", true))
                .put(JSONObject().put("l", "Vietsub").put("a", false))
                .put(JSONObject().put("l", "1080").put("a", true))
                .put(JSONObject().put("l", "   ")),
        )
        val sources = PlayerOptions.parseSources(json)
        assertEquals(listOf("Thuyết Minh", "Vietsub", "1080"), sources.map { it.label })
        assertEquals("Thuyết Minh · 1080", PlayerOptions.sourcesSummary(sources))
        assertEquals("Chọn", PlayerOptions.sourcesSummary(sources.map { it.copy(active = false) }))
        // Chỉ một nút → không có gì để chọn.
        val single = JSONObject().put("sources", JSONArray().put(JSONObject().put("l", "Server 1")))
        assertEquals(emptyList<VideoSource>(), PlayerOptions.parseSources(single))
        assertEquals(emptyList<VideoSource>(), PlayerOptions.parseSources(null))
    }

    @Test fun `nút chất lượng của trang tách khỏi nút server và bản dịch`() {
        // YanHH3D: 5 nút chất lượng (mỗi nút một luồng) + 2 thẻ bản dịch.
        fun src(label: String, active: Boolean = false, quality: Boolean = false) =
            JSONObject().put("l", label).put("a", active).put("q", quality)
        val json = JSONObject().put(
            "sources",
            JSONArray()
                .put(src("1080", active = true, quality = true)).put(src("1080-", quality = true))
                .put(src("HD", quality = true)).put(src("4K", quality = true)).put(src("4K-", quality = true))
                .put(src("Thuyết Minh", active = true)).put(src("Vietsub")),
        )
        val sources = PlayerOptions.parseSources(json)
        val quality = PlayerOptions.qualitySources(sources)
        assertEquals(listOf("1080", "1080-", "HD", "4K", "4K-"), quality.map { it.label })
        assertEquals("1080", PlayerOptions.sourcesSummary(quality))
        assertEquals(listOf("Thuyết Minh", "Vietsub"), PlayerOptions.otherSources(sources).map { it.label })
        // Lệnh chọn gửi lại đúng vị trí trong danh sách của trang, kèm nhãn.
        val pick = PlayerOptions.pick(quality[3], fullscreen = true)
        assertEquals(3, pick.getInt("i"))
        assertEquals("4K", pick.getString("l"))
        assertEquals(true, pick.getBoolean("fs"))
        assertEquals(5, PlayerOptions.pick(PlayerOptions.otherSources(sources)[0]).getInt("i"))

        // Chỉ một nút trông như chất lượng (nhãn "HD" lẻ) → không phải lựa chọn chất lượng, vẫn là nguồn thường.
        val lone = PlayerOptions.parseSources(
            JSONObject().put("sources", JSONArray().put(src("Server 1", active = true)).put(src("Server 2")).put(src("HD", quality = true))),
        )
        assertEquals(emptyList<VideoSource>(), PlayerOptions.qualitySources(lone))
        assertEquals(listOf("Server 1", "Server 2", "HD"), PlayerOptions.otherSources(lone).map { it.label })

        // Trang chỉ có nút chất lượng → mục "Nguồn phát / bản dịch" không còn gì.
        val onlyQuality = PlayerOptions.parseSources(
            JSONObject().put("sources", JSONArray().put(src("720", quality = true)).put(src("1080", quality = true))),
        )
        assertEquals(2, PlayerOptions.qualitySources(onlyQuality).size)
        assertEquals(emptyList<VideoSource>(), PlayerOptions.otherSources(onlyQuality))
    }

    @Test fun `trang không cho chọn chất lượng hoặc dữ liệu hỏng`() {
        val html5 = PlayerOptions.parse(JSONObject().put("engine", "html5").put("rate", 1.5))!!
        assertEquals(emptyList<String>(), html5.levels)
        assertNull(html5.currentLevelLabel)
        // Chỉ số ngoài danh sách → không rõ mức đang dùng.
        assertEquals(-1, PlayerOptions.parse(JSONObject().put("rate", 1.0).put("levels", JSONArray(listOf("720p"))).put("level", 5))!!.level)
        assertNull(PlayerOptions.parse(JSONObject().put("engine", "jwplayer")))
        assertNull(PlayerOptions.parse(null))
    }
}
