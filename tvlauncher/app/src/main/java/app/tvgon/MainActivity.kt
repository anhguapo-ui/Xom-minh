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
    private lateinit var scrim: View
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
    }

    override fun onPause() {
        handler.removeCallbacks(nextPhoto)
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
        // Ảnh gia đình làm nền, chuyển ảnh mờ dần; lớp tối phía trên để chữ và ô ứng dụng dễ nhìn.
        photoA = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        photoB = ImageView(this).apply { scaleType = ImageView.ScaleType.CENTER_CROP; alpha = 0f }
        root.addView(photoA, FrameLayout.LayoutParams(-1, -1))
        root.addView(photoB, FrameLayout.LayoutParams(-1, -1))
        scrim = View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xB3000000.toInt(), 0x40000000, 0x99000000.toInt())
            )
            visibility = View.GONE
        }
        root.addView(scrim, FrameLayout.LayoutParams(-1, -1))
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(56), dp(36), dp(56), 0)
        }
        clock = text(64f).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            setShadowLayer(dp(6).toFloat(), 0f, 0f, 0xCC000000.toInt())
        }
        dateLine = text(22f, 0xE6FFFFFF.toInt())
        lunarLine = text(18f, 0x99FFFFFF.toInt())
        header.addView(clock)
        header.addView(dateLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(6) })
        header.addView(lunarLine, LinearLayout.LayoutParams(-2, -2).apply { topMargin = dp(4) })
        root.addView(header, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))

        tiles = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            clipChildren = false
            clipToPadding = false
        }
        root.addView(tiles, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER).apply { topMargin = dp(70) })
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

    /** Gói được ghim lên màn hình chính. Lần đầu tự tìm YouTube và TV360. */
    private fun favorites(apps: List<AppEntry>): List<String> {
        val saved = prefs.getString("favorites", null)
        if (saved != null) return saved.split(',').filter { it.isNotBlank() }
        val picks = ArrayList<String>()
        val youtube = apps.firstOrNull { it.pkg == "com.google.android.youtube.tv" }
            ?: apps.firstOrNull { it.label.equals("YouTube", ignoreCase = true) }
        youtube?.let { picks.add(it.pkg) }
        val tv360 = apps.firstOrNull {
            it.label.replace(" ", "").contains("TV360", ignoreCase = true) || it.pkg.contains("tv360", ignoreCase = true)
        }
        tv360?.let { picks.add(it.pkg) }
        // Chỉ lưu khi đã tìm đủ, để lần sau cài thêm TV360 vẫn tự hiện.
        if (picks.size == 2) saveFavorites(picks)
        return picks
    }

    private fun saveFavorites(list: List<String>) {
        prefs.edit().putString("favorites", list.joinToString(",")).apply()
    }

    private fun refreshTiles() {
        val apps = allApps()
        val byPkg = apps.associateBy { it.pkg }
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
            count <= 2 -> 0.32f
            count == 3 -> 0.26f
            else -> 0.19f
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
            setPadding(dp(18), dp(18), dp(18), dp(18))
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
        val name = text(24f, 0xCCFFFFFF.toInt(), bold = true).apply {
            setShadowLayer(dp(5).toFloat(), 0f, 0f, 0xCC000000.toInt())
            text = app.label
            gravity = Gravity.CENTER
        }
        box.addView(name, LinearLayout.LayoutParams(w, -2).apply { topMargin = dp(14) })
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
        val apps = allApps()
        val current = favorites(apps).toMutableList()
        val checked = BooleanArray(apps.size) { apps[it].pkg in current }
        dialog()
            .setTitle("Chọn ứng dụng (tối đa 6)")
            .setMultiChoiceItems(apps.map { it.label }.toTypedArray(), checked) { _, which, isChecked ->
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

    // ---------- Ảnh nền gia đình ----------

    private fun photos(): List<File> =
        (photoDir.listFiles() ?: emptyArray()).filter { it.isFile && it.name.endsWith(".jpg") }.sortedBy { it.name }

    /** Hiện ảnh kế tiếp (mờ dần), rồi hẹn 30 giây sau đổi ảnh. */
    private fun showNextPhoto() {
        val list = photos()
        if (list.isEmpty()) {
            photoA.alpha = 0f
            photoB.alpha = 0f
            photoA.setImageDrawable(null)
            photoB.setImageDrawable(null)
            scrim.visibility = View.GONE
            return
        }
        scrim.visibility = View.VISIBLE
        val file = list[photoIndex % list.size]
        photoIndex++
        val bmp = decodeScaled(file, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels)
        if (bmp != null) {
            val incoming = if (showingA) photoB else photoA
            val outgoing = if (showingA) photoA else photoB
            incoming.setImageBitmap(bmp)
            incoming.animate().alpha(1f).setDuration(1200).start()
            outgoing.animate().alpha(0f).setDuration(1200).start()
            showingA = !showingA
        }
        if (list.size > 1) handler.postDelayed(nextPhoto, 30_000)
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
    }
}
