package app.cardash.launcher

import android.content.Context
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.FrameLayout
import kotlin.math.abs

/**
 * Khung vuốt ngang: nội dung bên trong đi theo ngón tay, thả ra đủ xa thì gọi [onSwipe]
 * (+1 khi vuốt sang trái để sang trang sau, -1 khi vuốt sang phải). Nút bên trong vẫn bấm bình thường.
 */
class SwipeFrame(ctx: Context) : FrameLayout(ctx) {
    var onSwipe: ((Int) -> Unit)? = null
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
    private var downX = 0f
    private var downY = 0f
    private var swiping = false

    private val content get() = if (childCount > 0) getChildAt(0) else null

    override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                swiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = e.x - downX
                val dy = e.y - downY
                if (abs(dx) > slop * 1.5f && abs(dx) > abs(dy) * 1.3f) {
                    swiping = true
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }
        return false
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        val dx = e.x - downX
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = e.x
                downY = e.y
                swiping = false
            }
            MotionEvent.ACTION_MOVE -> {
                if (!swiping && abs(dx) > slop) swiping = true
                if (swiping) content?.let {
                    it.translationX = dx * 0.6f
                    it.alpha = 1f - minOf(0.6f, abs(dx) / width)
                }
            }
            MotionEvent.ACTION_UP -> {
                if (swiping && abs(dx) > width * 0.12f) onSwipe?.invoke(if (dx < 0) 1 else -1)
                else settle()
                swiping = false
            }
            MotionEvent.ACTION_CANCEL -> {
                settle()
                swiping = false
            }
        }
        return true
    }

    private fun settle() {
        content?.animate()?.translationX(0f)?.alpha(1f)?.setDuration(160)?.start()
    }

    /** Hiệu ứng chuyển trang: nội dung cũ trượt ra, [change] đổi nội dung, nội dung mới trượt vào. */
    fun slide(direction: Int, change: () -> Unit) {
        val v = content ?: run { change(); return }
        val d = width * 0.35f * direction
        v.animate().translationX(-d).alpha(0f).setDuration(120).withEndAction {
            change()
            v.translationX = d
            v.animate().translationX(0f).alpha(1f).setDuration(180).start()
        }.start()
    }
}
