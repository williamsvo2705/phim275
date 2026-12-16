package phim275.tv.com.player

import android.content.Context
import phim275.tv.com.data.PlayerPolicy

/** Lựa chọn của người xem trong trình phát mượt, giữ qua các lần mở app. */
class PlayerPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("phim275_player", Context.MODE_PRIVATE)

    var aspect: PlayerPolicy.Aspect
        get() = PlayerPolicy.Aspect.entries.getOrElse(prefs.getInt(KEY_ASPECT, 0)) { PlayerPolicy.Aspect.FIT }
        set(value) = prefs.edit().putInt(KEY_ASPECT, value.ordinal).apply()

    /** Hệ số cỡ chữ phụ đề (1 = vừa). */
    var subtitleScale: Float
        get() = prefs.getFloat(KEY_SUBTITLE_SCALE, 1f).coerceIn(0.5f, 2f)
        set(value) = prefs.edit().putFloat(KEY_SUBTITLE_SCALE, value).apply()

    /** Tăng âm lượng (millibel, 0 = tắt) — cho loa nhỏ của máy chiếu. */
    var boostMb: Int
        get() = prefs.getInt(KEY_BOOST, 0).coerceIn(0, 2_000)
        set(value) = prefs.edit().putInt(KEY_BOOST, value).apply()

    /** Đổi tần số quét của màn hình cho khớp phim (24 hình/giây → 24/48/120Hz). */
    var matchFrameRate: Boolean
        get() = prefs.getBoolean(KEY_MATCH_FPS, false)
        set(value) = prefs.edit().putBoolean(KEY_MATCH_FPS, value).apply()

    var stats: Boolean
        get() = prefs.getBoolean(KEY_STATS, false)
        set(value) = prefs.edit().putBoolean(KEY_STATS, value).apply()

    private companion object {
        const val KEY_ASPECT = "aspect"
        const val KEY_SUBTITLE_SCALE = "subtitle_scale"
        const val KEY_BOOST = "boost_mb"
        const val KEY_MATCH_FPS = "match_fps"
        const val KEY_STATS = "stats"
    }
}
