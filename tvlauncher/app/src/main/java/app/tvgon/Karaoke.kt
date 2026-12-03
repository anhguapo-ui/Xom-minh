package app.tvgon

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.drawable.Drawable

/** Ảnh bìa cho ô Karaoke: nền tím hồng, chiếc micro và nốt nhạc. Vẽ bằng code, không cần ảnh. */
class KaraokeDrawable : Drawable() {
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        isFakeBoldText = true
        textAlign = Paint.Align.CENTER
    }

    override fun draw(canvas: Canvas) {
        val b = bounds
        val w = b.width().toFloat()
        val h = b.height().toFloat()
        bg.shader = LinearGradient(b.left.toFloat(), b.top.toFloat(), b.right.toFloat(), b.bottom.toFloat(),
            0xFF7C3AED.toInt(), 0xFFEC4899.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(b, bg)
        val s = minOf(w, h)
        val cx = b.left + w * 0.5f
        val top = b.top + h * 0.16f
        // Đầu micro.
        val headR = s * 0.15f
        canvas.drawCircle(cx, top + headR, headR, fill)
        // Thân micro.
        stroke.strokeWidth = s * 0.09f
        canvas.drawLine(cx, top + headR * 2f, cx, top + headR * 2f + s * 0.28f, stroke)
        // Vòng cung dưới đầu micro.
        stroke.strokeWidth = s * 0.035f
        val arc = RectF(cx - headR * 1.55f, top - headR * 0.1f, cx + headR * 1.55f, top + headR * 2.6f)
        canvas.drawArc(arc, 20f, 140f, false, stroke)
        // Nốt nhạc nhỏ hai bên.
        fill.alpha = 210
        note(canvas, b.left + w * 0.22f, b.top + h * 0.38f, s * 0.07f)
        note(canvas, b.left + w * 0.78f, b.top + h * 0.3f, s * 0.06f)
        fill.alpha = 255
    }

    private fun note(canvas: Canvas, x: Float, y: Float, r: Float) {
        canvas.drawOval(RectF(x - r * 1.2f, y + r * 2.2f, x + r * 0.6f, y + r * 3.4f), fill)
        stroke.strokeWidth = r * 0.45f
        canvas.drawLine(x + r * 0.4f, y + r * 2.8f, x + r * 0.4f, y, stroke)
        canvas.drawLine(x + r * 0.4f, y, x + r * 1.6f, y + r * 0.7f, stroke)
    }

    override fun setAlpha(alpha: Int) {
        bg.alpha = alpha
        fill.alpha = alpha
        stroke.alpha = alpha
        text.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        bg.colorFilter = colorFilter
        fill.colorFilter = colorFilter
        stroke.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}
