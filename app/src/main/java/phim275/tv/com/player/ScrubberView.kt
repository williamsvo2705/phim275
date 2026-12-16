package phim275.tv.com.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import phim275.tv.com.R

/**
 * Thanh tua của trình phát mượt: phần đã đệm, phần đã xem, nút kéo; khi đang tua (giữ ◀▶) hiện thêm bong bóng
 * thời gian đích ngay trên nút kéo. Chỉ vẽ lại khi số liệu đổi.
 */
class ScrubberView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {
    private val density = resources.displayMetrics.density
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x47FFFFFF }
    private val bufferedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x70FFFFFF }
    private val playedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.accent) }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val markPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB3FFFFFF.toInt() }
    private val bubblePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF0B0E13.toInt()
        textSize = 15f * resources.displayMetrics.scaledDensity
        typeface = Typeface.DEFAULT_BOLD
        textAlign = Paint.Align.CENTER
    }
    private val rect = RectF()

    private var position = 0f
    private var buffered = 0f
    private var seek = -1f
    private var bubble: String? = null

    /** Mọi giá trị là tỉ lệ 0..1 của độ dài phim; [seek] < 0 = không đang tua. */
    fun set(position: Float, buffered: Float, seek: Float, bubble: String?) {
        val p = position.coerceIn(0f, 1f)
        val b = buffered.coerceIn(0f, 1f)
        val s = if (seek < 0f) -1f else seek.coerceIn(0f, 1f)
        if (p == this.position && b == this.buffered && s == this.seek && bubble == this.bubble) return
        this.position = p
        this.buffered = b
        this.seek = s
        this.bubble = bubble
        invalidate()
    }

    private fun dp(v: Float) = v * density

    override fun onDraw(canvas: Canvas) {
        val seeking = seek >= 0f
        val pad = dp(11f)
        val left = pad
        val right = width - pad
        val w = right - left
        if (w <= 0f) return
        val cy = height - dp(11f)
        val half = dp(if (seeking) 3.5f else 2.5f)
        val shown = if (seeking) seek else position

        rect.set(left, cy - half, right, cy + half)
        canvas.drawRoundRect(rect, half, half, trackPaint)
        if (buffered > 0f) {
            rect.set(left, cy - half, left + w * buffered, cy + half)
            canvas.drawRoundRect(rect, half, half, bufferedPaint)
        }
        rect.set(left, cy - half, left + w * shown, cy + half)
        canvas.drawRoundRect(rect, half, half, playedPaint)
        // Đang tua: vạch nhỏ đánh dấu chỗ phim đang phát (để biết đã tua đi bao xa).
        if (seeking) {
            val px = left + w * position
            rect.set(px - dp(1.5f), cy - dp(7f), px + dp(1.5f), cy + dp(7f))
            canvas.drawRoundRect(rect, dp(1.5f), dp(1.5f), markPaint)
        }
        val x = left + w * shown
        canvas.drawCircle(x, cy, dp(if (seeking) 10f else 7f), thumbPaint)

        val text = bubble ?: return
        val tw = textPaint.measureText(text) + dp(22f)
        val bh = dp(28f)
        val bx = x.coerceIn(tw / 2f, width - tw / 2f)
        val bottom = cy - dp(15f)
        rect.set(bx - tw / 2f, bottom - bh, bx + tw / 2f, bottom)
        canvas.drawRoundRect(rect, dp(8f), dp(8f), bubblePaint)
        val fm = textPaint.fontMetrics
        canvas.drawText(text, bx, rect.centerY() - (fm.ascent + fm.descent) / 2f, textPaint)
    }
}
