package app.tvgon

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.Collator
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Một ứng dụng mở được trên tivi. */
class AppEntry(val pkg: String, val label: String, val banner: Drawable?, val icon: Drawable?)

/**
 * Màn hình chính tối giản cho tivi: chỉ vài ô ứng dụng thật to (mặc định YouTube và TV360),
 * đồng hồ, ngày dương và âm lịch. Bấm nút LÊN 3 lần liền để mở menu phụ huynh.
 */
class MainActivity : Activity() {
    private lateinit var tiles: LinearLayout
    private lateinit var photoA: ImageView
    private lateinit var photoB: ImageView
    private lateinit var scrimTop: View
    private lateinit var scrimBottom: View
    private lateinit var overlay: FrameLayout
    private var hasPhotos = false
    private var uiHidden = false
    private var swallowUp = false
    private val hideUi = Runnable { setUiHidden(true) }
    private val handler = Handler(Looper.getMainLooper())
    private var photoIndex = 0
    private var showingA = true
    private val nextPhoto = Runnable { showNextPhoto() }
    private val photoDir: File get() = File(filesDir, "photos").apply { mkdirs() }
    private lateinit var clock: TextView
    private lateinit var dateLine: TextView
    private lateinit var lunarLine: TextView
    private val prefs by lazy { getSharedPreferences("tvgon", MODE_PRIVATE) }
    private val upPresses = LongArray(3)
    private var upIndex = 0
    private val vi = Locale("vi", "VN")

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = updateClock()
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = refreshTiles()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        buildUi()
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
    }

    override fun onDestroy() {
        unregisterReceiver(packageReceiver)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        registerReceiver(timeReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
        })
        updateClock()
        refreshTiles()
    }

    override fun onResume() {
        super.onResume()
        handler.removeCallbacks(nextPhoto)
        showNextPhoto()
        scheduleHide()
    }

    override fun onPause() {
        handler.removeCallbacks(nextPhoto)
        handler.removeCallbacks(hideUi)
        setUiHidden(false)
        super.onPause()
    }

    override fun onStop() {
        unregisterReceiver(timeReceiver)
        super.onStop()
    }

    /** Màn hình chính không thoát đi đâu khi bấm Quay lại. */
    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        tiles.getChildAt(0)?.requestFocus()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Đang ở chế độ chỉ ngắm ảnh: phím đầu tiên chỉ để hiện lại màn hình, không mở gì cả.
        if (uiHidden && event.action == KeyEvent.ACTION_DOWN) {
            setUiHidden(false)
            swallowUp = true
            return true
        }
        if (swallowUp && event.action == KeyEvent.ACTION_UP) {
            swallowUp = false
            return true
        }
        scheduleHide()
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            if (event.keyCode == KeyEvent.KEYCODE_DPAD_UP) {
                upPresses[upIndex % 3] = SystemClock.uptimeMillis()
                upIndex++
                val oldest = upPresses.minOrNull() ?: 0L
                if (upIndex >= 3 && SystemClock.uptimeMillis() - oldest < 2000) {
                    upPresses.fill(0L)
                    upIndex = 0
                    openParentMenu()
                    return true
                }
            } else {
                upPresses.fill(0L)
                upIndex = 0
            }
        }
        return super.dispatchKeyEvent(event)
    }

    // ---------- Giao diện ----------

    private fun dp(v: Number): Int = (v.toFloat() * resources.displayMetrics.density).toInt()

    private fun text(size: Float, color: Int = Color.WHITE, bold: Boolean = false) = TextView(this).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        includeFontPadding = false
    }

    private fun buildUi() {
        val root = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(0xFF0E1525.toInt(), 0xFF172440.toInt(), 0xFF22184A.toInt())
            )
        }
        // Ảnh gia đình làm nền, chuyển ảnh mờ dần.
        photoA = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        photoB = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(photoA, FrameLayout.LayoutParams(-1, -1))
        root.addView(photoB, FrameLayout.LayoutParams(-1, -1))

        // Mọi thứ đè lên ảnh nằm trong một lớp, để tự mờ đi khi không ai bấm remote.
        overlay = FrameLayout(this).apply { clipChildren = false }
        val screenH = resources.displayMetrics.heightPixels
        // Chỉ làm tối mép trên (sau đồng hồ) và mép dưới (sau hàng ứng dụng); giữa ảnh để sáng.
        scrimTop = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(0x99000000.toInt(), 0x00000000))
            visibility = View.GONE
        }
        scrimBottom = View(this).apply {
            background = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP, intArrayOf(0xB3000000.toInt(), 0x00000000))
            visibility = View.GONE
        }
        overlay.addView(scrimTop, FrameLayout.LayoutParams(-1, (screenH * 0.32f).toInt(), Gravity.TOP))
        overlay.addView(scrimBottom, FrameLayout.LayoutParams(-1, (screenH * 0.42f).toInt(), Gravity.BOTTOM))

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(44), dp(28), dp(44), 0)
        }
        clock = text(46f).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setShadowLayer(dp(6).toFloat(), 0f, 0f, 0xCC000000.toInt())
        }
        dateLine = text(18f, 0xE6FFFFFF.toInt()).apply { setShadowLayer(dp(4).toFloat(), 0f, 0f, 0xCC000000.toInt()) }
        lunarLine = text(15f, 0xB3FFFFFF.toInt()).apply { setShadowLayer(dp(4).toFloat(), 0f, 0f, 0xCC000000.toInt()) }
        header.addView(clock)
        header.addView(dateLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        header.addView(lunarLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(3) })
        overlay.addView(header, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        // Hàng ứng dụng nhỏ, nằm sát cạnh dưới.
        tiles = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        overlay.addView(tiles, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { bottomMargin = dp(24) })
        root.addView(overlay, FrameLayout.LayoutParams(-1, -1))
        root.clipChildren = false
        setContentView(root)
    }

    private fun updateClock() {
        val now = Date()
        clock.text = SimpleDateFormat("HH:mm", vi).format(now)
        dateLine.text = SimpleDateFormat("EEEE, d MMMM yyyy", vi).format(now).replaceFirstChar { it.titlecase(vi) }
        val cal = Calendar.getInstance()
        val l = Lunar.of(cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR))
        lunarLine.text = "Âm lịch ${l.d}/${l.m}" + if (l.leap) " (nhuận)" else ""
    }

    // ---------- Danh sách ứng dụng ----------

    /** Mọi ứng dụng mở được, ưu tiên dạng dành cho tivi. */
    private fun allApps(): List<AppEntry> {
        val pm = packageManager
        val seen = LinkedHashMap<String, AppEntry>()
        for (category in listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)) {
            val intent = Intent(Intent.ACTION_MAIN).addCategory(category)
            val list = try {
                pm.queryIntentActivities(intent, 0)
            } catch (e: Exception) {
                emptyList()
            }
            for (ri in list) {
                val pkg = ri.activityInfo.packageName
                if (pkg == packageName || seen.containsKey(pkg)) continue
                val label = ri.loadLabel(pm)?.toString()?.trim().orEmpty().ifEmpty { pkg }
                val banner = try {
                    ri.activityInfo.loadBanner(pm) ?: ri.activityInfo.applicationInfo.loadBanner(pm)
                } catch (e: Exception) {
                    null
                }
                val icon = try {
                    ri.loadIcon(pm)
                } catch (e: Exception) {
                    null
                }
                seen[pkg] = AppEntry(pkg, label, banner, icon)
            }
        }
        val collator = Collator.getInstance(vi)
        return seen.values.sortedWith { a, b -> collator.compare(a.label, b.label) }
    }

    /** Ứng dụng xem YouTube có trên tivi: ưu tiên SmartTube (không quảng cáo), rồi YouTube. */
    private fun youtubeApp(apps: List<AppEntry>): AppEntry? =
        SMARTTUBE.firstNotNullOfOrNull { p -> apps.firstOrNull { it.pkg == p } }
            ?: apps.firstOrNull { it.pkg == YOUTUBE_TV }
            ?: apps.firstOrNull { it.label.equals("YouTube", ignoreCase = true) || it.label.contains("SmartTube", ignoreCase = true) }

    /** Danh sách ứng dụng kèm ô Karaoke (chỉ khi tivi có app xem YouTube để mở). */
    private fun withKaraoke(apps: List<AppEntry>): List<AppEntry> {
        if (youtubeApp(apps) == null) return apps
        return listOf(AppEntry(KARAOKE, "Karaoke", KaraokeDrawable(), null)) + apps
    }

    /** Gói được ghim lên màn hình chính. Lần đầu tự tìm YouTube (hoặc SmartTube), TV360 và thêm ô Karaoke. */
    private fun favorites(apps: List<AppEntry>): List<String> {
        val hasKaraoke = youtubeApp(apps) != null
        val saved = prefs.getString("favorites", null)
        if (saved != null) {
            val list = saved.split(',').filter { it.isNotBlank() }.toMutableList()
            // Bản cũ chưa có ô Karaoke: tự thêm một lần, sau đó tôn trọng lựa chọn của phụ huynh.
            if (hasKaraoke && !prefs.getBoolean("karaokeOffered", false)) {
                if (KARAOKE !in list && list.size < 6) list.add(KARAOKE)
                prefs.edit().putBoolean("karaokeOffered", true).apply()
                saveFavorites(list)
            }
            return list
        }
        val picks = ArrayList<String>()
        youtubeApp(apps)?.let { picks.add(it.pkg) }
        val tv360 = apps.firstOrNull {
            it.label.replace(" ", "").contains("TV360", ignoreCase = true) || it.pkg.contains("tv360", ignoreCase = true)
        }
        tv360?.let { picks.add(it.pkg) }
        if (hasKaraoke) picks.add(KARAOKE)
        // Chỉ lưu khi đã tìm đủ, để lần sau cài thêm TV360 vẫn tự hiện.
        if (tv360 != null && picks.size >= 2) {
            prefs.edit().putBoolean("karaokeOffered", true).apply()
            saveFavorites(picks)
        }
        return picks
    }

    private fun saveFavorites(list: List<String>) {
        prefs.edit().putString("favorites", list.joinToString(",")).apply()
    }

    private fun refreshTiles() {
        val apps = allApps()
        val byPkg = withKaraoke(apps).associateBy { it.pkg }
        val shown = favorites(apps).mapNotNull { byPkg[it] }
        val focusedPkg = (currentFocus?.tag as? String)
        tiles.removeAllViews()
        if (shown.isEmpty()) {
            val hint = text(22f, 0xCCFFFFFF.toInt()).apply {
                text = "Chưa có ứng dụng nào trên màn hình chính.\nBấm nút ▲ (LÊN) 3 lần liền để chọn ứng dụng."
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.3f)
            }
            tiles.addView(hint)
            return
        }
        val screenW = resources.displayMetrics.widthPixels
        val count = shown.size
        val tileW = (screenW * when {
            count <= 3 -> 0.17f
            count == 4 -> 0.15f
            else -> 0.13f
        }).toInt()
        val tileH = tileW * 9 / 16
        for (app in shown) tiles.addView(tile(app, tileW, tileH))
        val target = (0 until tiles.childCount).map { tiles.getChildAt(it) }.firstOrNull { it.tag == focusedPkg }
            ?: tiles.getChildAt(0)
        target?.requestFocus()
    }

    private fun tile(app: AppEntry, w: Int, h: Int): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            isFocusable = true
            isFocusableInTouchMode = false
            isClickable = true
            tag = app.pkg
            setPadding(dp(12), dp(12), dp(12), dp(6))
        }
        val card = FrameLayout(this).apply {
            background = cardBackground(false)
            clipToOutline = true
        }
        val image = ImageView(this).apply {
            if (app.banner != null) {
                scaleType = ImageView.ScaleType.CENTER_CROP
                setImageDrawable(app.banner)
            } else {
                scaleType = ImageView.ScaleType.FIT_CENTER
                setPadding(h / 5, h / 5, h / 5, h / 5)
                setImageDrawable(app.icon)
            }
        }
        card.addView(image, FrameLayout.LayoutParams(-1, -1))
        box.addView(card, LinearLayout.LayoutParams(w, h))
        val name = text(17f, 0xCCFFFFFF.toInt(), bold = true).apply {
            setShadowLayer(dp(5).toFloat(), 0f, 0f, 0xCC000000.toInt())
            text = app.label
            gravity = Gravity.CENTER
        }
        box.addView(name, LinearLayout.LayoutParams(w, -2).apply { topMargin = dp(8) })
        box.setOnFocusChangeListener { _, focused ->
            card.background = cardBackground(focused)
            name.setTextColor(if (focused) Color.WHITE else 0xCCFFFFFF.toInt())
            box.animate().scaleX(if (focused) 1.1f else 1f).scaleY(if (focused) 1.1f else 1f)
                .translationZ(if (focused) dp(12).toFloat() else 0f).setDuration(150).start()
        }
        box.setOnClickListener { launch(app.pkg) }
        return box
    }

    private fun cardBackground(focused: Boolean) = GradientDrawable().apply {
        cornerRadius = dp(18).toFloat()
        setColor(if (focused) 0xFF2E3B5C.toInt() else 0xFF1F2940.toInt())
        if (focused) setStroke(dp(5), Color.WHITE) else setStroke(dp(1), 0x33FFFFFF)
    }

    private fun launch(pkg: String) {
        if (pkg == KARAOKE) {
            openKaraoke()
            return
        }
        val intent = packageManager.getLeanbackLaunchIntentForPackage(pkg)
            ?: packageManager.getLaunchIntentForPackage(pkg)
        if (intent == null) {
            Toast.makeText(this, "Không mở được ứng dụng này", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } catch (e: Exception) {
            Toast.makeText(this, "Không mở được ứng dụng này", Toast.LENGTH_SHORT).show()
        }
    }

    // ---------- Menu phụ huynh ----------

    private fun dialog() = AlertDialog.Builder(this, android.R.style.Theme_Material_Dialog_Alert)

    private fun openParentMenu() {
        val items = arrayOf(
            "Chọn ứng dụng trên màn hình chính",
            "Ảnh nền gia đình",
            "Tất cả ứng dụng",
            "Cài đặt tivi",
            "Đóng"
        )
        dialog()
            .setTitle("Menu phụ huynh")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> chooseFavorites()
                    1 -> photoMenu()
                    2 -> showAllApps()
                    3 -> openSettings()
                }
            }
            .show()
    }

    private fun openSettings() {
        for (action in listOf(Settings.ACTION_SETTINGS, "android.settings.SETTINGS")) {
            try {
                startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            } catch (e: Exception) {
                // Thử cách khác.
            }
        }
        // Một số tivi chỉ có trang cài đặt riêng của hãng.
        try {
            startActivity(Intent().setComponent(ComponentName("com.android.tv.settings", "com.android.tv.settings.MainSettings")))
        } catch (e: Exception) {
            Toast.makeText(this, "Không mở được Cài đặt", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAllApps() {
        val apps = allApps()
        val adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int) = apps[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(20), dp(10), dp(20), dp(10))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(40), dp(40)))
                    addView(text(18f), LinearLayout.LayoutParams(-2, -2).apply { leftMargin = dp(16) })
                }
                (row.getChildAt(0) as ImageView).setImageDrawable(apps[position].icon)
                (row.getChildAt(1) as TextView).text = apps[position].label
                return row
            }
        }
        dialog()
            .setTitle("Tất cả ứng dụng")
            .setAdapter(adapter) { _, which -> launch(apps[which].pkg) }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun chooseFavorites() {
        val installed = allApps()
        val current = favorites(installed).toMutableList()
        val apps = withKaraoke(installed)
        val checked = BooleanArray(apps.size) { apps[it].pkg in current }
        dialog()
            .setTitle("Chọn ứng dụng (tối đa 6)")
            .setMultiChoiceItems(apps.map { if (it.pkg == KARAOKE) "🎤 Karaoke (mở YouTube tìm bài karaoke)" else it.label }.toTypedArray(), checked) { _, which, isChecked ->
                checked[which] = isChecked
            }
            .setPositiveButton("Lưu") { _, _ ->
                val picked = apps.indices.filter { checked[it] }.map { apps[it].pkg }
                // Giữ thứ tự cũ, app mới thêm xếp cuối.
                val ordered = current.filter { it in picked } + picked.filter { it !in current }
                if (ordered.size > 6) Toast.makeText(this, "Chỉ hiện 6 ứng dụng đầu tiên", Toast.LENGTH_SHORT).show()
                saveFavorites(ordered.take(6))
                refreshTiles()
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    // ---------- Karaoke ----------

    /** Mở SmartTube (hoặc YouTube) ở trang tìm kiếm "karaoke". Thử lần lượt nhiều cách vì mỗi app nhận lệnh khác nhau. */
    private fun openKaraoke() {
        val target = youtubeApp(allApps())?.pkg
        if (target == null) {
            Toast.makeText(this, "Cần cài SmartTube hoặc YouTube để hát karaoke", Toast.LENGTH_LONG).show()
            return
        }
        val query = "karaoke"
        val attempts = listOf(
            Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=$query")).setPackage(target),
            Intent(Intent.ACTION_SEARCH).setPackage(target).putExtra(android.app.SearchManager.QUERY, query),
            Intent("android.search.action.GLOBAL_SEARCH").setPackage(target).putExtra(android.app.SearchManager.QUERY, query)
        )
        for (intent in attempts) {
            if (packageManager.resolveActivity(intent, 0) == null) continue
            try {
                startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                Toast.makeText(this, "Gõ hoặc nói thêm tên bài hát để tìm bản karaoke", Toast.LENGTH_LONG).show()
                return
            } catch (e: Exception) {
                // Thử cách tiếp theo.
            }
        }
        // Không mở thẳng trang tìm kiếm được: mở app rồi nhắc cách tìm.
        launch(target)
        Toast.makeText(this, "Vào mục Tìm kiếm, gõ \"karaoke\" và tên bài hát", Toast.LENGTH_LONG).show()
    }

    // ---------- Ảnh nền gia đình ----------

    private fun photos(): List<File> =
        (photoDir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".jpg") }.sortedBy { it.name }

    /** Sau 1 phút không ai bấm remote, ẩn đồng hồ và hàng ứng dụng để ngắm ảnh. */
    private fun scheduleHide() {
        handler.removeCallbacks(hideUi)
        if (hasPhotos) handler.postDelayed(hideUi, IDLE_MS)
    }

    private fun setUiHidden(hidden: Boolean) {
        if (uiHidden == hidden) return
        uiHidden = hidden
        overlay.animate().alpha(if (hidden) 0f else 1f).setDuration(if (hidden) 1500 else 250).start()
        if (!hidden) {
            if (currentFocus == null) tiles.getChildAt(0)?.requestFocus()
            scheduleHide()
        }
    }

    /** Hiện ảnh kế tiếp (mờ dần), rồi hẹn 30 giây sau đổi ảnh. Ảnh được dựng ở luồng phụ. */
    private fun showNextPhoto() {
        val list = photos()
        hasPhotos = list.isNotEmpty()
        if (list.isEmpty()) {
            photoA.alpha = 0f
            photoB.alpha = 0f
            photoA.setImageDrawable(null)
            photoB.setImageDrawable(null)
            scrimTop.visibility = View.GONE
            scrimBottom.visibility = View.GONE
            setUiHidden(false)
            handler.removeCallbacks(hideUi)
            return
        }
        scrimTop.visibility = View.VISIBLE
        scrimBottom.visibility = View.VISIBLE
        scheduleHide()
        val file = list[photoIndex % list.size]
        photoIndex++
        val w = resources.displayMetrics.widthPixels
        val h = resources.displayMetrics.heightPixels
        Thread {
            val bmp = composeFrame(file, w, h)
            runOnUiThread {
                if (isFinishing || bmp == null) return@runOnUiThread
                val incoming = if (showingA) photoB else photoA
                val outgoing = if (showingA) photoA else photoB
                incoming.setImageBitmap(bmp)
                incoming.animate().alpha(1f).setDuration(1200).start()
                outgoing.animate().alpha(0f).setDuration(1200).start()
                showingA = !showingA
            }
        }.start()
        if (list.size > 1) handler.postDelayed(nextPhoto, 30_000)
    }

    /**
     * Dựng khung hình cỡ màn hình. Ảnh ngang phủ kín màn hình; ảnh dọc hiện đầy đủ ở giữa,
     * hai bên lấp bằng chính ảnh đó phóng to, làm nhoè và tối đi.
     */
    private fun composeFrame(file: File, w: Int, h: Int): Bitmap? {
        val src = decodeScaled(file, w, h) ?: return null
        val screenRatio = w.toFloat() / h
        val ratio = src.width.toFloat() / src.height
        if (ratio >= screenRatio * 0.85f) return src
        return try {
            val out = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = android.graphics.Canvas(out)
            val paint = android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
            // Nền nhoè: thu nhỏ ảnh xuống rất bé rồi phóng to lại.
            val tiny = Bitmap.createScaledBitmap(src, maxOf(1, src.width / 24), maxOf(1, src.height / 24), true)
            val cover = maxOf(w.toFloat() / tiny.width, h.toFloat() / tiny.height)
            val bw = tiny.width * cover
            val bh = tiny.height * cover
            canvas.drawBitmap(tiny, null, android.graphics.RectF((w - bw) / 2, (h - bh) / 2, (w + bw) / 2, (h + bh) / 2), paint)
            canvas.drawColor(0x8C000000.toInt())
            tiny.recycle()
            // Ảnh chính, vừa khít chiều cao màn hình.
            val fit = minOf(w.toFloat() / src.width, h.toFloat() / src.height)
            val fw = src.width * fit
            val fh = src.height * fit
            canvas.drawBitmap(src, null, android.graphics.RectF((w - fw) / 2, (h - fh) / 2, (w + fw) / 2, (h + fh) / 2), paint)
            src.recycle()
            out
        } catch (e: Throwable) {
            src
        }
    }

    /** Đọc ảnh vừa đủ cỡ màn hình để không tốn bộ nhớ tivi. */
    private fun decodeScaled(file: File, maxW: Int, maxH: Int): Bitmap? = try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= maxW && bounds.outHeight / (sample * 2) >= maxH) sample *= 2
        BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample })
    } catch (e: Throwable) {
        null
    }

    private fun photoMenu() {
        val count = photos().size
        val items = arrayOf(
            "Gửi ảnh từ điện thoại qua WiFi",
            "Lấy ảnh từ USB hoặc bộ nhớ tivi",
            "Xoá hết ảnh nền ($count ảnh)",
            "Đóng"
        )
        dialog()
            .setTitle("Ảnh nền gia đình")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> receiveFromPhone()
                    1 -> importPhotos()
                    2 -> {
                        photos().forEach { it.delete() }
                        photoIndex = 0
                        showNextPhoto()
                        Toast.makeText(this, "Đã xoá ảnh nền", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .show()
    }

    private fun storagePermission(): String =
        if (Build.VERSION.SDK_INT >= 33) "android.permission.READ_MEDIA_IMAGES" else Manifest.permission.READ_EXTERNAL_STORAGE

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code != REQ_STORAGE) return
        if (results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) importPhotos()
        else Toast.makeText(this, "Cần cho phép đọc ảnh thì mới lấy được ảnh nền", Toast.LENGTH_LONG).show()
    }

    /** Thư mục để tìm ảnh: ưu tiên thư mục tên "AnhNen" trên USB hoặc bộ nhớ tivi. */
    private fun sourceFolders(): List<File> {
        val roots = ArrayList<File>()
        roots.add(Environment.getExternalStorageDirectory())
        File("/storage").listFiles()?.forEach { if (it.isDirectory && it.name != "emulated" && it.name != "self") roots.add(it) }
        File("/mnt/usb").listFiles()?.forEach { if (it.isDirectory) roots.add(it) }
        val named = roots.flatMap { r -> listOf(File(r, "AnhNen"), File(r, "anhnen"), File(r, "ANHNEN")) }
            .filter { it.isDirectory }
            .distinctBy { it.canonicalPath }
        if (named.isNotEmpty()) return named
        return roots.flatMap { r -> listOf(File(r, "Pictures"), File(r, "DCIM/Camera"), File(r, "DCIM"), File(r, "Download"), r) }
            .filter { it.isDirectory }
            .distinctBy { it.canonicalPath }
    }

    private fun importPhotos() {
        if (Build.VERSION.SDK_INT >= 23 && checkSelfPermission(storagePermission()) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(storagePermission()), REQ_STORAGE)
            return
        }
        Toast.makeText(this, "Đang tìm ảnh...", Toast.LENGTH_SHORT).show()
        Thread {
            val found = sourceFolders().flatMap { dir ->
                (dir.listFiles() ?: emptyArray()).filter {
                    it.isFile && it.extension.lowercase() in setOf("jpg", "jpeg", "png", "webp")
                }
            }.distinctBy { it.canonicalPath }.take(MAX_PHOTOS)
            var added = 0
            for (src in found) {
                if (photos().size >= MAX_PHOTOS) break
                if (savePhoto(src)) added++
            }
            runOnUiThread {
                val msg = if (found.isEmpty()) {
                    "Không thấy ảnh nào. Hãy tạo thư mục AnhNen trên USB, chép ảnh vào rồi cắm vào tivi."
                } else {
                    "Đã thêm $added ảnh nền. Có thể rút USB ra."
                }
                Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
                handler.removeCallbacks(nextPhoto)
                showNextPhoto()
            }
        }.start()
    }

    /** Thu nhỏ một ảnh, xoay đúng chiều, rồi lưu vào bộ nhớ riêng của app. */
    @Synchronized
    private fun savePhoto(src: File): Boolean {
        if (photos().size >= MAX_PHOTOS) return false
        val bmp = decodeScaled(src, 1920, 1080) ?: return false
        val fixed = rotateByExif(src, bmp)
        val n = (photos().mapNotNull { it.nameWithoutExtension.toIntOrNull() }.maxOrNull() ?: 0) + 1
        val ok = try {
            FileOutputStream(File(photoDir, String.format(Locale.US, "%04d.jpg", n))).use {
                fixed.compress(Bitmap.CompressFormat.JPEG, 88, it)
            }
        } catch (e: Exception) {
            false
        }
        if (fixed !== bmp) fixed.recycle()
        bmp.recycle()
        return ok
    }

    /** Gửi ảnh từ điện thoại: bật máy chủ nhỏ trên tivi trong lúc hộp thoại đang mở. */
    private fun receiveFromPhone() {
        val ip = PhotoServer.localIp()
        if (ip == null) {
            Toast.makeText(this, "Tivi chưa kết nối mạng WiFi", Toast.LENGTH_LONG).show()
            return
        }
        val pin = (1000 + java.util.Random().nextInt(9000)).toString()
        val info = text(22f).apply {
            gravity = Gravity.CENTER
            setLineSpacing(0f, 1.25f)
            setPadding(dp(24), dp(16), dp(24), dp(8))
        }
        val count = text(20f, 0xFF86EFAC.toInt()).apply {
            gravity = Gravity.CENTER
            setPadding(dp(24), dp(4), dp(24), dp(16))
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(info)
            addView(count)
        }
        var server: PhotoServer? = null
        fun showCount() {
            count.text = "Tivi đang có ${photos().size} / $MAX_PHOTOS ảnh"
        }
        server = PhotoServer(pin, File(cacheDir, "upload"), onPhoto = { tmp ->
            val ok = savePhoto(tmp)
            runOnUiThread {
                showCount()
                if (ok && photos().size == 1) {
                    handler.removeCallbacks(nextPhoto)
                    showNextPhoto()
                }
            }
            ok
        }, photoCount = { photos().size })
        if (server?.start() != true) {
            Toast.makeText(this, "Không mở được chức năng nhận ảnh", Toast.LENGTH_LONG).show()
            return
        }
        val url = "$ip:${server?.port}/$pin"
        info.text = "Trên điện thoại (cùng WiFi với tivi), mở trình duyệt và gõ:\n\n$url\n\nrồi bấm \"Chọn ảnh\"."
        showCount()
        dialog()
            .setTitle("Gửi ảnh từ điện thoại")
            .setView(box)
            .setPositiveButton("Xong", null)
            .setOnDismissListener {
                server?.stop()
                handler.removeCallbacks(nextPhoto)
                showNextPhoto()
            }
            .show()
    }

    /** Ảnh chụp bằng điện thoại thường lưu hướng xoay riêng: xoay lại cho đúng chiều. */
    private fun rotateByExif(file: File, bmp: Bitmap): Bitmap {
        if (Build.VERSION.SDK_INT < 24) return bmp
        val degrees = try {
            when (android.media.ExifInterface(file.path).getAttributeInt(android.media.ExifInterface.TAG_ORIENTATION, 1)) {
                android.media.ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                android.media.ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                android.media.ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                else -> 0f
            }
        } catch (e: Exception) {
            0f
        }
        if (degrees == 0f) return bmp
        return try {
            Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(degrees) }, true)
        } catch (e: Throwable) {
            bmp
        }
    }

    companion object {
        private const val REQ_STORAGE = 7
        private const val MAX_PHOTOS = 40
        private const val IDLE_MS = 60_000L
        private const val KARAOKE = "tvgon:karaoke"
        private const val YOUTUBE_TV = "com.google.android.youtube.tv"
        /** SmartTube bản ổn định và bản beta (tên gói theo các bản phát hành của tác giả). */
        private val SMARTTUBE = listOf("com.teamsmart.videomanager.tv", "com.liskovsoft.smarttubetv.beta", "com.liskovsoft.smarttubetv")
    }
}
