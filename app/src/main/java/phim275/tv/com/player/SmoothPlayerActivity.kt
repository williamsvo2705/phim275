package phim275.tv.com.player

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.util.TypedValue
import android.view.Display
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.SurfaceView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.text.CueGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.LoadEventInfo
import androidx.media3.exoplayer.source.MediaLoadData
import androidx.media3.exoplayer.hls.HlsManifest
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.upstream.DefaultBandwidthMeter
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.exoplayer.util.EventLogger
import phim275.tv.com.BuildConfig
import phim275.tv.com.R
import phim275.tv.com.data.DeviceProfile
import phim275.tv.com.data.NextEpisodePolicy
import phim275.tv.com.data.PlaybackCodec
import phim275.tv.com.data.PlayerOptions
import phim275.tv.com.data.PlayerPolicy
import phim275.tv.com.data.ReadAheadPolicy
import phim275.tv.com.data.SeekPolicy
import phim275.tv.com.data.SmoothResult
import phim275.tv.com.data.SmoothStream
import phim275.tv.com.data.SmoothSubtitle
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Trình phát mượt: phát luồng của trang (HLS / file video) bằng ExoPlayer trên SurfaceView.
 *
 * Gecko ghép từng khung video bằng GPU theo đồng hồ âm thanh nên phim 24 hình/giây trên màn 60Hz bị lệch nhịp
 * (đo trên máy chiếu H93A: 5–12% khoảng khung sai nhịp). ExoPlayer trả khung đúng theo lưới vsync và Android đưa
 * SurfaceView thẳng vào lớp video phần cứng → nhịp 2-3 đều tuyệt đối (0% sai nhịp), tốn ít CPU/GPU hơn.
 *
 * Điều khiển: OK dừng / phát · ◀▶ tua (giữ để tua nhanh dần) · ▼ xuống hàng nút chức năng · ▲ hiện / ẩn thông tin ·
 * Back thoát. Hàng nút: tập tiếp theo, bỏ qua mở đầu, tốc độ, chất lượng, phụ đề, âm thanh, khung hình, hẹn giờ, khác.
 */
@OptIn(UnstableApi::class)
class SmoothPlayerActivity : Activity() {

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var prefs: PlayerPrefs
    private lateinit var player: ExoPlayer
    private lateinit var root: FrameLayout
    private lateinit var surface: SurfaceView
    private lateinit var loading: ProgressBar
    private lateinit var stateIcon: ImageView
    private lateinit var osd: View
    private lateinit var bottomBar: View
    private lateinit var title: TextView
    private lateinit var subline: TextView
    private lateinit var clock: TextView
    private lateinit var ends: TextView
    private lateinit var time: TextView
    private lateinit var duration: TextView
    private lateinit var scrubber: ScrubberView
    private lateinit var actions: LinearLayout
    private lateinit var actionsScroll: HorizontalScrollView
    private lateinit var hint: TextView
    private lateinit var stats: TextView
    private lateinit var menu: View
    private lateinit var menuTitle: TextView
    private lateinit var menuNote: TextView
    private lateinit var menuItems: LinearLayout
    private lateinit var toast: TextView
    private lateinit var subtitle: TextView
    private lateinit var card: View
    private lateinit var cardKicker: TextView
    private lateinit var cardTitle: TextView
    private lateinit var cardHint: TextView

    private var started = false       // đã hiện khung hình đầu tiên
    private var finishing = false
    private var released = false
    private var startGate = true      // chờ tải trước (4K) rồi mới phát
    private var gateStartMs = 0L
    private var firstFrameMs = 0L
    private var stableSent = false
    private var lastReportMs = 0L

    private var retries = 0           // số lần đã tự nạp lại liên tiếp sau lỗi
    private var retryPending = false
    private var retryBehindLive = false
    private var lastErrorMs = 0L
    private var stallSinceMs = 0L
    private var stallRecoveries = 0

    /** Tải trước các đoạn phim sắp tới bằng vài kết nối song song (null = không dùng được, vd. ổ đĩa gần đầy). */
    private var readAhead: SegmentReadAhead? = null
    /** Mốc bắt đầu và độ dài (ms) từng đoạn của playlist đang phát — để biết đoạn bị bỏ qua nằm ở phút nào. */
    private var segmentTimesMs: List<LongArray> = emptyList()
    /** Các đoạn máy chủ làm mất, trình phát đã nhảy qua nhưng chưa báo cho người xem: [bắt đầu, độ dài] (ms). */
    private val skippedRanges = ArrayList<LongArray>()
    /** Các lần đứng hình giữa chừng gần đây (hết đệm vì máy chủ phim chậm). */
    private val stallTimes = ArrayList<Long>()
    private var midStallSinceMs = 0L
    private var lastSeekMs = 0L
    private var lastQualityHintMs = 0L

    private var seekDeltaSec = 0
    private var seekFromMs = -1L

    private var osdShown = false
    private var pauseIconShown = false
    private var chipKeys: List<String> = emptyList()
    private var chipActions: Map<String, () -> Unit> = emptyMap()
    private var lastChipKey: String? = null
    private var menuLevel: (() -> Unit)? = null // bảng con đang mở → Back quay về bảng cha
    private var menuFromChips = false

    private var nextLabel: String? = null       // tên tập kế (trang báo) — null = không có
    private var autoNext = true
    /** Nút chất lượng của trang (mỗi nút một luồng riêng, vd. 1080 / HD / 4K) và nút đang dùng (-1 = không rõ). */
    private var siteQualities: List<String> = emptyList()
    private var siteQualityActive = -1
    private var streamUri: Uri = Uri.EMPTY
    private var streamIsHls = false
    private var subtitleConfigs: List<MediaItem.SubtitleConfiguration> = emptyList()
    /** Đã thử đọc luồng theo cách còn lại (HLS ↔ file video) một lần. */
    private var formatFlipped = false
    /** App báo danh sách nút chất lượng của trang (tới sau khi trình phát đã mở) → thêm nút "Chất lượng" vào hàng nút. */
    private val qualityListener: (List<String>, Int) -> Unit = { labels, active ->
        siteQualities = labels
        siteQualityActive = active
        if (osdShown) renderChips()
    }
    private var nextDismissed = false           // Back trên thẻ tập kế → không hiện lại, hết phim thì về trang
    private var shownCard = CardKind.NONE
    private var stillAsking = false             // đang hỏi "Bạn vẫn đang xem chứ?"
    private var sleepWarnDismissed = false

    private var aspect = PlayerPolicy.Aspect.FIT
    private var videoRatio = 0f
    private var sublineBase = ""
    private var decoderName: String? = null
    private var bandwidthBps = 0L
    /** Tốc độ bit của phim, ước từ các đoạn đã tải (playlist chỉ một mức thường không ghi sẵn); lấy mức cao nhất từng thấy. */
    private var mediaBitrateBps = 0L
    private var measuredFps = 0f
    private var fpsFromMs = 0L
    private var fpsFromFrames = 0
    private var modeMatched = false
    private var enhancer: LoudnessEnhancer? = null

    private var statsAtMs = 0L
    private var statsRendered = 0
    private var statsDropped = 0

    private var backDown = false
    private var modeKey = 0                     // phím vừa đổi chế độ (mở bảng, vào hàng nút) → bỏ qua các lần lặp của nó
    private val swallowUp = HashSet<Int>()

    private enum class CardKind { NONE, NEXT, SLEEP, STILL }
    private class Chip(val key: String, val label: String, val onClick: () -> Unit)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        setContentView(R.layout.activity_smooth_player)
        prefs = PlayerPrefs(this)
        root = findViewById(R.id.player_root)
        surface = findViewById(R.id.player_surface)
        loading = findViewById(R.id.player_loading)
        stateIcon = findViewById(R.id.player_state)
        osd = findViewById(R.id.player_osd)
        bottomBar = findViewById(R.id.player_bottom)
        title = findViewById(R.id.player_title)
        subline = findViewById(R.id.player_subline)
        clock = findViewById(R.id.player_clock)
        ends = findViewById(R.id.player_ends)
        time = findViewById(R.id.player_time)
        duration = findViewById(R.id.player_duration)
        scrubber = findViewById(R.id.player_scrubber)
        actions = findViewById(R.id.player_actions)
        actionsScroll = findViewById(R.id.player_actions_scroll)
        hint = findViewById(R.id.player_hint)
        stats = findViewById(R.id.player_stats)
        menu = findViewById(R.id.player_menu)
        menuTitle = findViewById(R.id.player_menu_title)
        menuNote = findViewById(R.id.player_menu_note)
        menuItems = findViewById(R.id.player_menu_items)
        toast = findViewById(R.id.player_toast)
        subtitle = findViewById(R.id.player_subtitle)
        card = findViewById(R.id.player_next)
        cardKicker = findViewById(R.id.player_next_kicker)
        cardTitle = findViewById(R.id.player_next_title)
        cardHint = findViewById(R.id.player_next_hint)

        nextLabel = intent.getStringExtra(EXTRA_NEXT_LABEL)
        autoNext = intent.getBooleanExtra(EXTRA_AUTO_NEXT, true)
        qualitySink = qualityListener
        pendingQualities?.let { (labels, active) ->
            pendingQualities = null
            qualityListener(labels, active)
        }
        aspect = prefs.aspect
        // Hẹn giờ đã hết trong lúc không xem (đã thoát ra duyệt trang) → coi như chưa đặt.
        if (sleepDeadlineMs > 0 && sleepDeadlineMs <= SystemClock.elapsedRealtime()) sleepDeadlineMs = 0

        val url = intent.dataString
        if (url == null) {
            finish()
            return
        }
        title.text = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        sublineBase = intent.getStringExtra(EXTRA_SUBTITLE).orEmpty()
        subline.text = sublineBase
        applySubtitleScale()
        stats.visibility = if (prefs.stats) View.VISIBLE else View.GONE

        val subtitles = pendingSubtitles
        pendingSubtitles = emptyList()
        player = buildPlayer()
        player.setVideoSurfaceView(surface)
        if (sessionSpeed != 1f) player.playbackParameters = PlaybackParameters(sessionSpeed)
        streamUri = Uri.parse(url)
        streamIsHls = intent.getBooleanExtra(EXTRA_HLS, false)
        subtitleConfigs = subtitles.map(::subtitleConfig)
        player.setMediaItem(mediaItem(), startMs())
        player.prepare()
        // Chưa phát ngay: đủ dữ liệu (STATE_READY) mới phát; video 4K chờ thêm vài giây đệm (xem maybeStartPlayback).
        player.playWhenReady = false
        gateStartMs = SystemClock.uptimeMillis()

        root.addOnLayoutChangeListener { _, l, t, r, b, ol, ot, or, ob ->
            if (r - l != or - ol || b - t != ob - ot) layoutVideo()
        }
        root.requestFocus()
        handler.post(heartbeat)
        showOsd()
    }

    private fun startMs() = (intent.getDoubleExtra(EXTRA_START_SEC, 0.0) * 1000).toLong()

    private fun mediaItem(): MediaItem = MediaItem.Builder().setUri(streamUri)
        // Playlist nhiều trang không có đuôi .m3u8 (vd. https://embed…/eyJ0…) → báo rõ là HLS.
        .apply { if (streamIsHls) setMimeType(MimeTypes.APPLICATION_M3U8) }
        .setSubtitleConfigurations(subtitleConfigs)
        .build()

    /** Đủ đệm → phát. Video độ phân giải cao: chờ thêm (tối đa vài giây) để bộ giải mã không bị dồn lúc mới vào. */
    private fun maybeStartPlayback() {
        if (!startGate || finishing) return
        val need = SmoothResult.prebufferMs(player.videoFormat?.height ?: 0)
        val waited = SystemClock.uptimeMillis() - gateStartMs
        if (player.totalBufferedDuration >= need || waited >= MAX_GATE_MS) {
            startGate = false
            player.playWhenReady = true
            updateLoading()
            return
        }
        updateLoading()
        handler.removeCallbacks(gatePoll)
        handler.postDelayed(gatePoll, GATE_POLL_MS)
    }

    private val gatePoll = Runnable { maybeStartPlayback() }

    private fun play() {
        startGate = false
        player.play()
        updateLoading()
    }

    private fun pause() {
        startGate = false // người xem chủ động dừng trong lúc chờ đệm → không tự phát nữa
        player.pause()
        updateLoading()
    }

    /** Người xem đang cho dừng (không tính đang đệm / chưa bắt đầu). */
    private fun isPaused() = started && !startGate && !player.playWhenReady

    private fun updateLoading() {
        val state = player.playbackState
        val busy = state == Player.STATE_BUFFERING || retryPending || (startGate && state == Player.STATE_READY)
        loading.visibility = if (busy) View.VISIBLE else View.GONE
    }

    /** Mỗi giây: báo vị trí cho app, thẻ nhắc, hẹn giờ, thống kê khung hình, báo "đã phát ổn định". */
    private val heartbeat = object : Runnable {
        override fun run() {
            if (finishing) return
            val now = SystemClock.uptimeMillis()
            val pos = player.currentPosition / 1000.0
            val dur = durationSec()
            if (player.isPlaying && now - lastReportMs >= REPORT_MS) {
                lastReportMs = now
                host?.onSmoothPosition(pos, dur, false)
            }
            if (!stableSent && firstFrameMs > 0 && player.isPlaying && now - firstFrameMs >= STABLE_MS) {
                stableSent = true
                host?.onSmoothStable()
            }
            // Phát yên ổn được một lúc sau lỗi → lần rớt mạng sau lại được thử đủ số lần.
            if (retries > 0 && player.isPlaying && now - lastErrorMs >= RETRY_RESET_MS) retries = 0
            checkStartStall(now)
            if (finishing) return // vừa trả về trình phát của trang
            checkSleep()
            updateCard(pos, dur)
            announceSkips(player.currentPosition)
            syncUrgency()
            if (osdShown) renderChips()
            measureFrameRate(now)
            logFrameStats(now)
            updateStats()
            handler.postDelayed(this, HEARTBEAT_MS)
        }
    }

    /**
     * Đã tải đủ dữ liệu mà mãi không có khung hình đầu tiên (bộ giải mã của máy bị kẹt lúc khởi tạo): dựng lại một
     * lần; vẫn kẹt thì trả về trình phát của trang thay vì để vòng xoay quay mãi.
     */
    private fun checkStartStall(now: Long) {
        if (started || retryPending) return
        if (player.playbackState != Player.STATE_BUFFERING || player.totalBufferedDuration < STALL_BUFFER_MS) {
            stallSinceMs = 0L
            return
        }
        if (stallSinceMs == 0L) {
            stallSinceMs = now
            return
        }
        if (now - stallSinceMs < STALL_MS) return
        stallSinceMs = 0L
        if (stallRecoveries++ > 0) {
            finishWith(SmoothResult.ERROR, "STALLED_BEFORE_FIRST_FRAME")
            return
        }
        Log.w(TAG, "Đủ dữ liệu (${player.totalBufferedDuration}ms) mà chưa có hình → dựng lại trình phát")
        player.stop()
        player.prepare()
    }

    private fun logFrameStats(now: Long) {
        val counters = player.videoDecoderCounters ?: return
        counters.ensureUpdated()
        if (statsAtMs == 0L) {
            statsAtMs = now
            statsRendered = counters.renderedOutputBufferCount
            statsDropped = counters.droppedBufferCount
            return
        }
        if (now - statsAtMs < STATS_MS) return
        val shown = counters.renderedOutputBufferCount - statsRendered
        val dropped = counters.droppedBufferCount - statsDropped
        if (shown + dropped > 0) {
            Log.i(TAG, "Khung hình: %d hiện, %d bỏ (%.1f%%) trong %.0f giây · %s".format(
                shown, dropped, 100.0 * dropped / (shown + dropped), (now - statsAtMs) / 1000.0,
                player.videoFormat?.let { "${it.width}x${it.height}" } ?: "?"))
            readAhead?.stats()?.let { Log.i(TAG, "$it · đệm ${player.totalBufferedDuration / 1000} giây") }
        }
        statsAtMs = now
        statsRendered = counters.renderedOutputBufferCount
        statsDropped = counters.droppedBufferCount
    }

    // ───────────────────────────── Trình phát ─────────────────────────────

    private fun buildPlayer(): ExoPlayer {
        val headers = buildMap {
            intent.getStringExtra(EXTRA_REFERER)?.let { put("Referer", it) }
            intent.getStringExtra(EXTRA_ORIGIN)?.let { put("Origin", it) }
        }
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(intent.getStringExtra(EXTRA_UA) ?: DEFAULT_UA)
            .setDefaultRequestProperties(headers)
            .setAllowCrossProtocolRedirects(true)
            .setConnectTimeoutMs(NETWORK_TIMEOUT_MS)
            .setReadTimeoutMs(NETWORK_TIMEOUT_MS)
        // Máy chiếu ~1,6GB RAM: đệm 40 giây (máy RAM thấp 30) thay vì mặc định 50, nhưng luôn giữ đầy — trước đây
        // để tụt xuống 15 giây mới tải tiếp nên gặp một đoạn máy chủ trả lời chậm là hết đệm. Sau một lần đứng hình
        // chờ đủ 4 giây mới phát lại, khỏi chạy được vài giây lại đứng. Giữ lại một đoạn vừa xem để tua lùi 10 giây
        // chạy ngay, không phải tải lại.
        val lowRam = DeviceProfile.isLowRam(this)
        val bufferMs = if (lowRam) 30_000 else 40_000
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(bufferMs, bufferMs, 1_500, 4_000)
            .setBackBuffer(if (lowRam) 10_000 else 30_000, true)
            .build()
        // Đoạn phim HLS: tải trước vài đoạn song song ra đĩa (xem SegmentReadAhead) — phần đệm thật sự vì thế dài hơn
        // con số trên chừng nửa phút mà không tốn thêm RAM.
        val network = withCookies(http)
        readAhead = SegmentReadAhead.create(this, network, readAheadListener)
        // Trang cất đoạn phim "đội lốt ảnh" (PNG dán ở đầu mỗi đoạn): bóc đi, kẻo bộ tách luồng lúc đọc được lúc không.
        val media = DisguisedTsDataSource.Factory(readAhead?.factory ?: network) { bytes ->
            Log.i(TAG, "Đoạn phim đội lốt ảnh → bóc $bytes byte đầu mỗi đoạn")
        }
        // Bắt đầu ở chất lượng cao (wifi trong nhà) thay vì mức thấp rồi mới tăng dần.
        val bandwidth = DefaultBandwidthMeter.Builder(this).setInitialBitrateEstimate(INITIAL_BITRATE).build()
        val audio = AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build()
        return ExoPlayer.Builder(this, DefaultRenderersFactory(this).setEnableDecoderFallback(true))
            .setLoadControl(loadControl)
            .setBandwidthMeter(bandwidth)
            .setMediaSourceFactory(
                DefaultMediaSourceFactory(PlaylistCopyDataSource.Factory(takePlaylistCopies(), media))
                    .setLoadErrorHandlingPolicy(PatientLoadErrors()),
            )
            // Ứng dụng khác lên tiếng (trợ lý giọng nói, cuộc gọi) → tự dừng, xong thì phát tiếp.
            .setAudioAttributes(audio, true)
            .setHandleAudioBecomingNoisy(true)
            .build().also { p ->
                p.addListener(playerListener)
                if (BuildConfig.DEBUG) p.addAnalyticsListener(EventLogger("Phim275Exo"))
                p.addAnalyticsListener(object : AnalyticsListener {
                    override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
                        Log.i(TAG, "Bỏ $droppedFrames khung trong ${elapsedMs}ms")
                    }

                    override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
                        Log.i(TAG, "Bộ giải mã: $decoderName")
                        this@SmoothPlayerActivity.decoderName = decoderName
                    }

                    override fun onBandwidthEstimate(eventTime: AnalyticsListener.EventTime, totalLoadTimeMs: Int, totalBytesLoaded: Long, bitrateEstimate: Long) {
                        bandwidthBps = bitrateEstimate
                        syncAmple()
                    }

                    override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData) {
                        val spanMs = mediaLoadData.mediaEndTimeMs - mediaLoadData.mediaStartTimeMs
                        if (mediaLoadData.dataType != C.DATA_TYPE_MEDIA || mediaLoadData.mediaStartTimeMs == C.TIME_UNSET ||
                            mediaLoadData.mediaEndTimeMs == C.TIME_UNSET || spanMs < 1_000 || loadEventInfo.bytesLoaded <= 0
                        ) return
                        mediaBitrateBps = maxOf(mediaBitrateBps, loadEventInfo.bytesLoaded * 8_000 / spanMs)
                        syncAmple()
                    }

                    // Lỗi tải mà ExoPlayer tự thử lại (chưa thành lỗi phát) — không ghi thì bản phát hành không để lại dấu vết.
                    override fun onLoadError(
                        eventTime: AnalyticsListener.EventTime, loadEventInfo: LoadEventInfo, mediaLoadData: MediaLoadData,
                        error: IOException, wasCanceled: Boolean,
                    ) {
                        if (wasCanceled) return
                        // Tên lớp lỗi của Media3 bị rút gọn trong bản phát hành → lỗi HTTP thì ghi thẳng mã trạng thái.
                        val what = when (error) {
                            is HttpDataSource.InvalidResponseCodeException -> "HTTP ${error.responseCode}"
                            is HttpDataSource.HttpDataSourceException ->
                                error.cause?.let { "${it.javaClass.simpleName}: ${it.message?.take(120)}" } ?: error.message?.take(120)
                            else -> "${error.javaClass.simpleName}: ${error.message?.take(120)}"
                        }
                        Log.w(TAG, "Tải hỏng ($what) · …${loadEventInfo.uri.toString().takeLast(48)}")
                    }

                    override fun onAudioUnderrun(eventTime: AnalyticsListener.EventTime, bufferSize: Int, bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {
                        Log.w(TAG, "Hụt tiếng: ${elapsedSinceLastFeedMs}ms không có dữ liệu âm thanh (ở giây ${eventTime.currentPlaybackPositionMs / 1000})")
                    }

                    override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
                        Log.w(TAG, "Lỗi đường tiếng: ${audioSinkError.message?.take(160)}")
                    }
                })
            }
    }

    /**
     * Gửi cookie trang đã dùng (vd. cf_clearance của Cloudflare) — chỉ gắn vào yêu cầu tới đúng máy chủ đã cấp cookie
     * đó. (Máy chủ ấy trả lời bằng chuyển hướng thì yêu cầu kế vẫn mang theo header: DefaultHttpDataSource tự theo
     * chuyển hướng với cùng bộ header.)
     */
    private fun withCookies(upstream: DefaultHttpDataSource.Factory): DataSource.Factory {
        val cookies = pendingCookies
        pendingCookies = emptyMap()
        if (cookies.isEmpty()) return upstream
        return ResolvingDataSource.Factory(upstream) { spec ->
            val cookie = spec.uri.host?.lowercase()?.let { cookies[it] }
            if (cookie == null) spec else spec.withAdditionalHeaders(mapOf("Cookie" to cookie))
        }
    }

    /**
     * Máy chủ bảo "chậm lại" (429) hoặc đang lỗi tạm (5xx): thử lại giãn dần 1 → 2 → 4 giây thay vì mặc định dồn dập
     * 0 → 1 → 2 giây rồi báo lỗi. Kho Google của nhiều trang phim cứ xem liên tục một lúc là trả 429 vài lần liền;
     * xin lại dồn dập chỉ làm nó từ chối thêm. (Đoạn phim đi qua bộ tải trước thì bộ ấy đã tự kiên nhẫn trước rồi.)
     */
    private class PatientLoadErrors : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            val usual = super.getRetryDelayMsFor(loadErrorInfo)
            val status = (loadErrorInfo.exception as? HttpDataSource.InvalidResponseCodeException)?.responseCode ?: return usual
            if (usual == C.TIME_UNSET || !ReadAheadPolicy.isThrottle(status)) return usual
            return ReadAheadPolicy.throttleRetryDelayMs(loadErrorInfo.errorCount + 1, waited = true)
        }
    }

    private val readAheadListener = object : SegmentReadAhead.Listener {
        override fun onSegmentSkipped(index: Int) {
            handler.post { if (!finishing) noteSkippedSegment(index) }
        }

        override fun onReadAheadLog(message: String) {
            Log.i(TAG, message)
        }
    }

    /**
     * Đưa danh sách đoạn của tập cho bộ tải trước. Chỉ phim HLS đã có đủ danh sách (không phải phát trực tiếp), mỗi
     * đoạn là một file riêng, không trùng địa chỉ; còn lại để ExoPlayer tự tải như thường.
     */
    private fun syncReadAhead() {
        val ahead = readAhead ?: return
        val playlist = (player.currentManifest as? HlsManifest)?.mediaPlaylist
        val whole = playlist != null && playlist.hasEndTag && playlist.segments.none { it.byteRangeLength != C.LENGTH_UNSET.toLong() }
        val urls = if (playlist != null && whole) playlist.segments.map { UriUtil.resolveToUri(playlist.baseUri, it.url).toString() } else emptyList()
        if (playlist == null || urls.isEmpty() || urls.toSet().size != urls.size) {
            segmentTimesMs = emptyList()
            ahead.setPlaylist(emptyList())
            return
        }
        segmentTimesMs = playlist.segments.map { longArrayOf(it.relativeStartTimeUs / 1000, it.durationUs / 1000) }
        ahead.setPlaylist(urls)
    }

    /** Mạng dư sức so với phim → bộ tải trước khỏi dè sẻn lúc đệm thấp (xem [ReadAheadPolicy.linkIsAmple]). */
    private fun syncAmple() {
        readAhead?.setAmple(ReadAheadPolicy.linkIsAmple(bandwidthBps, mediaBitrateBps))
    }

    /** Đệm còn thấp (mới mở, vừa tua, đang đứng hình) → bộ tải trước dồn băng thông cho đoạn đang cần. */
    private fun syncUrgency() {
        val ahead = readAhead ?: return
        ahead.setUrgent(player.playbackState != Player.STATE_READY || player.totalBufferedDuration < ReadAheadPolicy.URGENT_BUFFER_MS)
    }

    private fun noteSkippedSegment(index: Int) {
        val range = segmentTimesMs.getOrNull(index) ?: return
        Log.w(TAG, "Đoạn ${index + 1} mất trên máy chủ → nhảy qua ${range[1] / 1000} giây ở giây ${range[0] / 1000}")
        if (skippedRanges.none { it[0] == range[0] }) skippedRanges += range
    }

    /** Phim vừa chạy tới chỗ máy chủ làm mất một đoạn → nói cho người xem biết vì sao hình nhảy. */
    private fun announceSkips(positionMs: Long) {
        if (skippedRanges.isEmpty() || !player.isPlaying) return
        var lostMs = 0L
        val each = skippedRanges.iterator()
        while (each.hasNext()) {
            val range = each.next()
            if (positionMs >= range[0] - 1_000 && positionMs <= range[0] + range[1] + 4_000) {
                lostMs += range[1]
                each.remove()
            }
        }
        if (lostMs > 0) showToast("Máy chủ của trang thiếu một đoạn phim · đã bỏ qua ${(lostMs + 500) / 1000} giây", STALL_TOAST_MS)
    }

    private fun stateName(state: Int): String = when (state) {
        Player.STATE_IDLE -> "NGHỈ"
        Player.STATE_BUFFERING -> "ĐANG ĐỆM"
        Player.STATE_READY -> "SẴN SÀNG"
        Player.STATE_ENDED -> "HẾT PHIM"
        else -> state.toString()
    }

    /** Đứng hình giữa chừng vì hết đệm — không tính lúc mới mở, lúc tua và lúc đang nối lại sau lỗi. */
    private fun trackStall(state: Int) {
        val now = SystemClock.uptimeMillis()
        if (state == Player.STATE_BUFFERING) {
            if (!started || retryPending || !player.playWhenReady || now - lastSeekMs <= SEEK_SETTLE_MS || midStallSinceMs != 0L) return
            midStallSinceMs = now
            stallTimes += now
            stallTimes.removeAll { now - it > ReadAheadPolicy.STALL_WINDOW_MS }
            Log.w(TAG, "Đứng hình ở giây ${player.currentPosition / 1000} · mạng ~${mbps(bandwidthBps)} · ${readAhead?.stats() ?: "không tải trước"}")
            handler.removeCallbacks(stallNote)
            handler.postDelayed(stallNote, STALL_NOTE_MS)
        } else if (state == Player.STATE_READY && midStallSinceMs != 0L) {
            Log.i(TAG, "Phát lại sau ${(now - midStallSinceMs) / 100 / 10.0} giây đứng hình")
            midStallSinceMs = 0L
            handler.removeCallbacks(stallNote)
        }
    }

    /** Đứng hình đã vài giây: nói rõ đang chờ máy chủ phim; bị nhiều lần thì gợi ý đổi sang mức chất lượng khác của trang. */
    private val stallNote = Runnable {
        if (finishing || midStallSinceMs == 0L || player.playbackState != Player.STATE_BUFFERING) return@Runnable
        val now = SystemClock.uptimeMillis()
        // Kho phim vừa trả 429 / 5xx: nói đúng lý do — không phải mạng nhà, cũng không phải máy chủ chậm.
        val throttled = readAhead?.refusedWithin(THROTTLE_NOTE_WINDOW_MS) == true
        if (ReadAheadPolicy.shouldHintOtherQuality(stallTimes, now, lastQualityHintMs, siteQualities.size > 1)) {
            lastQualityHintMs = now
            val why = if (throttled) "Kho phim của mức ${qualitySummary()} đang giới hạn lượt tải" else "Máy chủ của mức ${qualitySummary()} đang chậm"
            showToast("$why · bấm ▼ rồi chọn Chất lượng để thử mức khác", STALL_HINT_TOAST_MS)
        } else if (throttled) {
            showToast("Kho phim của trang đang giới hạn lượt tải · đang chờ để tải tiếp…", STALL_TOAST_MS)
        } else {
            showToast("Máy chủ phim phản hồi chậm · đang tải tiếp…", STALL_TOAST_MS)
        }
    }

    private val playerListener = object : Player.Listener {
        override fun onTimelineChanged(timeline: Timeline, reason: Int) {
            syncReadAhead()
        }

        override fun onPlaybackStateChanged(state: Int) {
            Log.i(TAG, "Trạng thái ${stateName(state)} ở giây ${player.currentPosition / 100 / 10.0} · đệm ${player.totalBufferedDuration / 100 / 10.0} giây")
            updateLoading()
            trackStall(state)
            syncUrgency()
            if (state != Player.STATE_ENDED && stillAsking) { // đã tua lùi khỏi cuối phim → câu hỏi hết nghĩa
                stillAsking = false
                refreshCard()
            }
            updateHint()
            when (state) {
                Player.STATE_READY -> {
                    maybeStartPlayback()
                    updateOsd()
                }
                Player.STATE_ENDED -> onEnded()
                else -> Unit
            }
        }

        override fun onRenderedFirstFrame() {
            if (!started) Log.i(TAG, "Bắt đầu phát ${player.videoFormat?.let { "${it.width}x${it.height} ${it.frameRate}fps" }}")
            started = true
            if (firstFrameMs == 0L) firstFrameMs = SystemClock.uptimeMillis()
            updateLoading()
            scheduleHide()
            maybeMatchFrameRate()
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            keepScreenOn(isPlaying)
            if (!isPlaying && !startGate) host?.onSmoothPosition(player.currentPosition / 1000.0, durationSec(), true)
            // Dừng không phải do bấm OK (ứng dụng khác chiếm tiếng, bấm Home…) cũng hiện lớp điều khiển.
            if (isPaused() && !osdShown) showOsd() else updateOsd()
            syncPauseIcon()
            scheduleHide()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            syncPauseIcon()
            scheduleHide()
        }

        override fun onPositionDiscontinuity(oldPosition: Player.PositionInfo, newPosition: Player.PositionInfo, reason: Int) {
            fpsFromMs = 0L // đo lại tốc độ khung hình sau khi tua
            if (reason == Player.DISCONTINUITY_REASON_SEEK || reason == Player.DISCONTINUITY_REASON_SEEK_ADJUSTMENT) {
                lastSeekMs = SystemClock.uptimeMillis()
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            if (videoSize.width == 0 || videoSize.height == 0) return
            videoRatio = videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height
            subline.text = listOfNotNull(sublineBase.takeIf { it.isNotBlank() }, "${videoSize.height}p").joinToString(" · ")
            root.post(::layoutVideo)
        }

        override fun onTracksChanged(tracks: Tracks) {
            if (osdShown) renderChips()
        }

        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            releaseEnhancer()
            applyBoost()
        }

        override fun onCues(cueGroup: CueGroup) {
            val text = cueGroup.cues.mapNotNull { it.text }.joinToString("\n")
            subtitle.text = text
            subtitle.visibility = if (text.isBlank()) View.GONE else View.VISIBLE
        }

        override fun onPlayerError(error: PlaybackException) {
            val failed = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.dataSpec?.uri
            Log.w(TAG, "Lỗi phát (${error.errorCodeName}): ${error.cause}${failed?.let { " · ${it.toString().take(160)}" }.orEmpty()}")
            lastErrorMs = SystemClock.uptimeMillis()
            // Chưa phát được vì sai định dạng: app đoán nhầm loại luồng (địa chỉ không có đuôi .m3u8 / .mp4 mà tiện ích
            // lại chưa kịp thấy phản hồi của máy chủ) → đọc lại theo cách còn lại một lần rồi mới chịu thua.
            val wrongFormat = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
                error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED
            if (!started && !formatFlipped && wrongFormat) {
                formatFlipped = true
                streamIsHls = !streamIsHls
                Log.i(TAG, "Đọc lại luồng như ${if (streamIsHls) "playlist HLS" else "file video"}")
                player.setMediaItem(mediaItem(), startMs())
                player.prepare()
                return
            }
            val attempt = retries + 1
            val transient = error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            // Đang xem mà rớt mạng: thử lại vài lần, giãn dần. Chưa phát được khung nào: chỉ thử lại một lần khi lỗi
            // là do đường truyền — còn lại (403, sai định dạng…) trả ngay về trình phát của trang.
            val delay = when {
                started -> PlayerPolicy.retryDelayMs(attempt)
                transient && attempt == 1 -> PlayerPolicy.retryDelayMs(1)
                else -> null
            }
            if (delay == null) {
                finishWith(SmoothResult.ERROR, error.errorCodeName)
                return
            }
            retries = attempt
            retryPending = true
            retryBehindLive = error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW
            updateLoading()
            if (started) showToast(PlayerPolicy.retryNotice(error.errorCode, attempt))
            handler.removeCallbacks(retry)
            handler.postDelayed(retry, delay)
        }
    }

    /** Nạp lại ở đúng chỗ đang xem. */
    private val retry = Runnable {
        retryPending = false
        if (finishing) return@Runnable
        if (retryBehindLive) player.seekToDefaultPosition()
        player.prepare()
        updateLoading()
    }

    private fun onEnded() {
        val dur = durationSec()
        if (sleepAtEnd) { // hẹn giờ "hết tập này": dừng ở đây, không tự sang tập sau
            sleepAtEnd = false
            sleepDeadlineMs = 0
            host?.onSmoothPosition(dur, dur, true)
            releaseScreenNow()
            showOsd()
            showToast("Hẹn giờ · đã hết tập, phim dừng ở đây")
            return
        }
        val auto = nextLabel != null && autoNext && !nextDismissed
        if (!auto) {
            finishWith(SmoothResult.ENDED)
            return
        }
        if (PlayerPolicy.shouldAskStillWatching(idleAutoAdvances)) {
            stillAsking = true
            host?.onSmoothPosition(dur, dur, true)
            releaseScreenNow()
            updateCard(dur, dur)
            return
        }
        idleAutoAdvances++
        finishWith(SmoothResult.NEXT, auto = true)
    }

    private fun playNext() {
        if (nextLabel == null) finishWith(SmoothResult.ENDED) else finishWith(SmoothResult.NEXT)
    }

    private fun durationSec(): Double = player.duration.takeIf { it != C.TIME_UNSET && it > 0 }?.div(1000.0) ?: 0.0

    // ───────────────────────────── Màn hình ─────────────────────────────

    private val releaseScreen = Runnable { window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }

    /** Đang phát: giữ màn hình sáng. Dừng lâu: thôi giữ để TV / máy chiếu được bật màn hình chờ. */
    private fun keepScreenOn(playing: Boolean) {
        handler.removeCallbacks(releaseScreen)
        if (playing) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else handler.postDelayed(releaseScreen, SCREEN_RELEASE_MS)
    }

    private fun releaseScreenNow() {
        handler.removeCallbacks(releaseScreen)
        releaseScreen.run()
    }

    /** Đặt mặt video theo kiểu khung hình đang chọn (vừa khít / phóng to / kéo giãn). */
    private fun layoutVideo() {
        if (videoRatio <= 0f || root.width == 0 || root.height == 0) return
        val (w, h) = PlayerPolicy.surfaceSize(root.width, root.height, videoRatio, aspect)
        val lp = surface.layoutParams
        if (lp.width == w && lp.height == h) return
        surface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
    }

    private fun cycleAspect() {
        aspect = aspect.next()
        prefs.aspect = aspect
        layoutVideo()
        renderChips()
        showToast("Khung hình: ${aspect.label}")
    }

    @Suppress("DEPRECATION")
    private fun currentDisplay(): Display? = if (Build.VERSION.SDK_INT >= 30) display else windowManager.defaultDisplay

    /** Tốc độ khung hình của phim: luồng ghi sẵn thì dùng, không thì lấy số đo được. */
    private fun contentFps(): Float? =
        player.videoFormat?.frameRate?.takeIf { it > 0f } ?: PlayerPolicy.snapFrameRate(measuredFps)

    /** Đếm khung hình thật trong vài giây phát liền (luồng HLS thường không ghi tốc độ khung hình). */
    private fun measureFrameRate(now: Long) {
        val counters = player.videoDecoderCounters
        if (counters == null || !player.isPlaying || player.playbackParameters.speed != 1f) {
            fpsFromMs = 0L
            return
        }
        counters.ensureUpdated()
        val frames = counters.renderedOutputBufferCount + counters.droppedBufferCount
        if (fpsFromMs == 0L) {
            fpsFromMs = now
            fpsFromFrames = frames
            return
        }
        val elapsed = now - fpsFromMs
        if (elapsed < FPS_WINDOW_MS) return
        measuredFps = (frames - fpsFromFrames) * 1000f / elapsed
        fpsFromMs = now
        fpsFromFrames = frames
        maybeMatchFrameRate()
    }

    /** Tùy chọn "Khớp tần số quét": đổi màn hình sang chế độ chia hết cho tốc độ khung hình của phim (một lần mỗi phim). */
    private fun maybeMatchFrameRate() {
        if (modeMatched || !started || !prefs.matchFrameRate) return
        val fps = contentFps() ?: return
        val display = currentDisplay() ?: return
        modeMatched = true
        val modes = display.supportedModes.map { PlayerPolicy.DisplayMode(it.modeId, it.physicalWidth, it.physicalHeight, it.refreshRate) }
        val pick = PlayerPolicy.pickDisplayMode(modes, display.mode.modeId, fps)
        if (pick == null) {
            Log.i(TAG, "Khớp tần số quét: giữ nguyên ${display.mode.refreshRate}Hz cho phim $fps hình/giây (${modes.size} chế độ)")
            return
        }
        val hz = modes.first { it.id == pick }.refreshRate
        Log.i(TAG, "Khớp tần số quét: chuyển sang ${hz}Hz cho phim $fps hình/giây")
        window.attributes = window.attributes.also { it.preferredDisplayModeId = pick }
        showToast("Màn hình chuyển sang ${hz.roundToInt()}Hz cho khớp phim")
    }

    // ───────────────────────────── Âm thanh ─────────────────────────────

    private fun releaseEnhancer() {
        try {
            enhancer?.release()
        } catch (_: RuntimeException) {
        }
        enhancer = null
    }

    /** Tăng âm lượng vượt mức 100% (có giới hạn đỉnh nên không vỡ tiếng) — cho loa nhỏ của máy chiếu. */
    private fun applyBoost(): Boolean {
        val gain = prefs.boostMb
        return try {
            if (gain <= 0) {
                enhancer?.enabled = false
                true
            } else {
                val session = player.audioSessionId
                if (session == C.AUDIO_SESSION_ID_UNSET) return false
                val e = enhancer ?: LoudnessEnhancer(session).also { enhancer = it }
                e.setTargetGain(gain)
                e.enabled = true
                true
            }
        } catch (e: RuntimeException) { // thiết bị không có bộ tăng âm
            Log.w(TAG, "Không bật được tăng âm lượng: $e")
            enhancer = null
            false
        }
    }

    // ───────────────────────────── Lớp điều khiển ─────────────────────────────

    private val autoHide = Runnable { if (!osdSticky()) hideOsd() }

    private val tick = object : Runnable {
        override fun run() {
            if (!osdShown || finishing) return
            updateOsd()
            handler.postDelayed(this, TICK_MS)
        }
    }

    /** Các lúc lớp điều khiển đứng yên không tự ẩn: đang dừng, chưa có hình, đang tua, đang mở bảng, hết phim. */
    private fun osdSticky() = menu.visibility == View.VISIBLE || isPaused() || !started || seekFromMs >= 0 ||
        player.playbackState == Player.STATE_ENDED

    private fun showOsd() {
        if (!osdShown) {
            osdShown = true
            renderChips()
            osd.animate().cancel()
            osd.alpha = 0f
            osd.visibility = View.VISIBLE
            osd.animate().alpha(1f).setStartDelay(0).setDuration(160).withEndAction(null).start()
            liftSubtitle(true)
            handler.removeCallbacks(tick)
            handler.postDelayed(tick, TICK_MS)
        }
        updateOsd()
        updateHint()
        syncPauseIcon()
        scheduleHide()
    }

    private fun hideOsd() {
        if (!osdShown) return
        if (actions.hasFocus()) leaveChips()
        osdShown = false
        handler.removeCallbacks(tick)
        handler.removeCallbacks(autoHide)
        osd.animate().cancel()
        osd.animate().alpha(0f).setStartDelay(0).setDuration(220).withEndAction { osd.visibility = View.GONE }.start()
        liftSubtitle(false)
        syncPauseIcon()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(autoHide)
        if (!osdShown || osdSticky()) return
        handler.postDelayed(autoHide, if (actions.hasFocus()) OSD_CHIPS_MS else OSD_MS)
    }

    /** Phụ đề né thanh điều khiển khi nó hiện. */
    private fun liftSubtitle(up: Boolean) {
        val lift = if (!up) 0f else {
            val h = bottomBar.height.takeIf { it > 0 }?.toFloat() ?: dp(BOTTOM_BAR_DP)
            -(h - dp(SUBTITLE_KEEP_DP)).coerceAtLeast(0f)
        }
        subtitle.animate().translationY(lift).setStartDelay(0).setDuration(160).start()
    }

    private fun updateOsd() {
        if (!::player.isInitialized || !osdShown) return
        val dur = durationSec()
        val pos = player.currentPosition / 1000.0
        val seeking = seekFromMs >= 0
        val shown = if (seeking) seekTargetSec() else pos
        time.text = PlaybackCodec.formatTime(shown)
        duration.text = if (dur > 0) PlaybackCodec.formatTime(dur) else ""
        if (dur > 0) {
            scrubber.set(
                (pos / dur).toFloat(), (player.bufferedPosition / 1000.0 / dur).toFloat(),
                if (seeking) (shown / dur).toFloat() else -1f,
                if (seeking) "${SeekPolicy.deltaLabel(seekDeltaSec)}   ${PlaybackCodec.formatTime(shown)}" else null,
            )
        } else {
            scrubber.set(0f, 0f, -1f, null)
        }
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60 + cal.get(Calendar.MINUTE)
        clock.text = clockLabel(nowMin)
        val left = dur - shown
        ends.text = if (dur > 0 && left > 60) {
            "Kết thúc lúc " + clockLabel(PlayerPolicy.endsAtMinutes(nowMin, left, player.playbackParameters.speed.toDouble()))
        } else ""
    }

    private fun clockLabel(minutesOfDay: Int) = "%02d:%02d".format(minutesOfDay / 60, minutesOfDay % 60)

    private fun updateHint() {
        hint.text = when {
            menu.visibility == View.VISIBLE -> "▲ ▼  Chọn        OK  Xác nhận        Back  Quay lại"
            actions.hasFocus() -> "◀ ▶  Chọn        OK  Mở        ▲  Quay lại phim"
            // Hết phim mà còn ở lại (hẹn giờ "hết tập này", đã từ chối tập kế): OK không còn là dừng / phát.
            player.playbackState == Player.STATE_ENDED ->
                (if (nextLabel != null) "OK  Tập tiếp theo" else "OK  Thoát") + "        ◀  Tua lại        ▼  Tùy chọn        Back  Thoát"
            else -> "OK  Dừng / Phát        ◀ ▶  Tua        ▼  Tùy chọn        Back  Thoát"
        }
    }

    /** Biểu tượng "đang dừng" đứng giữa màn hình cùng lớp điều khiển. */
    private fun syncPauseIcon() {
        val show = osdShown && isPaused()
        if (show == pauseIconShown) return
        pauseIconShown = show
        stateIcon.animate().cancel()
        if (show) {
            stateIcon.setImageResource(R.drawable.ic_player_pause)
            stateIcon.alpha = 1f
            stateIcon.scaleX = 0.85f
            stateIcon.scaleY = 0.85f
            stateIcon.visibility = View.VISIBLE
            stateIcon.animate().scaleX(1f).scaleY(1f).alpha(1f).setStartDelay(0).setDuration(140).withEndAction(null).start()
        } else {
            stateIcon.visibility = View.GONE
        }
    }

    /** Bấm phát: biểu tượng ▶ lóe lên rồi tan. */
    private fun flashPlay() {
        pauseIconShown = false
        stateIcon.animate().cancel()
        stateIcon.setImageResource(R.drawable.ic_player_play)
        stateIcon.alpha = 1f
        stateIcon.scaleX = 1f
        stateIcon.scaleY = 1f
        stateIcon.visibility = View.VISIBLE
        stateIcon.animate().alpha(0f).scaleX(1.2f).scaleY(1.2f).setStartDelay(160).setDuration(260)
            .withEndAction { stateIcon.visibility = View.GONE }.start()
    }

    private val hideToast = Runnable { toast.visibility = View.GONE }

    private fun showToast(text: String, ms: Long = TOAST_MS) {
        toast.text = text
        toast.visibility = View.VISIBLE
        handler.removeCallbacks(hideToast)
        handler.postDelayed(hideToast, ms)
    }

    private fun applySubtitleScale() {
        subtitle.setTextSize(TypedValue.COMPLEX_UNIT_SP, SUBTITLE_SP * prefs.subtitleScale)
    }

    private fun dp(v: Float) = v * resources.displayMetrics.density

    // ───────────────────────────── Thông số kỹ thuật ─────────────────────────────

    private fun updateStats() {
        if (stats.visibility != View.VISIBLE) return
        val v = player.videoFormat
        val a = player.audioFormat
        val lines = ArrayList<String>(5)
        lines += listOfNotNull(
            v?.let { "${it.width}×${it.height}" },
            contentFps()?.let { "${number(it)} hình/giây" },
            v?.codecs ?: v?.sampleMimeType?.substringAfter('/'),
        ).joinToString(" · ").ifEmpty { "Đang tải video…" }
        decoderName?.let { lines += "Bộ giải mã: $it" }
        lines += listOfNotNull(
            v?.bitrate?.takeIf { it > 0 }?.let { "Luồng ${mbps(it.toLong())}" },
            bandwidthBps.takeIf { it > 0 }?.let { "Mạng ~${mbps(it)}" },
            "Đệm ${player.totalBufferedDuration / 1000} giây",
        ).joinToString(" · ")
        readAhead?.stats()?.let { lines += it }
        player.videoDecoderCounters?.let {
            it.ensureUpdated()
            val total = it.renderedOutputBufferCount + it.droppedBufferCount
            val pct = if (total > 0) 100.0 * it.droppedBufferCount / total else 0.0
            lines += "Khung hình bỏ: ${it.droppedBufferCount} / $total (${"%.2f".format(Locale.US, pct).replace('.', ',')}%)"
        }
        lines += listOfNotNull(
            currentDisplay()?.let { "Màn hình ${number(it.refreshRate)}Hz" },
            a?.let { f ->
                "Âm thanh " + listOfNotNull(f.codecs ?: f.sampleMimeType?.substringAfter('/'), f.channelCount.takeIf { it > 0 }?.let { "$it kênh" }).joinToString(" ")
            },
        ).joinToString(" · ")
        stats.text = lines.joinToString("\n")
    }

    /** 24.0 → "24", 23.976 → "23,98". */
    private fun number(v: Float): String =
        "%.2f".format(Locale.US, v).trimEnd('0').trimEnd('.').replace('.', ',')

    private fun mbps(bitsPerSec: Long): String = "%.1f".format(Locale.US, bitsPerSec / 1_000_000.0).replace('.', ',') + " Mb/giây"

    // ───────────────────────────── Tua ─────────────────────────────

    private fun seekTargetSec(): Double {
        val dur = durationSec()
        val target = seekFromMs / 1000.0 + seekDeltaSec
        return target.coerceIn(0.0, if (dur > 0) (dur - 1).coerceAtLeast(0.0) else Double.MAX_VALUE)
    }

    /**
     * Tua tới [targetMs]. Cho phép bắt vào khung hình chính gần đó theo đúng hướng tua (không bao giờ ngược hướng):
     * hình hiện ra gần như ngay thay vì phải giải mã bù từ khung chính trước đó — khác biệt rõ trên máy yếu.
     */
    private fun seekTo(targetMs: Long, direction: Int) {
        player.setSeekParameters(when {
            direction > 0 -> SEEK_FORWARD
            direction < 0 -> SEEK_BACKWARD
            else -> SEEK_NEAR
        })
        player.seekTo(targetMs.coerceAtLeast(0))
    }

    private val applySeek = Runnable {
        if (seekFromMs < 0) return@Runnable
        val target = seekTargetSec()
        val direction = seekDeltaSec
        seekFromMs = -1
        seekDeltaSec = 0
        seekTo((target * 1000).toLong(), direction)
        updateOsd()
        scheduleHide()
    }

    /** ◀▶: cộng dồn (giữ phím tua nhanh dần), dừng tay ~0,4 giây mới tua thật — thanh tua chạy theo ngay. */
    private fun seekStep(forward: Boolean, repeatCount: Int) {
        if (!player.isCurrentMediaItemSeekable) {
            if (started && repeatCount == 0) showToast("Luồng này không tua được")
            return
        }
        if (seekFromMs < 0) seekFromMs = player.currentPosition
        val step = SeekPolicy.step(repeatCount)
        seekDeltaSec += if (forward) step else -step
        showOsd()
        handler.removeCallbacks(applySeek)
        handler.postDelayed(applySeek, SEEK_FLUSH_MS)
    }

    private fun cancelPendingSeek() {
        handler.removeCallbacks(applySeek)
        seekFromMs = -1
        seekDeltaSec = 0
    }

    /** Phím số 0–9: nhảy tới 0%, 10%… 90% độ dài phim. */
    private fun seekToPercent(digit: Int) {
        val dur = durationSec()
        if (dur <= 0 || !player.isCurrentMediaItemSeekable) return
        cancelPendingSeek()
        val target = dur * digit / 10.0
        seekTo((target * 1000).toLong(), 0)
        showOsd()
        showToast("${digit * 10}% · ${PlaybackCodec.formatTime(target)}")
    }

    private fun skipIntro() {
        cancelPendingSeek()
        seekTo(player.currentPosition + PlayerPolicy.SKIP_INTRO_SEC * 1000L, 1)
        showOsd()
        showToast("Đã bỏ qua ${PlaybackCodec.formatTime(PlayerPolicy.SKIP_INTRO_SEC.toDouble())}")
    }

    private fun restart() {
        cancelPendingSeek()
        seekTo(0, 0)
        play()
        showOsd()
        showToast("Xem lại từ đầu")
    }

    // ───────────────────────────── Hàng nút chức năng ─────────────────────────────

    private fun chips(): List<Chip> {
        val list = ArrayList<Chip>(9)
        if (nextLabel != null) list += Chip("next", "Tập tiếp theo") { playNext() }
        if (started && PlayerPolicy.canSkipIntro(player.currentPosition / 1000.0, durationSec())) {
            list += Chip("intro", "Bỏ qua mở đầu") { skipIntro() }
        }
        val speed = player.playbackParameters.speed.toDouble()
        list += Chip("speed", if (speed == 1.0) "Tốc độ" else "Tốc độ · ${PlayerOptions.rateLabel(speed)}") { openSpeedMenu() }
        if (videoTracks().size > 1 || siteQualities.size > 1) list += Chip("quality", "Chất lượng · ${qualitySummary()}") { openQualityMenu() }
        if (textTracks().isNotEmpty()) list += Chip("subs", "Phụ đề · ${short(currentSubtitleLabel() ?: "Tắt")}") { openSubtitleMenu() }
        if (audioGroups().size > 1) list += Chip("audio", "Âm thanh · ${short(currentAudioLabel())}") { openAudioMenu() }
        list += Chip("aspect", "Khung hình · ${aspect.label}") { cycleAspect() }
        list += Chip("sleep", sleepChipLabel()) { openSleepMenu() }
        list += Chip("more", "Khác") { openMoreMenu() }
        return list
    }

    private fun short(text: String) = if (text.length > 20) text.take(19).trimEnd() + "…" else text

    /** Dựng lại hàng nút khi danh sách nút đổi; chỉ nhãn đổi (vd. "Tốc độ · 1,25×") thì sửa chữ tại chỗ. */
    private fun renderChips() {
        if (!::player.isInitialized) return
        val list = chips()
        chipActions = list.associate { it.key to it.onClick }
        val keys = list.map { it.key }
        if (keys == chipKeys && actions.childCount == list.size) {
            list.forEachIndexed { i, chip ->
                val view = actions.getChildAt(i) as TextView
                if (view.text.toString() != chip.label) view.text = chip.label
            }
            return
        }
        val focused = actions.focusedChild?.tag as? String
        chipKeys = keys
        actions.removeAllViews()
        list.forEach { actions.addView(chipView(it)) }
        if (focused != null) focusChip(focused)
    }

    private fun chipView(chip: Chip): TextView = TextView(this).apply {
        tag = chip.key
        text = chip.label
        maxLines = 1
        setTextColor(getColorStateList(R.color.player_chip_text))
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setBackgroundResource(R.drawable.player_chip_bg)
        val padH = dp(18f).toInt()
        val padV = dp(9f).toInt()
        setPadding(padH, padV, padH, padV)
        isFocusable = true
        isClickable = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginEnd = dp(10f).toInt() }
        setOnClickListener { chipActions[chip.key]?.invoke() }
        setOnFocusChangeListener { v, has ->
            val scale = if (has) 1.06f else 1f
            v.animate().scaleX(scale).scaleY(scale).setStartDelay(0).setDuration(120).start()
            if (has) {
                lastChipKey = chip.key
                actionsScroll.post { actionsScroll.smoothScrollTo(v.left + v.width / 2 - actionsScroll.width / 2, 0) }
            }
        }
    }

    private fun focusChip(key: String?) {
        val target = key?.let { actions.findViewWithTag<View>(it) } ?: actions.getChildAt(0)
        if (target == null) root.requestFocus() else target.requestFocus()
        updateHint()
    }

    /** Vào hàng nút: đứng sẵn ở "Bỏ qua mở đầu" nếu đang có, không thì ở nút đầu tiên. */
    private fun focusChips() {
        showOsd()
        focusChip(lastChipKey ?: "intro".takeIf { it in chipKeys })
        scheduleHide()
    }

    private fun leaveChips() {
        root.requestFocus()
        lastChipKey = null
        actionsScroll.scrollTo(0, 0)
        updateHint()
    }

    private fun moveChip(direction: Int) {
        val count = actions.childCount
        if (count == 0) return
        val index = actions.indexOfChild(actions.focusedChild)
        actions.getChildAt((index + direction).coerceIn(0, count - 1))?.requestFocus()
    }

    // ───────────────────────────── Bảng chọn ─────────────────────────────

    private fun beginMenu(titleText: String, note: String = "", parent: (() -> Unit)? = null) {
        menuLevel = parent
        menuTitle.text = titleText
        menuNote.text = note
        menuItems.removeAllViews()
    }

    private fun addRow(label: String, value: String?, focus: Boolean = false, onClick: () -> Unit) {
        val row = LayoutInflater.from(this).inflate(R.layout.row_smooth_menu, menuItems, false)
        row.findViewById<TextView>(R.id.row_label).text = label
        row.findViewById<TextView>(R.id.row_value).apply {
            text = value.orEmpty()
            visibility = if (value.isNullOrEmpty()) View.GONE else View.VISIBLE
        }
        row.setOnClickListener { onClick() }
        menuItems.addView(row)
        if (focus || menuItems.childCount == 1) row.post { row.requestFocus() }
    }

    private fun showMenu() {
        if (menu.visibility != View.VISIBLE) {
            menuFromChips = actions.hasFocus()
            menu.animate().cancel()
            menu.alpha = 0f
            menu.translationX = dp(36f)
            menu.visibility = View.VISIBLE
            menu.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(140).start()
        }
        showOsd()
    }

    private fun hideMenu(message: String? = null) {
        menu.animate().cancel()
        menu.visibility = View.GONE
        menuLevel = null
        renderChips()
        if (menuFromChips) focusChip(lastChipKey) else root.requestFocus()
        updateHint()
        scheduleHide()
        if (message != null) showToast(message)
    }

    private fun menuBack() {
        menuLevel?.invoke() ?: hideMenu()
    }

    /** Dòng tiêu đề nhỏ ngăn hai nhóm trong bảng (không nhận focus, ▲▼ nhảy qua). */
    private fun addHeader(text: String) {
        menuItems.addView(
            TextView(this).apply {
                this.text = text
                setTextColor(getColor(R.color.text_dim))
                setTextSize(TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_caption))
                setPadding(dp(20f).toInt(), dp(18f).toInt(), dp(16f).toInt(), dp(6f).toInt())
            },
        )
    }

    private fun moveMenu(direction: Int) {
        val count = menuItems.childCount
        if (count == 0) return
        val index = menuItems.indexOfChild(menuItems.focusedChild)
        if (index < 0) {
            menuItems.getChildAt(0).requestFocus()
            return
        }
        var next = index + direction
        while (next in 0 until count && !menuItems.getChildAt(next).isFocusable) next += direction
        if (next in 0 until count) menuItems.getChildAt(next).requestFocus()
    }

    private fun openSpeedMenu() {
        beginMenu("Tốc độ phát", "Giữ nguyên khi sang tập sau")
        val now = PlayerOptions.nearestRate(player.playbackParameters.speed.toDouble())
        PlayerOptions.RATES.forEach { rate ->
            addRow(PlayerOptions.rateLabel(rate), if (rate == now) CHECK else null, focus = rate == now) {
                sessionSpeed = rate.toFloat()
                player.playbackParameters = PlaybackParameters(sessionSpeed)
                hideMenu("Tốc độ: ${PlayerOptions.rateLabel(rate)}")
            }
        }
        showMenu()
    }

    private fun videoAuto() = !player.trackSelectionParameters.overrides.keys.any { it.type == C.TRACK_TYPE_VIDEO }

    private fun qualitySummary(): String {
        val current = player.videoFormat?.height?.takeIf { it > 0 }?.let { "${it}p" }
        // Trang có nút chất lượng riêng: tên nút đang dùng ("4K"); không rõ nút nào thì độ phân giải thật đang phát.
        if (siteQualities.size > 1) return siteQualities.getOrNull(siteQualityActive) ?: current ?: "Chọn"
        return if (videoAuto()) "Tự động" + (current?.let { " ($it)" } ?: "") else current ?: "—"
    }

    private fun openQualityMenu() {
        val tracks = videoTracks().sortedByDescending { it.second.height }
        val bySite = siteQualities.size > 1
        if (bySite) {
            // Các nút chất lượng của chính trang (thường nằm dưới trình phát, phải kéo xuống mới bấm được): chọn ở đây,
            // trang đổi nguồn rồi phim mở lại đúng chỗ đang xem.
            beginMenu("Chất lượng", "Các mức của trang · app nhớ mức bạn chọn cho những tập sau")
            val height = player.videoFormat?.height?.takeIf { it > 0 }
            siteQualities.forEachIndexed { index, label ->
                val chosen = index == siteQualityActive
                // Mức đang xem: kèm độ phân giải thật khi tên nút không nói rõ ("HD ✓ 720p").
                val real = height?.takeIf { chosen && it.toString() !in label }?.let { "  ${it}p" }.orEmpty()
                addRow(label, if (chosen) CHECK + real else null, focus = chosen) {
                    if (chosen) hideMenu() else finishWith(SmoothResult.QUALITY, quality = label)
                }
            }
            if (tracks.size > 1) addHeader("Độ phân giải trong mức đang xem")
        } else {
            beginMenu("Chất lượng", "Tự động: đổi theo tốc độ mạng")
        }
        if (tracks.size > 1) {
            val auto = videoAuto()
            addRow("Tự động", if (auto) CHECK else null, focus = auto && !bySite) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build()
                hideMenu("Chất lượng: tự động")
            }
            val playing = player.videoFormat
            tracks.forEach { (override, format) ->
                val chosen = !auto && playing != null && playing.height == format.height
                addRow(qualityLabel(format), if (chosen) CHECK else null, focus = chosen && !bySite) {
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .setOverrideForType(override).build()
                    hideMenu("Chất lượng: ${qualityLabel(format)}")
                }
            }
        }
        showMenu()
    }

    private fun openSubtitleMenu() {
        beginMenu("Phụ đề")
        val current = currentSubtitleLabel()
        addRow("Tắt", if (current == null) CHECK else null, focus = current == null) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            subtitle.visibility = View.GONE
            hideMenu("Đã tắt phụ đề")
        }
        textTracks().forEach { (override, format) ->
            val label = subtitleLabel(format)
            addRow(label, if (label == current) CHECK else null, focus = label == current) {
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false).setOverrideForType(override).build()
                hideMenu("Phụ đề: $label")
            }
        }
        addRow("Cỡ chữ phụ đề", subtitleSizeLabel()) { openSubtitleSizeMenu(::openSubtitleMenu) }
        showMenu()
    }

    private fun subtitleSizeLabel(): String =
        SUBTITLE_SIZES.minBy { kotlin.math.abs(it.first - prefs.subtitleScale) }.second

    private fun openSubtitleSizeMenu(parent: () -> Unit) {
        beginMenu("Cỡ chữ phụ đề", parent = parent)
        val now = subtitleSizeLabel()
        SUBTITLE_SIZES.forEach { (scale, label) ->
            addRow(label, if (label == now) CHECK else null, focus = label == now) {
                prefs.subtitleScale = scale
                applySubtitleScale()
                hideMenu("Cỡ chữ phụ đề: $label")
            }
        }
        showMenu()
    }

    private fun openAudioMenu() {
        beginMenu("Âm thanh")
        audioGroups().forEachIndexed { index, group ->
            val label = audioLabel(group, index)
            addRow(label, if (group.isSelected) CHECK else null, focus = group.isSelected) {
                val supported = (0 until group.length).filter { group.isTrackSupported(it) }
                player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, supported)).build()
                hideMenu("Âm thanh: $label")
            }
        }
        addRow("Tăng âm lượng", boostLabel()) { openBoostMenu(::openAudioMenu) }
        showMenu()
    }

    private fun boostLabel(): String = BOOSTS.minBy { kotlin.math.abs(it.first - prefs.boostMb) }.second

    private fun openBoostMenu(parent: () -> Unit) {
        beginMenu("Tăng âm lượng", "Cho loa nhỏ: tiếng to hơn mức 100% của TV", parent)
        val now = boostLabel()
        BOOSTS.forEach { (gain, label) ->
            addRow(label, if (label == now) CHECK else null, focus = label == now) {
                prefs.boostMb = gain
                val ok = applyBoost()
                hideMenu(if (ok || gain == 0) "Tăng âm lượng: $label" else "Thiết bị này không hỗ trợ tăng âm lượng")
            }
        }
        showMenu()
    }

    private fun openSleepMenu() {
        beginMenu("Hẹn giờ tắt", "Hết giờ phim tự dừng, màn hình được phép nghỉ")
        val remaining = sleepRemainingMs()
        val off = remaining == null && !sleepAtEnd
        addRow("Không hẹn giờ", if (off) CHECK else null, focus = off) { setSleep(0, false) }
        PlayerPolicy.SLEEP_MINUTES.forEach { minutes -> addRow("$minutes phút", null) { setSleep(minutes, false) } }
        addRow("Hết tập này", if (sleepAtEnd) CHECK else null, focus = sleepAtEnd) { setSleep(0, true) }
        showMenu()
    }

    private fun setSleep(minutes: Int, atEnd: Boolean) {
        sleepDeadlineMs = if (minutes > 0) SystemClock.elapsedRealtime() + minutes * 60_000L else 0L
        sleepAtEnd = atEnd
        sleepWarnDismissed = false
        hideMenu(when {
            minutes > 0 -> "Hẹn giờ: phim dừng sau $minutes phút"
            atEnd -> "Hẹn giờ: phim dừng khi hết tập này"
            else -> "Đã tắt hẹn giờ"
        })
    }

    private fun sleepRemainingMs(): Long? = sleepDeadlineMs.takeIf { it > 0 }?.let { it - SystemClock.elapsedRealtime() }

    private fun sleepChipLabel(): String {
        val remaining = sleepRemainingMs()
        return when {
            remaining != null -> "Hẹn giờ · ${PlayerPolicy.sleepLabel(remaining)}"
            sleepAtEnd -> "Hẹn giờ · hết tập này"
            else -> "Hẹn giờ"
        }
    }

    private fun checkSleep() {
        val remaining = sleepRemainingMs() ?: return
        if (remaining > 0) return
        sleepDeadlineMs = 0
        sleepWarnDismissed = false
        if (player.playWhenReady) pause()
        releaseScreenNow()
        showOsd()
        showToast("Hết giờ hẹn · phim đã dừng")
    }

    private fun openMoreMenu(focus: Int = 0) {
        beginMenu("Khác", "Khớp tần số quét có thể làm màn hình chớp đen 1–2 giây")
        addRow("Cỡ chữ phụ đề", subtitleSizeLabel(), focus == 0) { openSubtitleSizeMenu { openMoreMenu(0) } }
        addRow("Tăng âm lượng", boostLabel(), focus == 1) { openBoostMenu { openMoreMenu(1) } }
        addRow("Khớp tần số quét với phim", onOff(prefs.matchFrameRate), focus == 2) {
            val on = !prefs.matchFrameRate
            prefs.matchFrameRate = on
            modeMatched = false
            if (on) maybeMatchFrameRate() else window.attributes = window.attributes.also { it.preferredDisplayModeId = 0 }
            openMoreMenu(2)
        }
        addRow("Thông số kỹ thuật", onOff(prefs.stats), focus == 3) {
            val on = !prefs.stats
            prefs.stats = on
            stats.visibility = if (on) View.VISIBLE else View.GONE
            updateStats()
            openMoreMenu(3)
        }
        addRow("Xem lại từ đầu", null, focus == 4) {
            hideMenu()
            restart()
        }
        addRow("Dùng trình phát của trang", "nếu hình / tiếng lỗi", focus == 5) { finishWith(SmoothResult.USE_WEB) }
        showMenu()
    }

    private fun onOff(on: Boolean) = if (on) "Bật" else "Tắt"

    // ───────────────────────────── Luồng hình / tiếng / phụ đề ─────────────────────────────

    private fun tracksOf(type: Int): List<Pair<TrackSelectionOverride, Format>> =
        player.currentTracks.groups.filter { it.type == type }.flatMap { group ->
            (0 until group.length).filter { group.isTrackSupported(it) }
                .map { TrackSelectionOverride(group.mediaTrackGroup, it) to group.getTrackFormat(it) }
        }

    private fun videoTracks() = tracksOf(C.TRACK_TYPE_VIDEO).distinctBy { it.second.height }

    private fun textTracks() = tracksOf(C.TRACK_TYPE_TEXT)

    private fun audioGroups(): List<Tracks.Group> =
        player.currentTracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO && it.isSupported }

    private fun qualityLabel(f: Format) = if (f.height > 0) "${f.height}p" else "${f.bitrate / 1000} kbps"

    private fun subtitleLabel(f: Format) = f.label ?: languageName(f.language) ?: "Phụ đề"

    private fun currentSubtitleLabel(): String? =
        player.currentTracks.groups.firstOrNull { it.type == C.TRACK_TYPE_TEXT && it.isSelected }?.let { group ->
            (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { subtitleLabel(group.getTrackFormat(it)) }
        }

    private fun audioLabel(group: Tracks.Group, index: Int): String {
        val f = group.getTrackFormat(0)
        // Nhãn do công cụ đóng gói tự đặt ("audio_2", "Track 1") không nói lên gì → dùng tên ngôn ngữ.
        val name = f.label?.takeUnless { GENERIC_TRACK_LABEL.matches(it) } ?: languageName(f.language)
            ?: f.label ?: "Âm thanh ${index + 1}"
        val channels = when (f.channelCount) {
            1 -> "mono"
            2 -> "stereo"
            6 -> "5.1"
            8 -> "7.1"
            else -> null
        }
        return listOfNotNull(name, channels).joinToString(" · ")
    }

    private fun currentAudioLabel(): String {
        val groups = audioGroups()
        val index = groups.indexOfFirst { it.isSelected }
        return if (index < 0) "—" else audioLabel(groups[index], index)
    }

    /** "vi" → "Tiếng Việt", "en" → "Tiếng Anh". */
    private fun languageName(code: String?): String? {
        if (code.isNullOrBlank() || code == "und") return null
        val name = Locale.forLanguageTag(code).getDisplayLanguage(VIETNAMESE)
        return name.takeIf { it.isNotBlank() && it != code }?.replaceFirstChar { it.titlecase(VIETNAMESE) }
    }

    /** Phụ đề trang đang bật → chọn sẵn (cờ DEFAULT); các phụ đề khác chọn được ở nút Phụ đề. */
    private fun subtitleConfig(sub: SmoothSubtitle): MediaItem.SubtitleConfiguration =
        MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.url))
            .setMimeType(if (sub.isSrt) MimeTypes.APPLICATION_SUBRIP else MimeTypes.TEXT_VTT)
            .setLabel(sub.label)
            .setLanguage(sub.language)
            .setSelectionFlags(if (sub.on) C.SELECTION_FLAG_DEFAULT else 0)
            .build()

    /** Phím CC trên remote: bật / tắt phụ đề nhanh. */
    private fun toggleSubtitles() {
        if (textTracks().isEmpty()) {
            showToast("Phim này không có phụ đề rời")
            return
        }
        val off = currentSubtitleLabel() == null
        val params = player.trackSelectionParameters.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, !off)
        if (off && player.trackSelectionParameters.overrides.keys.none { it.type == C.TRACK_TYPE_TEXT }) {
            // Trang không bật sẵn bản nào (và chưa từng chọn) → lấy bản tiếng Việt nếu có, không thì bản đầu tiên.
            val tracks = textTracks()
            params.setOverrideForType((tracks.firstOrNull { it.second.language?.startsWith("vi") == true } ?: tracks.first()).first)
        }
        player.trackSelectionParameters = params.build()
        if (!off) subtitle.visibility = View.GONE
        showToast(if (off) "Đã bật phụ đề" else "Đã tắt phụ đề")
        renderChips()
    }

    // ───────────────────────────── Thẻ nhắc ─────────────────────────────

    /** Một thẻ ở góc phải: tập tiếp theo (gần cuối phim), sắp hết giờ hẹn, hoặc "Bạn vẫn đang xem chứ?". */
    private fun updateCard(pos: Double, dur: Double) {
        val sleepLeft = sleepRemainingMs()
        val label = nextLabel
        val kind = when {
            stillAsking -> CardKind.STILL
            sleepLeft != null && sleepLeft <= SLEEP_WARN_MS && !sleepWarnDismissed -> CardKind.SLEEP
            label != null && !nextDismissed && NextEpisodePolicy.isCardDue(pos, dur) -> CardKind.NEXT
            else -> CardKind.NONE
        }
        when (kind) {
            CardKind.NEXT -> {
                cardKicker.text = "TẬP TIẾP THEO"
                cardTitle.text = label
                val auto = autoNext && !sleepAtEnd && player.playbackState != Player.STATE_ENDED
                cardHint.text = if (auto) "Tự chuyển khi hết phim · OK: xem ngay · Back: ẩn" else "OK: xem ngay · Back: ẩn"
            }
            CardKind.SLEEP -> {
                cardKicker.text = "HẸN GIỜ TẮT"
                cardTitle.text = "Phim dừng sau ${((sleepLeft ?: 0) / 1000).coerceAtLeast(1)} giây"
                cardHint.text = "OK: xem thêm $SLEEP_EXTEND_MIN phút · Back: ẩn"
            }
            CardKind.STILL -> {
                cardKicker.text = "BẠN VẪN ĐANG XEM CHỨ?"
                cardTitle.text = label ?: "Tập tiếp theo"
                cardHint.text = "OK: xem tiếp · Back: ở lại tập này"
            }
            CardKind.NONE -> Unit
        }
        if (kind == shownCard) return
        val wasShown = shownCard != CardKind.NONE
        shownCard = kind
        card.animate().cancel()
        if (kind == CardKind.NONE) {
            card.visibility = View.GONE
        } else if (!wasShown) {
            card.alpha = 0f
            card.translationX = dp(24f)
            card.visibility = View.VISIBLE
            card.animate().alpha(1f).translationX(0f).setStartDelay(0).setDuration(200).start()
        }
    }

    private fun refreshCard() = updateCard(player.currentPosition / 1000.0, durationSec())

    private fun onCardOk() {
        when (shownCard) {
            CardKind.NEXT -> playNext()
            CardKind.STILL -> {
                stillAsking = false
                playNext()
            }
            CardKind.SLEEP -> {
                sleepDeadlineMs = SystemClock.elapsedRealtime() + SLEEP_EXTEND_MIN * 60_000L
                sleepWarnDismissed = false
                refreshCard()
                renderChips()
                showToast("Hẹn giờ: xem thêm $SLEEP_EXTEND_MIN phút")
            }
            CardKind.NONE -> Unit
        }
    }

    private fun dismissCard() {
        when (shownCard) {
            CardKind.NEXT -> nextDismissed = true
            CardKind.SLEEP -> sleepWarnDismissed = true
            CardKind.STILL -> {
                stillAsking = false
                nextDismissed = true
                showOsd()
            }
            CardKind.NONE -> Unit
        }
        refreshCard()
    }

    // ───────────────────────────── Phím ─────────────────────────────

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (!::player.isInitialized || finishing) return super.dispatchKeyEvent(event)
        val code = event.keyCode
        val isBack = code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE
        if (event.action == KeyEvent.ACTION_UP) {
            if (isBack) { // xử lý khi nhả phím (tránh lọt phím Back xuống trang phía sau)
                if (backDown) {
                    backDown = false
                    onBack()
                }
                return true
            }
            return if (swallowUp.remove(code)) true else super.dispatchKeyEvent(event)
        }
        if (event.action != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(event)
        idleAutoAdvances = 0 // có người đang cầm remote
        if (isBack) {
            backDown = true
            return true
        }
        // Phím vừa đổi chế độ (mở bảng, vào / rời hàng nút) mà còn giữ → không tính tiếp sang chế độ mới.
        if (event.repeatCount == 0) modeKey = 0 else if (code == modeKey) return true
        val first = event.repeatCount == 0

        if (menu.visibility == View.VISIBLE) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_UP -> moveMenu(-1)
                KeyEvent.KEYCODE_DPAD_DOWN -> moveMenu(1)
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MENU -> if (first) {
                    modeKey = code
                    menuBack()
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> Unit
                else -> {
                    if (isOk(code) && menuItems.focusedChild == null) menuItems.getChildAt(0)?.requestFocus()
                    return super.dispatchKeyEvent(event) // OK trên một dòng: bấm như nút thường
                }
            }
            swallowUp += code
            return true
        }

        if (actions.hasFocus()) {
            when (code) {
                KeyEvent.KEYCODE_DPAD_LEFT -> moveChip(-1)
                KeyEvent.KEYCODE_DPAD_RIGHT -> moveChip(1)
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_MENU -> if (first) {
                    modeKey = code
                    leaveChips()
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> Unit
                else -> when {
                    isOk(code) -> if (first) {
                        modeKey = code
                        actions.focusedChild?.performClick()
                    }
                    !onMediaKey(event) -> return super.dispatchKeyEvent(event)
                }
            }
            scheduleHide()
            swallowUp += code
            return true
        }

        if (shownCard != CardKind.NONE && isOk(code)) {
            if (first) onCardOk()
            swallowUp += code
            return true
        }
        when (code) {
            KeyEvent.KEYCODE_DPAD_RIGHT -> seekStep(true, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_LEFT -> seekStep(false, event.repeatCount)
            KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU, KeyEvent.KEYCODE_SETTINGS -> if (first) {
                modeKey = code
                focusChips()
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_INFO -> if (first) {
                if (osdShown && seekFromMs < 0) hideOsd() else showOsd()
            }
            else -> when {
                isOk(code) -> if (first) togglePlay()
                !onMediaKey(event) -> return super.dispatchKeyEvent(event)
            }
        }
        swallowUp += code
        return true
    }

    private fun isOk(code: Int) = code == KeyEvent.KEYCODE_DPAD_CENTER || code == KeyEvent.KEYCODE_ENTER ||
        code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_BUTTON_A || code == KeyEvent.KEYCODE_SPACE

    /** Các phím media của remote / bàn phím — dùng được ở mọi chế độ (trừ khi đang mở bảng). */
    private fun onMediaKey(event: KeyEvent): Boolean {
        val first = event.repeatCount == 0
        when (val code = event.keyCode) {
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> if (first) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PLAY -> if (first && !player.playWhenReady) togglePlay()
            KeyEvent.KEYCODE_MEDIA_PAUSE -> if (first && (player.playWhenReady || startGate)) {
                pause()
                showOsd()
            }
            KeyEvent.KEYCODE_MEDIA_STOP -> if (first) finishWith(SmoothResult.BACK)
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD, KeyEvent.KEYCODE_MEDIA_SKIP_FORWARD, KeyEvent.KEYCODE_MEDIA_STEP_FORWARD ->
                seekStep(true, event.repeatCount)
            KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_SKIP_BACKWARD, KeyEvent.KEYCODE_MEDIA_STEP_BACKWARD ->
                seekStep(false, event.repeatCount)
            KeyEvent.KEYCODE_MEDIA_NEXT -> if (first) playNext()
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> if (first) restart()
            KeyEvent.KEYCODE_CAPTIONS -> if (first) toggleSubtitles()
            KeyEvent.KEYCODE_TV_ZOOM_MODE -> if (first) cycleAspect()
            in KeyEvent.KEYCODE_0..KeyEvent.KEYCODE_9 -> if (first) seekToPercent(code - KeyEvent.KEYCODE_0)
            in KeyEvent.KEYCODE_NUMPAD_0..KeyEvent.KEYCODE_NUMPAD_9 -> if (first) seekToPercent(code - KeyEvent.KEYCODE_NUMPAD_0)
            else -> return false
        }
        return true
    }

    private fun onBack() {
        when {
            menu.visibility == View.VISIBLE -> menuBack()
            actions.hasFocus() -> { // rời hàng nút, về lại phim
                leaveChips()
                if (isPaused()) scheduleHide() else hideOsd()
            }
            shownCard != CardKind.NONE -> dismissCard()
            else -> finishWith(SmoothResult.BACK)
        }
    }

    private fun togglePlay() {
        if (player.playbackState == Player.STATE_ENDED) { // hết phim mà còn ở lại (hẹn giờ / đã ẩn thẻ tập kế)
            playNext()
            return
        }
        if (startGate || !player.playWhenReady) { // đang chờ đệm mà bấm OK = muốn xem ngay
            play()
            flashPlay()
        } else {
            pause()
        }
        showOsd()
    }

    // ───────────────────────────── Kết thúc ─────────────────────────────

    private fun finishWith(code: Int, error: String? = null, auto: Boolean = false, quality: String? = null) {
        if (finishing) return
        finishing = true
        if (!auto) idleAutoAdvances = 0
        handler.removeCallbacksAndMessages(null)
        val dur = durationSec()
        val pos = if (seekFromMs >= 0) seekTargetSec() else player.currentPosition / 1000.0
        host?.onSmoothPosition(pos, dur, true)
        setResult(
            RESULT_OK,
            Intent().putExtra(EXTRA_RESULT, code).putExtra(EXTRA_POSITION_SEC, pos)
                .putExtra(EXTRA_DURATION_SEC, dur).putExtra(EXTRA_ERROR, error).putExtra(EXTRA_STARTED, started)
                .putExtra(EXTRA_NEXT_DISMISSED, nextDismissed).putExtra(EXTRA_QUALITY, quality),
        )
        // Trả bộ giải mã và bộ đệm ngay (không đợi onDestroy): trang web phía sau / tập kế cần chúng liền.
        releasePlayer()
        finish()
    }

    private fun releasePlayer() {
        if (released || !::player.isInitialized) return
        released = true
        releaseEnhancer()
        // Trước player.release(): luồng tải của ExoPlayer đang chờ dữ liệu từ bộ tải trước được đánh thức ngay.
        readAhead?.release()
        readAhead = null
        player.release()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) { // hộp thoại hệ thống / trợ lý giọng nói chen vào: lần nhả phím sẽ không tới đây nữa
            swallowUp.clear()
            backDown = false
        }
    }

    override fun onStop() {
        super.onStop()
        // Bấm Home / TV tắt màn hình: dừng phim, quay lại vẫn xem tiếp.
        if (!finishing && ::player.isInitialized) pause()
    }

    override fun onDestroy() {
        // Tập kế có thể đã mở trình phát mới trước khi activity này hủy xong → chỉ gỡ đường nhận của chính mình.
        if (qualitySink === qualityListener) qualitySink = null
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "Phim275Smooth"
        private const val EXTRA_HLS = "phim275.smooth.hls"
        private const val EXTRA_REFERER = "phim275.smooth.referer"
        private const val EXTRA_ORIGIN = "phim275.smooth.origin"
        private const val EXTRA_UA = "phim275.smooth.ua"
        private const val EXTRA_START_SEC = "phim275.smooth.start"
        private const val EXTRA_TITLE = "phim275.smooth.title"
        private const val EXTRA_SUBTITLE = "phim275.smooth.subtitle"
        private const val EXTRA_NEXT_LABEL = "phim275.smooth.next"
        private const val EXTRA_AUTO_NEXT = "phim275.smooth.autoNext"
        const val EXTRA_RESULT = "phim275.smooth.result"
        const val EXTRA_POSITION_SEC = "phim275.smooth.position"
        const val EXTRA_DURATION_SEC = "phim275.smooth.duration"
        const val EXTRA_ERROR = "phim275.smooth.error"
        /** Đã hiện được khung hình nào chưa — lỗi trước khi có hình mới coi là "trang này không phát được". */
        const val EXTRA_STARTED = "phim275.smooth.started"
        /** Người xem đã ẩn thẻ "Tập tiếp theo" (Back) → về trang cũng không tự chuyển tập. */
        const val EXTRA_NEXT_DISMISSED = "phim275.smooth.nextDismissed"
        /** Nút chất lượng của trang người xem vừa chọn (kết quả [SmoothResult.QUALITY]). */
        const val EXTRA_QUALITY = "phim275.smooth.quality"

        private const val DEFAULT_UA = "Mozilla/5.0 (Android 14; Mobile; rv:159.0) Gecko/159.0 Firefox/159.0"
        private const val NETWORK_TIMEOUT_MS = 15_000
        private const val INITIAL_BITRATE = 6_000_000L
        private const val OSD_MS = 4_000L
        private const val OSD_CHIPS_MS = 9_000L
        private const val TICK_MS = 500L
        private const val TOAST_MS = 2_500L
        private const val SEEK_FLUSH_MS = 400L
        private const val SUBTITLE_SP = 26f
        private const val SUBTITLE_KEEP_DP = 96f
        private const val BOTTOM_BAR_DP = 214f
        private const val HEARTBEAT_MS = 1_000L
        private const val REPORT_MS = 10_000L
        private const val STABLE_MS = 8_000L
        private const val STATS_MS = 30_000L
        private const val FPS_WINDOW_MS = 6_000L
        private const val MAX_GATE_MS = 8_000L
        private const val GATE_POLL_MS = 250L
        private const val RETRY_RESET_MS = 30_000L
        private const val STALL_MS = 7_000L
        private const val STALL_BUFFER_MS = 4_000L
        /** Vừa tua xong: vài giây đệm lại là chuyện thường, không tính là đứng hình. */
        private const val SEEK_SETTLE_MS = 2_500L
        private const val STALL_NOTE_MS = 3_000L
        private const val THROTTLE_NOTE_WINDOW_MS = 30_000L
        private const val STALL_TOAST_MS = 4_000L
        private const val STALL_HINT_TOAST_MS = 7_000L
        private const val SCREEN_RELEASE_MS = 5 * 60_000L
        private const val SLEEP_WARN_MS = 60_000L
        private const val SLEEP_EXTEND_MIN = 30
        private const val CHECK = "✓"

        private val VIETNAMESE: Locale = Locale.forLanguageTag("vi")
        private val GENERIC_TRACK_LABEL = Regex("(?i)(audio|track|stream|sound|a)[ _-]?\\d*")
        private val SUBTITLE_SIZES = listOf(0.8f to "Nhỏ", 1f to "Vừa", 1.25f to "Lớn", 1.5f to "Rất lớn")
        private val BOOSTS = listOf(0 to "Tắt", 600 to "Vừa (+6 dB)", 1_200 to "Mạnh (+12 dB)")

        /** Bắt vào khung hình chính trong vòng vài giây theo đúng hướng tua. */
        private const val SEEK_SNAP_US = 4_000_000L
        private val SEEK_FORWARD = SeekParameters(0, SEEK_SNAP_US)
        private val SEEK_BACKWARD = SeekParameters(SEEK_SNAP_US, 0)
        private val SEEK_NEAR = SeekParameters(SEEK_SNAP_US / 2, SEEK_SNAP_US / 2)

        /** App nhận vị trí xem định kỳ và biết khi nào phim chạy ổn (để giải phóng trang web phía sau). */
        interface Host {
            fun onSmoothPosition(positionSec: Double, durationSec: Double, flush: Boolean)
            fun onSmoothStable()
        }

        var host: Host? = null

        // Giữ qua các tập trong một buổi xem (trình phát mở lại cho mỗi tập):
        /** Tốc độ phát người xem đã chọn. */
        private var sessionSpeed = 1f
        /** Hẹn giờ tắt: mốc [SystemClock.elapsedRealtime] phim sẽ dừng (0 = không hẹn) / dừng khi hết tập đang xem. */
        private var sleepDeadlineMs = 0L
        private var sleepAtEnd = false
        /** Số tập liên tiếp đã tự chuyển mà không ai bấm remote → tới ngưỡng thì hỏi "Bạn vẫn đang xem chứ?". */
        private var idleAutoAdvances = 0

        /** Playlist đã chép chuyển sang activity qua bộ nhớ (có thể vài trăm KB — quá lớn cho Intent). */
        private var pendingPlaylists: Map<String, String> = emptyMap()
        private var pendingSubtitles: List<SmoothSubtitle> = emptyList()
        private var pendingCookies: Map<String, String> = emptyMap()

        private fun takePlaylistCopies(): MutableMap<String, ByteArray> {
            val copies = pendingPlaylists.mapValues { it.value.toByteArray() }.toMutableMap()
            pendingPlaylists = emptyMap()
            Log.i(TAG, "Playlist đã chép: ${copies.size}")
            return copies
        }

        // Nút chất lượng của trang: app hỏi trang song song với việc mở trình phát (quét trang mất vài chục ms trên máy
        // yếu — không để việc đó làm chậm lúc mở), câu trả lời tới trước hay sau onCreate đều nhận được.
        private var qualitySink: ((List<String>, Int) -> Unit)? = null
        private var pendingQualities: Pair<List<String>, Int>? = null

        /** [labels] = nhãn các nút chất lượng của trang theo thứ tự trên trang, [active] = nút đang dùng (-1 = không rõ). */
        fun offerQualities(labels: List<String>, active: Int) {
            val sink = qualitySink
            if (sink != null) sink(labels, active) else pendingQualities = labels to active
        }

        /** [title] = tên phim đã làm gọn, [subtitle] = dòng phụ ("Tập 5 · cobephim.my"). */
        fun intent(
            context: Context, stream: SmoothStream, title: String?, subtitle: String?, userAgent: String?,
            nextLabel: String?, autoNext: Boolean,
        ): Intent =
            Intent(context, SmoothPlayerActivity::class.java).also {
                pendingPlaylists = stream.playlists
                pendingSubtitles = stream.subtitles
                pendingCookies = stream.cookies
                pendingQualities = null // của lần mở trước
            }
                .setData(Uri.parse(stream.url))
                .putExtra(EXTRA_HLS, stream.isHls)
                .putExtra(EXTRA_REFERER, stream.referer)
                .putExtra(EXTRA_ORIGIN, stream.origin)
                .putExtra(EXTRA_UA, stream.userAgent ?: userAgent)
                .putExtra(EXTRA_START_SEC, stream.positionSec)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_SUBTITLE, subtitle)
                .putExtra(EXTRA_NEXT_LABEL, nextLabel)
                .putExtra(EXTRA_AUTO_NEXT, autoNext)
    }
}
