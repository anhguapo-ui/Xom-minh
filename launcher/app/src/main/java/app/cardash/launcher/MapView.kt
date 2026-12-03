package app.cardash.launcher

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.animation.LinearInterpolator
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.sin
import kotlin.math.sinh
import kotlin.math.tan

/**
 * Bản đồ nền tối vẽ từ ô ảnh OpenStreetMap, có mũi tên vị trí hiện tại.
 * Khi đang bám theo xe, bản đồ trượt mượt và (tuỳ chọn) xoay theo hướng chạy.
 * Kéo để xem chỗ khác, chạm để gọi [onTap].
 *
 * Chạy được khi mất mạng: ô ảnh đã xem được giữ lâu dài trên máy (tối đa khoảng 300 MB),
 * chỗ chưa có ô ảnh thì vẽ lưới, luôn vẽ vệt đường xe vừa đi, và khi gần như không còn
 * ô ảnh nào thì hiện vòng la bàn quanh xe để vẫn biết hướng chạy.
 */
class MapView(ctx: Context) : View(ctx) {
    var onTap: (() -> Unit)? = null
    var onFollowChanged: ((Boolean) -> Unit)? = null
    /** Báo khi mất / có lại mạng tải bản đồ. */
    var onOfflineChanged: ((Boolean) -> Unit)? = null
    /** true khi lần tải ô ảnh gần nhất thất bại vì không có mạng. */
    var offline = false
        private set
    var accent = Ui.accent
    var headingUp = true
        set(value) {
            field = value
            invalidate()
        }

    var following = true
        private set
    private var zoom = 16
    private var centerLat = 21.0285 // Hà Nội, dùng khi chưa có GPS
    private var centerLon = 105.8542

    // Vị trí đang vẽ (đã nội suy cho mượt) và hai đầu của đoạn nội suy.
    private var shownLat = Double.NaN
    private var shownLon = Double.NaN
    private var shownBearing = 0f
    private var hasHeading = false
    private var fromLat = 0.0
    private var fromLon = 0.0
    private var fromBearing = 0f
    private var toLat = 0.0
    private var toLon = 0.0
    private var toBearing = 0f

    private val glide = ValueAnimator.ofFloat(0f, 1f).apply {
        duration = 950
        interpolator = LinearInterpolator()
        addUpdateListener { step(it.animatedFraction) }
    }

    /** Phóng to ô ảnh trên màn mật độ cao để chữ trên bản đồ không quá nhỏ. */
    private val scale = (resources.displayMetrics.density * 1.25f).coerceAtLeast(1f)
    private val tileSize = 256f * scale
    private val memory = LruCache<String, Bitmap>(96)
    private val pending = HashSet<String>()
    private val failedAt = HashMap<String, Long>()
    private val pool = Executors.newFixedThreadPool(3)
    private val tileDir = File(ctx.filesDir, "tiles")
    private var written = 0

    // Vệt đường xe đã đi (kinh độ, vĩ độ xen kẽ), giữ khoảng 3000 điểm gần nhất.
    private val trail = ArrayList<Double>()
    private val trailPath = Path()
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val gridPaint = Paint().apply {
        style = Paint.Style.STROKE
        color = 0x1FFFFFFF
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        isFakeBoldText = true
    }

    init {
        // Bản cũ lưu ô ảnh ở bộ nhớ đệm (hệ thống có thể xoá bất cứ lúc nào): chuyển sang chỗ lâu dài.
        val old = File(ctx.cacheDir, "tiles")
        if (old.isDirectory && !tileDir.exists()) old.renameTo(tileDir)
    }
    private val rect = RectF()
    private val decode = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }

    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
        // Đảo sáng tối nhưng giữ tông màu, rồi ngả xanh đậm cho hợp nền xe.
        colorFilter = ColorMatrixColorFilter(
            ColorMatrix(
                floatArrayOf(
                    0.574f, -1.430f, -0.144f, 0f, 255f + 14f,
                    -0.426f, -0.430f, -0.144f, 0f, 255f + 24f,
                    -0.426f, -1.430f, 0.856f, 0f, 255f + 44f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = 0xFFFFFFFF.toInt()
    }
    private val arrow = Path()

    /** [bearing] là hướng xe tính bằng độ, null nếu chưa biết. */
    fun setLocation(lat: Double, lon: Double, bearing: Float?) {
        if (bearing != null) hasHeading = true
        addTrail(lat, lon)
        val jump = shownLat.isNaN() || abs(lat - shownLat) > 0.005 || abs(lon - shownLon) > 0.005
        if (jump) {
            glide.cancel()
            shownLat = lat
            shownLon = lon
            if (bearing != null) shownBearing = bearing
            if (following) {
                centerLat = lat
                centerLon = lon
            }
            invalidate()
            return
        }
        glide.cancel()
        fromLat = shownLat
        fromLon = shownLon
        fromBearing = shownBearing
        toLat = lat
        toLon = lon
        toBearing = bearing ?: shownBearing
        glide.start()
    }

    private fun step(f: Float) {
        shownLat = fromLat + (toLat - fromLat) * f
        shownLon = fromLon + (toLon - fromLon) * f
        // Xoay theo cung ngắn nhất (ví dụ 350° sang 10° là +20°, không phải -340°).
        val turn = ((toBearing - fromBearing + 540f) % 360f) - 180f
        shownBearing = fromBearing + turn * f
        if (following) {
            centerLat = shownLat
            centerLon = shownLon
        }
        invalidate()
    }

    private fun addTrail(lat: Double, lon: Double) {
        val n = trail.size
        if (n >= 2) {
            val dLat = (lat - trail[n - 2]) * 111_000.0
            val dLon = (lon - trail[n - 1]) * 111_000.0 * cos(Math.toRadians(lat))
            val d = hypot(dLat, dLon)
            if (d < 12.0) return
            // Nhảy quá xa (GPS lỗi hoặc vừa bật lại sau thời gian dài): bắt đầu vệt mới.
            if (d > 2000.0) trail.clear()
        }
        trail.add(lat)
        trail.add(lon)
        if (trail.size > 6000) trail.subList(0, trail.size - 6000).clear()
    }

    fun zoomBy(delta: Int) {
        zoom = (zoom + delta).coerceIn(3, 19)
        invalidate()
    }

    fun recenter() {
        if (!shownLat.isNaN()) {
            centerLat = shownLat
            centerLon = shownLon
        }
        setFollowing(true)
        invalidate()
    }

    private fun setFollowing(value: Boolean) {
        if (following == value) return
        following = value
        onFollowChanged?.invoke(value)
    }

    override fun onDetachedFromWindow() {
        glide.cancel()
        super.onDetachedFromWindow()
    }

    // Toạ độ điểm ảnh trên bản đồ thế giới ở mức zoom hiện tại (đã nhân scale).
    private fun worldSize() = (1 shl zoom) * tileSize.toDouble()
    private fun xOf(lon: Double) = (lon + 180.0) / 360.0 * worldSize()
    private fun yOf(lat: Double): Double {
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        return (1.0 - ln(tan(r) + 1.0 / cos(r)) / PI) / 2.0 * worldSize()
    }

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(0xFF10202F.toInt())
        val rotating = following && headingUp && hasHeading
        // Khi xoay theo hướng xe, đặt xe thấp hơn tâm để thấy nhiều đường phía trước.
        val ax = width / 2f
        val ay = if (rotating) height * 0.62f else height / 2f
        val left = xOf(centerLon) - ax
        val top = yOf(centerLat) - ay

        canvas.save()
        if (rotating) canvas.rotate(-shownBearing, ax, ay)

        // Vùng cần phủ ô ảnh: khi xoay phải phủ cả hình tròn bao quanh khung nhìn.
        val reach = if (rotating) hypot(maxOf(ax, width - ax), maxOf(ay, height - ay)) else 0f
        val minX = if (rotating) ax - reach else 0f
        val maxX = if (rotating) ax + reach else width.toFloat()
        val minY = if (rotating) ay - reach else 0f
        val maxY = if (rotating) ay + reach else height.toFloat()
        val n = 1 shl zoom
        var total = 0
        var missing = 0
        gridPaint.strokeWidth = maxOf(1f, resources.displayMetrics.density)
        val x0 = floor((left + minX) / tileSize).toInt()
        val x1 = floor((left + maxX) / tileSize).toInt()
        val y0 = floor((top + minY) / tileSize).toInt()
        val y1 = floor((top + maxY) / tileSize).toInt()
        for (ty in y0..y1) {
            if (ty < 0 || ty >= n) continue
            for (tx in x0..x1) {
                val wx = ((tx % n) + n) % n
                val key = "$zoom/$wx/$ty"
                val bmp = memory.get(key)
                val l = (tx * tileSize - left).toFloat()
                val t = (ty * tileSize - top).toFloat()
                total++
                if (bmp == null) {
                    request(key)
                    missing++
                    // Chưa có ô ảnh: vẽ lưới để vẫn thấy bản đồ trôi theo xe.
                    val half = tileSize / 2f
                    canvas.drawRect(l, t, l + tileSize, t + tileSize, gridPaint)
                    canvas.drawLine(l + half, t, l + half, t + tileSize, gridPaint)
                    canvas.drawLine(l, t + half, l + tileSize, t + half, gridPaint)
                    continue
                }
                // Chờm 1px để không lộ khe giữa các ô khi xoay.
                rect.set(l, t, l + tileSize + 1f, t + tileSize + 1f)
                canvas.drawBitmap(bmp, null, rect, tilePaint)
            }
        }

        drawTrail(canvas, left, top)

        if (!shownLat.isNaN()) {
            val px = (xOf(shownLon) - left).toFloat()
            val py = (yOf(shownLat) - top).toFloat()
            val r = resources.displayMetrics.density * 10f
            if (offline && missing * 2 >= total) drawCompass(canvas, px, py, rotating)
            fill.color = (accent and 0x00FFFFFF) or 0x40000000
            canvas.drawCircle(px, py, r * 2.6f, fill)
            fill.color = accent
            if (hasHeading) {
                // Mũi tên chỉ hướng xe; trong hệ bản đồ, 0° là hướng Bắc (lên trên).
                canvas.translate(px, py)
                canvas.rotate(shownBearing)
                arrow.rewind()
                arrow.moveTo(0f, -r * 1.6f)
                arrow.lineTo(r * 1.15f, r * 1.25f)
                arrow.lineTo(0f, r * 0.6f)
                arrow.lineTo(-r * 1.15f, r * 1.25f)
                arrow.close()
                outline.strokeWidth = r * 0.3f
                canvas.drawPath(arrow, fill)
                canvas.drawPath(arrow, outline)
            } else {
                fill.color = 0xFFFFFFFF.toInt()
                canvas.drawCircle(px, py, r * 1.25f, fill)
                fill.color = accent
                canvas.drawCircle(px, py, r, fill)
            }
        }
        canvas.restore()
    }

    private fun drawTrail(canvas: Canvas, left: Double, top: Double) {
        if (trail.size < 4) return
        trailPath.rewind()
        var i = 0
        while (i < trail.size) {
            val x = (xOf(trail[i + 1]) - left).toFloat()
            val y = (yOf(trail[i]) - top).toFloat()
            if (i == 0) trailPath.moveTo(x, y) else trailPath.lineTo(x, y)
            i += 2
        }
        if (!shownLat.isNaN()) trailPath.lineTo((xOf(shownLon) - left).toFloat(), (yOf(shownLat) - top).toFloat())
        val d = resources.displayMetrics.density
        trailPaint.strokeWidth = d * 7f
        trailPaint.color = 0x66000000
        canvas.drawPath(trailPath, trailPaint)
        trailPaint.strokeWidth = d * 4f
        trailPaint.color = (accent and 0x00FFFFFF) or 0xCC000000.toInt()
        canvas.drawPath(trailPath, trailPaint)
    }

    /** Vòng la bàn quanh xe; chữ B luôn chỉ đúng hướng Bắc thật, chữ luôn đứng thẳng. */
    private fun drawCompass(canvas: Canvas, px: Float, py: Float, rotating: Boolean) {
        val d = resources.displayMetrics.density
        val radius = minOf(width, height) * 0.36f
        ringPaint.strokeWidth = d * 2f
        ringPaint.color = 0x59FFFFFF
        canvas.drawCircle(px, py, radius, ringPaint)
        for (deg in 0 until 360 step 15) {
            val a = Math.toRadians(deg.toDouble())
            val major = deg % 90 == 0
            val inner = radius - d * (if (major) 0f else if (deg % 45 == 0) 9f else 5f)
            if (major) continue
            ringPaint.strokeWidth = d * (if (deg % 45 == 0) 2.5f else 1.5f)
            canvas.drawLine(
                px + (sin(a) * inner).toFloat(), py - (cos(a) * inner).toFloat(),
                px + (sin(a) * radius).toFloat(), py - (cos(a) * radius).toFloat(), ringPaint
            )
        }
        labelPaint.textSize = d * 16f
        val names = arrayOf("B", "Đ", "N", "T")
        for (k in 0 until 4) {
            val a = Math.toRadians(90.0 * k)
            val x = px + (sin(a) * radius).toFloat()
            val y = py - (cos(a) * radius).toFloat()
            fill.color = if (k == 0) 0xFFE53935.toInt() else 0xF01C2029.toInt()
            canvas.save()
            canvas.translate(x, y)
            if (rotating) canvas.rotate(shownBearing)
            canvas.drawCircle(0f, 0f, d * 13f, fill)
            labelPaint.color = 0xFFFFFFFF.toInt()
            canvas.drawText(names[k], 0f, d * 5.5f, labelPaint)
            canvas.restore()
        }
    }

    private fun setOffline(value: Boolean) {
        if (offline == value) return
        offline = value
        onOfflineChanged?.invoke(value)
        invalidate()
    }

    private fun request(key: String) {
        if (key in pending) return
        val failed = failedAt[key]
        if (failed != null && System.currentTimeMillis() - failed < 15_000) return
        pending.add(key)
        pool.execute {
            // null: có kết quả từ máy chủ (dù là lỗi); true/false: lần này có dùng mạng và mạng có chạy không.
            var net: Boolean? = null
            val bmp = try {
                load(key) { net = true }
            } catch (e: IOException) {
                net = false
                null
            } catch (e: Exception) {
                null
            }
            post {
                pending.remove(key)
                net?.let { setOffline(!it) }
                if (bmp != null) {
                    memory.put(key, bmp)
                    invalidate()
                } else {
                    failedAt[key] = System.currentTimeMillis()
                }
            }
        }
    }

    /** Đọc ô ảnh đã lưu trên máy; chưa có thì tải về rồi lưu lại. Lỗi mạng ném IOException. */
    private fun load(key: String, reached: () -> Unit): Bitmap? {
        val file = File(tileDir, "$key.png")
        if (file.exists()) {
            BitmapFactory.decodeFile(file.path, decode)?.let {
                // Đánh dấu vừa dùng để khi dọn bớt thì giữ lại các ô hay xem.
                file.setLastModified(System.currentTimeMillis())
                return it
            }
            file.delete()
        }
        val conn = URL("https://tile.openstreetmap.org/$key.png").openConnection() as HttpURLConnection
        conn.connectTimeout = 8000
        conn.readTimeout = 8000
        conn.setRequestProperty("User-Agent", "CarDash/1.0 (personal car launcher)")
        try {
            val code = conn.responseCode
            reached()
            if (code != 200) return null
            val bytes = conn.inputStream.use { it.readBytes() }
            val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decode) ?: return null
            file.parentFile?.mkdirs()
            file.writeBytes(bytes)
            if (++written % 200 == 0) trim()
            return bmp
        } finally {
            conn.disconnect()
        }
    }

    /** Giữ kho ô ảnh dưới khoảng 300 MB: quá thì xoá bớt các ô lâu không xem nhất. */
    private fun trim() {
        val files = tileDir.walkTopDown().filter { it.isFile }.toList()
        var size = files.sumOf { it.length() }
        if (size < MAX_BYTES) return
        for (f in files.sortedBy { it.lastModified() }) {
            if (size < MAX_BYTES * 8 / 10) break
            size -= f.length()
            f.delete()
        }
    }

    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var dragging = false
    private val slop = ViewConfiguration.get(ctx).scaledTouchSlop

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                lastX = event.x
                lastY = event.y
                dragging = false
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (!dragging && hypot(event.x - downX, event.y - downY) > slop) {
                    dragging = true
                    // Kéo tay thì thôi bám xe; bản đồ trở về hướng Bắc ở trên.
                    setFollowing(false)
                }
                if (dragging) {
                    val size = worldSize()
                    val wx = xOf(centerLon) - (event.x - lastX)
                    val wy = (yOf(centerLat) - (event.y - lastY)).coerceIn(0.0, size)
                    centerLon = ((wx / size * 360.0 - 180.0) + 540.0) % 360.0 - 180.0
                    centerLat = Math.toDegrees(atan(sinh(PI * (1.0 - 2.0 * wy / size))))
                    invalidate()
                }
                lastX = event.x
                lastY = event.y
            }
            MotionEvent.ACTION_UP -> if (!dragging) onTap?.invoke()
        }
        return true
    }

    companion object {
        private const val MAX_BYTES = 300L * 1024 * 1024
    }
}
