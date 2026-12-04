package app.cardash.launcher

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.text.InputType
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.GridView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * Màn hình chính: bản đồ có tốc độ GPS, thẻ "Hôm nay" (thời tiết, ngày, lịch âm), thẻ nhạc,
 * thanh dock ghim app và trang lưới toàn bộ ứng dụng.
 */
class MainActivity : Activity() {
    private lateinit var prefs: Prefs
    private lateinit var repo: AppRepo
    private lateinit var media: MediaCenter
    private lateinit var location: LocationHub
    private lateinit var weather: Weather

    private var landscape = false
    /** CarDash đang nằm ở một nửa màn hình chia đôi (app khác ở nửa kia). */
    private var split = false
    private var unit = 0f // 1% cạnh ngắn của màn hình, để chữ và icon co giãn theo màn
    private var showGrid = false
    private var showHidden = false
    private var query = ""
    private var visibleApps: List<AppEntry> = emptyList()

    private var built = false
    private var areaW = 0
    private var areaH = 0

    // YouTube xem ngay trong khung bản đồ. WebView được giữ lại qua các lần dựng lại giao diện.
    private var web: WebView? = null
    private var fullscreenView: View? = null
    private var fullscreenCallback: WebChromeClient.CustomViewCallback? = null
    private lateinit var frame: FrameLayout
    private lateinit var videoLayer: View
    private lateinit var webHolder: FrameLayout

    // Khung lớn (bản đồ, hoặc video khi bấm Play) và khung nhỏ (thời tiết, hoặc bản đồ thu nhỏ).
    private var topMode = TOP_MAP
    private val videoOn: Boolean get() = topMode == TOP_WEB
    private lateinit var bigSlot: FrameLayout
    private lateinit var smallSlot: FrameLayout
    private lateinit var mapCard: View
    private lateinit var todayCard: View
    private lateinit var externalPanel: View
    private lateinit var externalTitle: TextView
    private lateinit var headingChip: TextView
    private val mapControls = ArrayList<View>()
    private var lastBearing: Float? = null

    // Thẻ nhạc nhiều nguồn: vuốt ngang để đổi nguồn.
    private lateinit var local: LocalPlayer
    private var source = SRC_LOCAL
    private val wasPlaying = BooleanArray(4)
    private lateinit var musicSwipe: SwipeFrame
    private lateinit var sourceIcon: ImageView
    private lateinit var sourceLabel: TextView
    private lateinit var sourceDots: LinearLayout

    // Trợ lý giọng nói.
    private lateinit var voice: VoiceInput
    private var speaker: TextToSpeech? = null
    private var speakerReady = false
    private var pendingVoice = false
    private var resumeMusic = false
    private var resumeLocal = false
    private val handler = Handler(Looper.getMainLooper())
    private val closeAssistant = Runnable { hideAssistant() }
    private lateinit var assistPanel: View
    private lateinit var assistStatus: TextView
    private lateinit var assistHeard: TextView
    private lateinit var assistReply: TextView

    private lateinit var background: ImageView
    private lateinit var host: FrameLayout
    private lateinit var root: LinearLayout
    private lateinit var dashPage: View
    private lateinit var gridPage: View
    private lateinit var toggle: ImageView
    private lateinit var map: MapView
    private lateinit var recenter: ImageView
    private lateinit var mapStatus: TextView
    private lateinit var weatherIcon: ImageView
    private lateinit var weatherTemp: TextView
    private lateinit var weatherDesc: TextView
    private lateinit var dateLine: TextView
    private lateinit var lunarLine: TextView
    private lateinit var songArt: ImageView
    private lateinit var songTitle: TextView
    private lateinit var songArtist: TextView
    private lateinit var playButton: ImageView
    private lateinit var search: EditText
    private lateinit var gridTitle: TextView
    private val dockSlots = ArrayList<ImageView>()
    private val gridAdapter = GridAdapter()

    private val wallpaperFile: File get() = File(filesDir, "wallpaper.jpg")

    private val timeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = updateClock()
    }

    // Cắm USB / thẻ nhớ hoặc máy quét xong nhạc mới: đọc lại danh sách bài.
    private val storageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (local.hasPermission()) handler.postDelayed({ local.scan() }, 1500)
        }
    }

    private val packageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            intent?.data?.schemeSpecificPart?.let { repo.forget(it) }
            reloadApps()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        Ui.accent = Ui.ACCENTS[prefs.accent.coerceIn(0, Ui.ACCENTS.size - 1)]
        repo = AppRepo(this)
        media = MediaCenter(this) { updateMedia() }
        local = LocalPlayer(this) { updateMedia() }
        source = prefs.musicSource
        location = LocationHub(this) { updateLocation() }
        weather = Weather { updateWeather() }
        voice = VoiceInput(
            this,
            onPartial = { if (built) assistHeard.text = it },
            onFinal = { handleQuery(it) },
            onError = { finishAssistant(it, speak = false) }
        )
        speaker = try {
            TextToSpeech(this) { status ->
                if (status == TextToSpeech.SUCCESS) {
                    speakerReady = true
                    speaker?.language = Locale("vi", "VN")
                    speaker?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {}
                        override fun onDone(utteranceId: String?) {
                            handler.removeCallbacks(closeAssistant)
                            handler.postDelayed(closeAssistant, 2500)
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            handler.removeCallbacks(closeAssistant)
                            handler.postDelayed(closeAssistant, 5000)
                        }
                    })
                }
            }
        } catch (e: Exception) {
            null
        }
        pendingVoice = isVoiceIntent(intent)

        // Nền và khung chứa; giao diện chỉ được dựng khi đã biết vùng thực sự được cấp
        // (màn xe thường bị thanh điều khiển của hãng chiếm mất một phần).
        frame = FrameLayout(this)
        background = ImageView(this)
        frame.addView(background, FrameLayout.LayoutParams(-1, -1))
        applyWallpaper()
        host = FrameLayout(this).apply { fitsSystemWindows = true }
        frame.addView(host, FrameLayout.LayoutParams(-1, -1))
        setContentView(frame)
        host.addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
            val w = v.width - v.paddingLeft - v.paddingRight
            val h = v.height - v.paddingTop - v.paddingBottom
            if (w > 0 && h > 0 && (w != areaW || h != areaH)) {
                areaW = w
                areaH = h
                host.post { rebuild() }
            }
        }
        registerReceiver(packageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        })
        registerReceiver(storageReceiver, IntentFilter().apply {
            addAction(Intent.ACTION_MEDIA_SCANNER_FINISHED)
            addAction(Intent.ACTION_MEDIA_MOUNTED)
            addDataScheme("file")
        })
        reloadApps()
        if (local.hasPermission()) local.scan()

        if (!location.hasPermission() && !prefs.askedLocation) {
            prefs.askedLocation = true
            askLocation()
        }
    }

    override fun onDestroy() {
        unregisterReceiver(packageReceiver)
        unregisterReceiver(storageReceiver)
        local.release()
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            it.destroy()
        }
        web = null
        handler.removeCallbacks(closeAssistant)
        voice.stop()
        speaker?.shutdown()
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
        web?.onResume()
        media.start()
        location.start()
        updateLocation()
        updateWeather()
    }

    override fun onStop() {
        unregisterReceiver(timeReceiver)
        // Rời launcher (mở app khác) thì tạm dừng video.
        exitFullscreen()
        // Giữ câu đang đọc (ví dụ "Đang chỉ đường…") khi lệnh vừa mở app khác.
        if (built) hideAssistant(stopSpeech = false)
        web?.onPause()
        media.stop()
        location.stop()
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        updateClock()
        if (!prefs.askedDefault && !isDefaultHome()) {
            prefs.askedDefault = true
            AlertDialog.Builder(this)
                .setTitle("Đặt CarDash làm màn hình chính?")
                .setMessage("Khi đặt làm mặc định, bật máy hoặc bấm nút Home sẽ vào thẳng CarDash.")
                .setPositiveButton("Đặt ngay") { _, _ -> openHomeSettings() }
                .setNegativeButton("Để sau", null)
                .show()
        }
    }

    /** Bấm nút Home khi đang ở launcher: quay về trang tổng quan. */
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (isVoiceIntent(intent)) {
            if (built) startVoice() else pendingVoice = true
        } else if (built && intent?.hasCategory(Intent.CATEGORY_HOME) == true) {
            showPage(false)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Launcher không được thoát; nút Back chỉ đưa về trang tổng quan.
        val w = web
        when {
            fullscreenView != null -> exitFullscreen()
            built && assistPanel.visibility == View.VISIBLE -> hideAssistant()
            built && showGrid -> showPage(false)
            built && videoOn && w != null && w.canGoBack() -> w.goBack()
            built && topMode != TOP_MAP -> showVideo(false)
        }
    }

    /** Vào / ra chế độ chia đôi màn hình: dựng lại giao diện cho hợp. */
    override fun onMultiWindowModeChanged(isInMultiWindowMode: Boolean) {
        super.onMultiWindowModeChanged(isInMultiWindowMode)
        host.post { rebuild() }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == REQ_LOCATION) {
            location.start()
            updateLocation()
        }
        if (code == REQ_AUDIO) {
            if (local.hasPermission()) local.scan { local.resume() }
            else toast("Cần quyền đọc nhạc để phát nhạc trong máy")
        }
        if (code == REQ_MIC) {
            if (results.isNotEmpty() && results[0] == PackageManager.PERMISSION_GRANTED) startVoice()
            else toast("Cần quyền micro để dùng trợ lý giọng nói")
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        val uri = data?.data
        if (requestCode == REQ_WALLPAPER && resultCode == RESULT_OK && uri != null) importWallpaper(uri)
        if (requestCode == REQ_SPEECH && built) {
            val text = data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (resultCode == RESULT_OK && !text.isNullOrBlank()) {
                showAssistant("Đang xử lý…", text, "")
                handleQuery(text)
            }
        }
    }

    // ---------- Dựng giao diện ----------

    private fun dp(v: Float): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics).toInt()

    private fun u(v: Float): Int = (unit * v).toInt()

    private fun TextView.px(size: Float) = setTextSize(TypedValue.COMPLEX_UNIT_PX, size)

    private val radius: Float get() = unit * 3.6f
    private val hairline: Int get() = maxOf(1, dp(1f))

    /** Dựng lại toàn bộ giao diện theo vùng hiển thị hiện tại rồi đổ lại nội dung. */
    private fun rebuild() {
        if (areaW <= 0 || areaH <= 0) return
        val h = areaH - (prefs.padTop + prefs.padBottom) * (areaW / 50)
        split = Build.VERSION.SDK_INT >= 24 && isInMultiWindowMode
        landscape = areaW > h * 1.25f
        // Mọi kích thước tính theo "unit" sao cho đủ chỗ cả chiều ngang lẫn chiều dọc.
        unit = when {
            split && landscape -> minOf(areaW / 112f, h / 52f)
            landscape -> minOf(areaW / 120f, h / 62f)
            else -> minOf(areaW / 100f, h / 80f)
        }
        buildUi()
        built = true
        refreshSlots()
        refreshGrid()
        updateClock()
        updateMedia()
        updateLocation()
        updateWeather()
        if (pendingVoice) {
            pendingVoice = false
            startVoice()
        }
    }

    private fun buildUi() {
        val gap = u(1.5f)
        val pad = areaW / 50
        root = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            isFocusableInTouchMode = true
            setPadding(gap, gap + prefs.padTop * pad, gap, gap + prefs.padBottom * pad)
        }
        val content = FrameLayout(this)
        dashPage = buildDash()
        gridPage = buildGrid()
        content.addView(dashPage, FrameLayout.LayoutParams(-1, -1))
        content.addView(gridPage, FrameLayout.LayoutParams(-1, -1))
        val dock = buildDock()
        val dockSize = u(9.5f)
        if (landscape) {
            root.addView(dock, LinearLayout.LayoutParams(dockSize, -1).apply { rightMargin = gap })
            root.addView(content, LinearLayout.LayoutParams(0, -1, 1f))
        } else {
            root.addView(content, LinearLayout.LayoutParams(-1, 0, 1f))
            root.addView(dock, LinearLayout.LayoutParams(-1, dockSize).apply { topMargin = gap })
        }
        host.removeAllViews()
        host.addView(root, FrameLayout.LayoutParams(-1, -1))
        showPage(showGrid)
    }

    private fun applyWallpaper() {
        val bmp = if (prefs.wallpaperImage && wallpaperFile.exists()) {
            BitmapFactory.decodeFile(wallpaperFile.path)
        } else null
        if (bmp != null) {
            background.scaleType = ImageView.ScaleType.CENTER_CROP
            background.setImageBitmap(bmp)
        } else {
            background.scaleType = ImageView.ScaleType.FIT_XY
            background.setImageDrawable(Ui.wallpaper(prefs.wallpaper))
        }
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        background = Ui.glass(radius, hairline)
    }

    private fun iconButton(kind: Int, size: Int): ImageView = ImageView(this).apply {
        setImageDrawable(Glyph(kind))
        background = Ui.pressable(0x00000000, size / 2f)
        val pad = size / 5
        setPadding(pad, pad, pad, pad)
        isClickable = true
    }

    private fun buildDock(): View {
        val dock = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.VERTICAL else LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            background = Ui.glass(radius, hairline)
            val pad = u(0.9f)
            setPadding(pad, pad, pad, pad)
        }
        val cell = u(7.4f)
        toggle = iconButton(Glyph.GRID, cell).apply {
            contentDescription = "Chuyển giữa trang chính và danh sách ứng dụng"
            setOnClickListener { showPage(!showGrid) }
            setOnLongClickListener { openSettings(); true }
        }
        dock.addView(toggle, LinearLayout.LayoutParams(cell, cell))

        // Màn ngang thấp có thể không đủ chỗ cho cả 8 ô.
        val room = if (landscape) ((areaH / unit - 13f) / 8.5f).toInt() else Prefs.SLOTS
        val count = room.coerceIn(3, Prefs.SLOTS)
        dockSlots.clear()
        for (i in 0 until count) {
            val slot = ImageView(this).apply {
                background = Ui.pressable(0x00000000, cell * 0.225f)
                setOnClickListener { onSlotClick(i) }
                setOnLongClickListener { onSlotLongClick(i); true }
            }
            dockSlots.add(slot)
            // Mỗi ô nằm giữa một khoang chia đều để các icon giãn cách bằng nhau.
            val bay = FrameLayout(this)
            bay.addView(slot, FrameLayout.LayoutParams(cell, cell, Gravity.CENTER))
            dock.addView(
                bay,
                if (landscape) LinearLayout.LayoutParams(-1, 0, 1f) else LinearLayout.LayoutParams(0, -1, 1f)
            )
        }
        return dock
    }

    private fun buildDash(): View {
        val gap = u(1.5f)
        val dash = LinearLayout(this).apply {
            orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        }
        mapCard = buildMapCard()
        todayCard = if (split && landscape) buildTodayStrip() else buildTodayCard()
        val music = buildMusicCard()

        // Khung lớn: bản đồ (hoặc video), lớp YouTube, bảng app video cửa sổ nổi và bảng trợ lý.
        bigSlot = FrameLayout(this)
        videoLayer = buildVideoLayer()
        externalPanel = buildExternalPanel()
        bigSlot.addView(videoLayer, FrameLayout.LayoutParams(-1, -1))
        bigSlot.addView(externalPanel, FrameLayout.LayoutParams(-1, -1))
        val m = u(1.8f)
        bigSlot.addView(
            buildAssistPanel(),
            FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(m, m, m, m) }
        )
        // Khung nhỏ: thẻ "Hôm nay", hoặc bản đồ thu nhỏ khi đang xem video.
        smallSlot = FrameLayout(this)
        if (landscape && split) {
            // Nửa màn hình chia đôi: bản đồ bên trái, bên phải là dòng giờ/thời tiết gọn và thẻ nhạc.
            val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            side.addView(
                smallSlot,
                if (topMode == TOP_MAP) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, 0, 0.8f)
            )
            side.addView(music, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = gap })
            dash.addView(bigSlot, LinearLayout.LayoutParams(0, -1, 1f))
            dash.addView(side, LinearLayout.LayoutParams(u(46f), -1).apply { leftMargin = gap })
        } else if (landscape) {
            val side = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            side.addView(smallSlot, LinearLayout.LayoutParams(-1, 0, 1f))
            side.addView(music, LinearLayout.LayoutParams(-1, 0, 1f).apply { topMargin = gap })
            dash.addView(bigSlot, LinearLayout.LayoutParams(0, -1, 1f))
            dash.addView(side, LinearLayout.LayoutParams(u(50f), -1).apply { leftMargin = gap })
        } else {
            // Hàng thẻ cao vừa đủ nội dung; phần còn lại dành hết cho bản đồ.
            val rowHeight = (areaH * 0.30f).toInt().coerceIn(u(28f), u(36f))
            val row = LinearLayout(this)
            row.addView(smallSlot, LinearLayout.LayoutParams(0, -1, 1f))
            row.addView(music, LinearLayout.LayoutParams(0, -1, 1f).apply { leftMargin = gap })
            dash.addView(bigSlot, LinearLayout.LayoutParams(-1, 0, 1f))
            dash.addView(row, LinearLayout.LayoutParams(-1, rowHeight).apply { topMargin = gap })
        }
        placeCards()
        return dash
    }

    /**
     * Xếp thẻ theo chế độ: bình thường bản đồ ở khung lớn, thời tiết ở khung nhỏ;
     * khi xem video thì video chiếm khung lớn, bản đồ thu vào khung nhỏ và thẻ thời tiết được ẩn.
     */
    private fun placeCards() {
        val small = topMode != TOP_MAP
        (mapCard.parent as? ViewGroup)?.removeView(mapCard)
        (todayCard.parent as? ViewGroup)?.removeView(todayCard)
        if (small) {
            smallSlot.addView(mapCard, FrameLayout.LayoutParams(-1, -1))
        } else {
            bigSlot.addView(mapCard, 0, FrameLayout.LayoutParams(-1, -1))
            smallSlot.addView(todayCard, FrameLayout.LayoutParams(-1, -1))
        }
        if (split && landscape) {
            // Chia đôi màn: dòng thời tiết gọn thì cao vừa chữ, bản đồ nhỏ thì cần chỗ hơn.
            (smallSlot.layoutParams as? LinearLayout.LayoutParams)?.let {
                it.height = if (small) 0 else -2
                it.weight = if (small) 0.8f else 0f
                smallSlot.layoutParams = it
            }
        }
        videoLayer.visibility = if (topMode == TOP_WEB) View.VISIBLE else View.GONE
        externalPanel.visibility = if (topMode == TOP_EXTERNAL) View.VISIBLE else View.GONE
        for (v in mapControls) v.visibility = if (small) View.GONE else View.VISIBLE
        updateLocation()
    }

    private fun buildMapCard(): View {
        val card = FrameLayout(this).apply { background = Ui.glass(radius, hairline) }
        Ui.clipRound(card, radius)
        mapControls.clear()
        val m = u(1.8f)
        val btn = u(8.5f)

        map = MapView(this).apply {
            accent = Ui.accent
            headingUp = prefs.headingUp
            // Bản đồ thu nhỏ (đang xem video): chạm để phóng to lại.
            onTap = { if (topMode != TOP_MAP) showVideo(false) else openMaps() }
            onFollowChanged = { recenter.visibility = if (it) View.GONE else View.VISIBLE }
            onOfflineChanged = { updateLocation() }
        }
        card.addView(map, FrameLayout.LayoutParams(-1, -1))

        // Ô tìm kiếm: mở Google Maps để nhập điểm đến.
        val find = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            background = Ui.pressable(0xF01C2029.toInt(), btn / 2f)
            setPadding(u(1.2f), 0, u(3.5f), 0)
            setOnClickListener { openMaps() }
            addView(
                ImageView(context).apply { setImageDrawable(Glyph(Glyph.SEARCH, Ui.accent)) },
                LinearLayout.LayoutParams(u(6f), u(6f))
            )
            addView(
                Ui.text(context, 16f).apply { px(unit * 3.4f); text = "Tìm kiếm" },
                LinearLayout.LayoutParams(-2, -2).apply { leftMargin = u(1f) }
            )
        }
        val tube = iconButton(Glyph.PLAY, btn).apply {
            setImageDrawable(Glyph(Glyph.PLAY, 0xFFFFFFFF.toInt()))
            background = Ui.pressable(0xF0E53935.toInt(), btn / 2f)
            contentDescription = "Xem YouTube"
            setOnClickListener { playVideo() }
            setOnLongClickListener { chooseVideoMode(); true }
        }
        val topRow = LinearLayout(this)
        topRow.addView(find, LinearLayout.LayoutParams(-2, btn))
        topRow.addView(tube, LinearLayout.LayoutParams(btn, btn).apply { leftMargin = u(1.2f) })
        card.addView(topRow, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START).apply {
            setMargins(m, m, m, m)
        })
        mapControls.add(topRow)

        // Mất mạng: hiện hướng xe bằng chữ ngay dưới hàng nút.
        headingChip = Ui.text(this, 13f, center = true).apply {
            px(unit * 2.9f)
            background = Ui.rounded(0xF01C2029.toInt(), u(3.5f).toFloat()).apply { setStroke(hairline, 0xFFFFB300.toInt()) }
            setPadding(u(2.5f), u(1.2f), u(2.5f), u(1.2f))
            visibility = View.GONE
        }
        card.addView(headingChip, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = m + btn + u(1.5f)
        })

        recenter = iconButton(Glyph.TARGET, btn).apply {
            background = Ui.pressable(0xF01C2029.toInt(), btn / 2f)
            contentDescription = "Về vị trí hiện tại"
            visibility = View.GONE
            setOnClickListener { map.recenter() }
        }
        card.addView(recenter, FrameLayout.LayoutParams(btn, btn, Gravity.BOTTOM or Gravity.END).apply {
            setMargins(m, m, m, m)
        })

        // Nút gọi trợ lý giọng nói; nhấn giữ để gõ yêu cầu bằng chữ.
        val mic = iconButton(Glyph.MIC, btn).apply {
            setImageDrawable(Glyph(Glyph.MIC, 0xFF0B0E13.toInt()))
            background = Ui.pressable(Ui.accent, btn / 2f)
            contentDescription = "Trợ lý giọng nói"
            setOnClickListener { startVoice() }
            setOnLongClickListener { askByText(); true }
        }
        card.addView(mic, FrameLayout.LayoutParams(btn, btn, Gravity.TOP or Gravity.END).apply {
            setMargins(m, m, m, m)
        })
        mapControls.add(mic)

        val zoom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(0xF01C2029.toInt(), btn / 2f)
            addView(iconButton(Glyph.PLUS, btn).apply {
                contentDescription = "Phóng to"
                setOnClickListener { map.zoomBy(1) }
            }, LinearLayout.LayoutParams(btn, btn))
            addView(iconButton(Glyph.MINUS, btn).apply {
                contentDescription = "Thu nhỏ"
                setOnClickListener { map.zoomBy(-1) }
            }, LinearLayout.LayoutParams(btn, btn))
        }
        card.addView(zoom, FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.START).apply {
            setMargins(m, m, m, m)
        })
        mapControls.add(zoom)

        // Dòng trạng thái: chuyến đi, hoặc nhắc cấp quyền / chờ GPS.
        mapStatus = Ui.text(this, 13f, center = true).apply {
            px(unit * 2.9f)
            background = Ui.pressable(0xF01C2029.toInt(), u(3.5f).toFloat())
            setPadding(u(2.5f), u(1.4f), u(2.5f), u(1.4f))
            setOnClickListener { if (!location.hasPermission()) askLocation() }
            setOnLongClickListener {
                if (location.tripMeters > 0) {
                    location.resetTrip()
                    toast("Đã đặt lại chuyến đi")
                }
                true
            }
        }
        card.addView(
            mapStatus,
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                setMargins(m, m, m, m + u(2.5f))
            }
        )

        card.addView(
            Ui.text(this, 9f, 0x99FFFFFF.toInt()).apply { px(unit * 1.7f); text = "© OpenStreetMap" },
            FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                bottomMargin = u(0.6f)
            }
        )
        return card
    }

    /** Bảng hiện ở khung lớn khi app video ngoài đang chạy trong cửa sổ nổi phía trên. */
    private fun buildExternalPanel(): View {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = Ui.glass(radius, hairline)
            setPadding(u(4f), u(3f), u(4f), u(3f))
        }
        panel.addView(ImageView(this).apply {
            setImageDrawable(Glyph(Glyph.PLAY, 0xFFFFFFFF.toInt()))
            background = Ui.rounded(0xFFE53935.toInt(), u(5f).toFloat())
            setPadding(u(2f), u(2f), u(2f), u(2f))
        }, LinearLayout.LayoutParams(u(10f), u(10f)))
        externalTitle = Ui.text(this, 18f, bold = true, center = true).apply {
            px(unit * 3.6f)
            text = videoAppName() + " đang mở ở cửa sổ nổi"
        }
        panel.addView(externalTitle, LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(2f) })
        panel.addView(Ui.text(this, 14f, Ui.TEXT_DIM, lines = 3, center = true).apply {
            px(unit * 2.8f)
            text = "Nếu cửa sổ bị che hoặc đã đóng, bấm \"Mở lại\". Chạm bản đồ nhỏ để quay về bản đồ lớn."
        }, LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(1f) })
        val row = LinearLayout(this).apply { gravity = Gravity.CENTER }
        fun action(label: String, color: Int, click: () -> Unit) = Ui.text(this, 15f, bold = true, center = true).apply {
            px(unit * 3f)
            text = label
            background = Ui.pressable(color, u(4f).toFloat())
            setPadding(u(3.5f), 0, u(3.5f), 0)
            setOnClickListener { click() }
        }
        val h = u(8.5f)
        row.addView(action("Mở lại", 0xFFE53935.toInt()) { videoApp()?.let { launchFloating(it) } }, LinearLayout.LayoutParams(-2, h))
        row.addView(action("Toàn màn hình", 0x33FFFFFF) {
            videoApp()?.let { pkg -> packageManager.getLaunchIntentForPackage(pkg)?.let { open(it) } }
        }, LinearLayout.LayoutParams(-2, h).apply { leftMargin = u(1.5f) })
        row.addView(action("Về bản đồ", 0x33FFFFFF) { showVideo(false) }, LinearLayout.LayoutParams(-2, h).apply { leftMargin = u(1.5f) })
        panel.addView(row, LinearLayout.LayoutParams(-2, -2).apply { topMargin = u(2.5f) })
        return panel
    }

    /** Bảng trợ lý phủ phần dưới khung bản đồ: trạng thái, câu vừa nghe, câu trả lời. */
    private fun buildAssistPanel(): View {
        val wasOpen = built && assistPanel.visibility == View.VISIBLE
        val old = if (built) Triple(assistStatus.text, assistHeard.text, assistReply.text) else null
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Ui.rounded(0xF50E1116.toInt(), unit * 3f).apply { setStroke(hairline, Ui.accent) }
            setPadding(u(2.5f), u(1.5f), u(1.5f), u(2.2f))
            isClickable = true
            visibility = if (wasOpen) View.VISIBLE else View.GONE
        }
        val head = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        assistStatus = Ui.text(this, 15f, Ui.accent, bold = true).apply { px(unit * 3.1f) }
        head.addView(assistStatus, LinearLayout.LayoutParams(0, -2, 1f))
        val small = u(7f)
        head.addView(iconButton(Glyph.MIC, small).apply {
            contentDescription = "Nói lại"
            setOnClickListener { startVoice() }
        }, LinearLayout.LayoutParams(small, small))
        head.addView(iconButton(Glyph.CLOSE, small).apply {
            contentDescription = "Đóng trợ lý"
            setOnClickListener { hideAssistant() }
        }, LinearLayout.LayoutParams(small, small))
        panel.addView(head, LinearLayout.LayoutParams(-1, -2))
        assistHeard = Ui.text(this, 14f, Ui.TEXT_DIM, lines = 2).apply { px(unit * 2.9f) }
        assistReply = Ui.text(this, 16f, lines = 6).apply {
            px(unit * 3.3f)
            setLineSpacing(0f, 1.15f)
        }
        panel.addView(assistHeard, LinearLayout.LayoutParams(-1, -2))
        panel.addView(assistReply, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(1f) })
        if (old != null) {
            assistStatus.text = old.first
            assistHeard.text = old.second
            assistReply.text = old.third
        }
        assistPanel = panel
        return panel
    }

    /** Lớp YouTube: dải nút hẹp bên trái, trang YouTube bên phải. */
    private fun buildVideoLayer(): View {
        val layer = LinearLayout(this).apply { background = Ui.rounded(0xFF000000.toInt(), radius) }
        Ui.clipRound(layer, radius)
        val btn = u(8.5f)
        val strip = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(0xFF12151B.toInt())
            setPadding(u(0.6f), u(1.2f), u(0.6f), u(1.2f))
        }
        strip.addView(iconButton(Glyph.CLOSE, btn).apply {
            contentDescription = "Về bản đồ"
            setOnClickListener { showVideo(false) }
        }, LinearLayout.LayoutParams(btn, btn))
        strip.addView(iconButton(Glyph.BACK, btn).apply {
            contentDescription = "Trang trước"
            setOnClickListener { web?.let { if (it.canGoBack()) it.goBack() } }
        }, LinearLayout.LayoutParams(btn, btn).apply { topMargin = u(1f) })
        strip.addView(iconButton(Glyph.PLAY, btn).apply {
            setImageDrawable(Glyph(Glyph.PLAY, 0xFFE53935.toInt()))
            contentDescription = "Trang chủ YouTube"
            setOnClickListener { web?.loadUrl(YOUTUBE_HOME) }
        }, LinearLayout.LayoutParams(btn, btn).apply { topMargin = u(1f) })
        strip.addView(iconButton(Glyph.MIC, btn).apply {
            setImageDrawable(Glyph(Glyph.MIC, Ui.accent))
            contentDescription = "Trợ lý giọng nói"
            setOnClickListener { startVoice() }
            setOnLongClickListener { askByText(); true }
        }, LinearLayout.LayoutParams(btn, btn).apply { topMargin = u(1f) })
        layer.addView(strip, LinearLayout.LayoutParams(-2, -1))

        webHolder = FrameLayout(this)
        web?.let {
            (it.parent as? ViewGroup)?.removeView(it)
            webHolder.addView(it, FrameLayout.LayoutParams(-1, -1))
        }
        layer.addView(webHolder, LinearLayout.LayoutParams(0, -1, 1f))
        return layer
    }

    /**
     * Bật / tắt YouTube trong khung lớn (bản đồ thu vào khung nhỏ).
     * Video vẫn chạy tiếp khi về bản đồ.
     */
    private fun showVideo(on: Boolean) {
        if (on && web == null) {
            try {
                val created = createWeb()
                web = created
                webHolder.addView(created, FrameLayout.LayoutParams(-1, -1))
                created.loadUrl(YOUTUBE_HOME)
            } catch (e: Exception) {
                // Máy thiếu thành phần WebView của hệ thống.
                toast("Máy này không mở được YouTube trong launcher")
                return
            }
        }
        topMode = if (on) TOP_WEB else TOP_MAP
        if (built) placeCards()
    }

    /** Nút Play trên bản đồ: mở video theo kiểu đã chọn trong cài đặt. */
    private fun playVideo() {
        val mode = prefs.videoMode
        if (mode == VIDEO_WEB) {
            showVideo(true)
            return
        }
        val pkg = videoApp()
        if (pkg == null) {
            toast("Chưa cài app YouTube nên mở YouTube ngay trong CarDash")
            showVideo(true)
            return
        }
        val launchIntent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        // Đang chia đôi, hoặc chọn kiểu chia đôi: app lên nửa trên, CarDash ở nửa dưới.
        if (mode == VIDEO_SPLIT || split) {
            launchTop(launchIntent)
            return
        }
        if (mode == VIDEO_FULL) {
            open(launchIntent)
            return
        }
        if (!freeformSupported()) {
            // Máy không có cửa sổ nổi (ví dụ Android 8 bị khoá ADB): mở app toàn màn hình.
            packageManager.getLaunchIntentForPackage(pkg)?.let { open(it) }
            return
        }
        topMode = TOP_EXTERNAL
        externalTitle.text = appLabel(pkg) + " đang mở ở cửa sổ nổi"
        placeCards()
        bigSlot.post { launchFloating(pkg) }
    }

    /** App video sẽ mở: app anh đã chọn, nếu chưa chọn (hoặc đã gỡ) thì app cài sẵn đầu tiên theo thứ tự ưu tiên. */
    private fun videoApp(): String? =
        prefs.videoApp.takeIf { it.isNotEmpty() && installed(it) }
            ?: VIDEO_APPS.firstOrNull { installed(it) }

    private fun videoAppName(): String = videoApp()?.let { appLabel(it) } ?: "app video"

    /**
     * Mở app ở nửa trên màn hình chia đôi (CarDash xuống nửa dưới).
     * Android 8 dùng lệnh nội bộ "ngăn ghép trên" (stack 3), Android 9 dùng chế độ cửa sổ "chia đôi chính" (3).
     * Máy không cho thì mở toàn màn hình như bình thường.
     */
    private fun launchTop(intent: Intent) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options = ActivityOptions.makeBasic()
        var ok = false
        val cls = ActivityOptions::class.java
        try {
            if (Build.VERSION.SDK_INT >= 28) {
                cls.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType).invoke(options, 3)
            } else {
                cls.getMethod("setLaunchStackId", Int::class.javaPrimitiveType).invoke(options, 3)
            }
            ok = true
        } catch (e: Throwable) {
            // Hệ thống chặn lệnh nội bộ.
        }
        try {
            // 0 = ghép ở trên / bên trái.
            cls.getMethod("setDockCreateMode", Int::class.javaPrimitiveType).invoke(options, 0)
        } catch (e: Throwable) {
            // Không có cũng được.
        }
        if (!ok) {
            open(intent)
            return
        }
        try {
            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            open(intent)
        }
    }

    /** Mở app bản đồ / video: chia đôi nếu đang chia đôi hoặc đã chọn kiểu chia đôi, không thì toàn màn hình. */
    private fun openSide(intent: Intent) {
        if (split || prefs.videoMode == VIDEO_SPLIT) launchTop(intent) else open(intent)
    }

    private fun freeformSupported(): Boolean =
        packageManager.hasSystemFeature(PackageManager.FEATURE_FREEFORM_WINDOW_MANAGEMENT) ||
            Settings.Global.getInt(contentResolver, "enable_freeform_support", 0) != 0

    /** Mở app video thành cửa sổ nổi đặt đúng vào khung lớn, bản đồ nhỏ và nhạc vẫn thấy bên dưới. */
    private fun launchFloating(pkg: String) {
        val intent = packageManager.getLaunchIntentForPackage(pkg) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val at = IntArray(2)
        bigSlot.getLocationOnScreen(at)
        val bounds = Rect(at[0], at[1], at[0] + bigSlot.width, at[1] + bigSlot.height)
        val options = ActivityOptions.makeBasic()
        if (Build.VERSION.SDK_INT >= 24) options.setLaunchBounds(bounds)
        try {
            // Android 9 trở lên cần nói rõ chế độ cửa sổ nổi (5 = FREEFORM); máy không cho thì bỏ qua.
            ActivityOptions::class.java.getMethod("setLaunchWindowingMode", Int::class.javaPrimitiveType)
                .invoke(options, 5)
        } catch (e: Throwable) {
            // Máy cũ hoặc hệ thống chặn: chỉ dùng khung vị trí ở trên.
        }
        try {
            startActivity(intent, options.toBundle())
        } catch (e: Exception) {
            toast("Không mở được " + appLabel(pkg) + " ở cửa sổ nổi")
            showVideo(false)
        }
    }

    private fun chooseVideoMode() {
        val app = videoAppName()
        val names = arrayOf(
            "YouTube ngay trong CarDash (ổn định)",
            "$app cửa sổ nổi (thử nghiệm, cần lệnh ADB)",
            "$app toàn màn hình",
            "$app ở nửa trên, CarDash nửa dưới (chia đôi)",
            "Chọn app video (YouTube, LibreTube, NewPipe…)"
        )
        AlertDialog.Builder(this)
            .setTitle("Nút Play mở video bằng")
            .setSingleChoiceItems(names, prefs.videoMode.coerceIn(0, 3)) { d, which ->
                d.dismiss()
                if (which == 4) {
                    pickVideoApp()
                    return@setSingleChoiceItems
                }
                prefs.videoMode = which
                if (which != VIDEO_WEB && videoApp() == null) {
                    toast("Chưa cài app YouTube nào trên đầu xe")
                }
                if (which == VIDEO_FLOAT && !freeformSupported()) {
                    AlertDialog.Builder(this)
                        .setTitle("Cần bật cửa sổ nổi")
                        .setMessage(
                            "Đầu xe chưa bật chế độ cửa sổ nổi. Dùng Bugjaeger (hoặc máy tính) chạy 2 lệnh:\n\n" +
                                "settings put global enable_freeform_support 1\n" +
                                "settings put global force_resizable_activities 1\n\n" +
                                "rồi khởi động lại đầu xe. Chưa bật thì nút Play vẫn mở YouTube trong CarDash."
                        )
                        .setPositiveButton("Đã hiểu", null)
                        .show()
                }
            }
            .show()
    }

    /** Chọn app video khi máy cài nhiều app; "Tự chọn" theo thứ tự YouTube → LibreTube → NewPipe → SmartTube. */
    private fun pickVideoApp() {
        val apps = VIDEO_APPS.filter { installed(it) }
        if (apps.isEmpty()) {
            toast("Chưa cài app YouTube nào trên đầu xe")
            return
        }
        val names = arrayOf("Tự chọn (" + appLabel(apps[0]) + ")") + apps.map { appLabel(it) }.toTypedArray()
        val current = apps.indexOf(prefs.videoApp) + 1
        AlertDialog.Builder(this)
            .setTitle("App video cho nút Play")
            .setSingleChoiceItems(names, current) { d, which ->
                prefs.videoApp = if (which == 0) "" else apps[which - 1]
                d.dismiss()
                chooseVideoMode()
            }
            .show()
    }

    @android.annotation.SuppressLint("SetJavaScriptEnabled")
    private fun createWeb(): WebView = WebView(this).apply {
        setBackgroundColor(0xFF000000.toInt())
        settings.javaScriptEnabled = true
        settings.domStorageEnabled = true
        settings.mediaPlaybackRequiresUserGesture = false
        CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
        webViewClient = object : WebViewClient() {
            // Chỉ đi tiếp các trang web thường; chặn liên kết đòi mở app khác.
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                val scheme = request.url.scheme
                return scheme != "http" && scheme != "https"
            }
        }
        webChromeClient = object : WebChromeClient() {
            // Nút toàn màn hình của trình phát: phủ video lên toàn bộ vùng launcher.
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                if (fullscreenView != null) {
                    callback.onCustomViewHidden()
                    return
                }
                view.setBackgroundColor(0xFF000000.toInt())
                fullscreenView = view
                fullscreenCallback = callback
                frame.addView(view, FrameLayout.LayoutParams(-1, -1))
            }

            override fun onHideCustomView() = exitFullscreen()
        }
    }

    private fun exitFullscreen() {
        val view = fullscreenView ?: return
        frame.removeView(view)
        fullscreenView = null
        fullscreenCallback?.onCustomViewHidden()
        fullscreenCallback = null
    }

    /** Dòng "Hôm nay" gọn cho lúc chia đôi màn hình: icon, nhiệt độ, ngày, lịch âm, thời tiết. */
    private fun buildTodayStrip(): View {
        val card = card().apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(u(2f), u(1.4f), u(2f), u(1.4f))
            setOnClickListener {
                location.last?.let { weather.refresh(it.latitude, it.longitude, force = true) }
            }
        }
        weatherIcon = ImageView(this)
        card.addView(weatherIcon, LinearLayout.LayoutParams(u(7f), u(7f)))
        weatherTemp = Ui.text(this, 26f).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            px(unit * 5.6f)
        }
        card.addView(weatherTemp, LinearLayout.LayoutParams(-2, -2).apply { leftMargin = u(1f) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        dateLine = Ui.text(this, 14f, bold = true).apply { px(unit * 2.7f) }
        lunarLine = Ui.text(this, 12f, Ui.TEXT_DIM).apply { px(unit * 2.3f) }
        weatherDesc = Ui.text(this, 12f, Ui.TEXT_DIM).apply { px(unit * 2.3f) }
        col.addView(dateLine, LinearLayout.LayoutParams(-1, -2))
        col.addView(lunarLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.3f) })
        col.addView(weatherDesc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.3f) })
        card.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = u(1.6f) })
        return card
    }

    /** Thẻ "Hôm nay": thời tiết ở trên, thứ ngày và lịch âm ở dưới. */
    private fun buildTodayCard(): View {
        val card = card().apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(u(2.5f), u(2f), u(2.5f), u(2f))
            setOnClickListener {
                val loc = location.last
                if (loc == null) {
                    if (!location.hasPermission()) askLocation() else toast("Chưa có vị trí để xem thời tiết")
                } else {
                    weather.refresh(loc.latitude, loc.longitude, force = true)
                    toast("Đang cập nhật thời tiết")
                }
            }
        }
        val top = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        weatherIcon = ImageView(this)
        top.addView(weatherIcon, LinearLayout.LayoutParams(u(11f), u(11f)))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        weatherTemp = Ui.text(this, 36f).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            px(unit * 8.4f)
        }
        weatherDesc = Ui.text(this, 13f, Ui.TEXT_DIM).apply { px(unit * 2.6f) }
        col.addView(weatherTemp, LinearLayout.LayoutParams(-2, -2))
        col.addView(weatherDesc, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.5f) })
        top.addView(col, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = u(1.5f) })
        card.addView(top, LinearLayout.LayoutParams(-1, -2))

        dateLine = Ui.text(this, 16f, bold = true).apply { px(unit * 3.3f) }
        lunarLine = Ui.text(this, 13f, Ui.TEXT_DIM).apply { px(unit * 2.7f) }
        card.addView(dateLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(1.6f) })
        card.addView(lunarLine, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.6f) })
        return card
    }

    /**
     * Thẻ nhạc nhiều nguồn: dòng trên ghi nguồn đang chọn và các chấm trang,
     * vuốt ngang (hoặc chạm dòng nguồn) để đổi: nhạc trong máy → Bluetooth → YouTube Music.
     */
    private fun buildMusicCard(): View {
        val card = SwipeFrame(this).apply { background = Ui.glass(radius, hairline) }
        musicSwipe = card
        card.onSwipe = { switchSource(it) }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(u(2.2f), u(1.4f), u(2.2f), u(1.6f))
        }
        card.addView(body, FrameLayout.LayoutParams(-1, -1))

        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { switchSource(1) }
        }
        sourceIcon = ImageView(this)
        header.addView(sourceIcon, LinearLayout.LayoutParams(u(4f), u(4f)))
        sourceLabel = Ui.text(this, 12f, Ui.accent, bold = true).apply { px(unit * 2.4f) }
        header.addView(sourceLabel, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = u(0.8f) })
        sourceDots = LinearLayout(this).apply { gravity = Gravity.CENTER_VERTICAL }
        header.addView(sourceDots, LinearLayout.LayoutParams(-2, -2))
        body.addView(header, LinearLayout.LayoutParams(-1, u(4.4f)))

        val info = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { onMusicInfo() }
            setOnLongClickListener { openSourceApp(); true }
        }
        val artSize = u(10.5f)
        songArt = ImageView(this).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = Ui.rounded(0x26FFFFFF, unit * 2.2f)
        }
        Ui.clipRound(songArt, unit * 2.2f)
        info.addView(songArt, LinearLayout.LayoutParams(artSize, artSize))
        val text = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        songTitle = Ui.text(this, 17f, bold = true, lines = 2).apply { px(unit * 3.2f) }
        songArtist = Ui.text(this, 13f, Ui.TEXT_DIM).apply { px(unit * 2.6f) }
        text.addView(songTitle, LinearLayout.LayoutParams(-1, -2))
        text.addView(songArtist, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.6f) })
        info.addView(text, LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = u(1.8f) })
        body.addView(info, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(0.8f) })

        val btn = u(8.5f)
        val controls = LinearLayout(this).apply { gravity = Gravity.CENTER }
        val prev = iconButton(Glyph.PREV, btn).apply {
            contentDescription = "Bài trước"
            setOnClickListener { musicPrevious() }
        }
        playButton = ImageView(this).apply {
            background = Ui.pressable(Ui.accent, btn / 2f)
            setPadding(btn / 2, btn / 5, btn / 2, btn / 5)
            contentDescription = "Phát hoặc tạm dừng"
            setOnClickListener { musicPlayPause() }
            setOnLongClickListener {
                if (source == SRC_LOCAL) {
                    local.shuffle = !local.shuffle
                    toast(if (local.shuffle) "Bật phát ngẫu nhiên" else "Tắt phát ngẫu nhiên, phát lần lượt")
                }
                true
            }
        }
        val next = iconButton(Glyph.NEXT, btn).apply {
            contentDescription = "Bài kế"
            setOnClickListener { musicNext() }
        }
        controls.addView(prev, LinearLayout.LayoutParams(btn, btn))
        controls.addView(playButton, LinearLayout.LayoutParams((btn * 1.7f).toInt(), btn).apply {
            leftMargin = u(2f); rightMargin = u(2f)
        })
        controls.addView(next, LinearLayout.LayoutParams(btn, btn))
        body.addView(controls, LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(1.2f) })
        return card
    }

    private fun buildGrid(): View {
        val page = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(u(1.5f), 0, 0, u(1.5f))
        }
        gridTitle = Ui.text(this, 22f, bold = true).apply { px(unit * 4.6f) }
        header.addView(gridTitle, LinearLayout.LayoutParams(0, -2, 1f))

        val bar = u(9f)
        search = EditText(this).apply {
            hint = "Tìm ứng dụng"
            setHintTextColor(Ui.TEXT_DIM)
            setTextColor(Ui.TEXT)
            px(unit * 3.4f)
            setSingleLine()
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            background = Ui.glass(bar / 2f, hairline)
            setPadding(u(3f), 0, u(3f), 0)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString()?.trim() ?: ""
                    refreshGrid()
                }
            })
        }
        header.addView(search, LinearLayout.LayoutParams(u(40f), bar))
        val gear = iconButton(Glyph.GEAR, bar).apply {
            background = Ui.glass(bar / 2f, hairline)
            contentDescription = "Cài đặt"
            setOnClickListener { openSettings() }
        }
        header.addView(gear, LinearLayout.LayoutParams(bar, bar).apply { leftMargin = u(1.5f) })
        page.addView(header, LinearLayout.LayoutParams(-1, -2))

        val panel = FrameLayout(this).apply { background = Ui.glass(radius, hairline) }
        Ui.clipRound(panel, radius)
        val grid = GridView(this).apply {
            numColumns = GridView.AUTO_FIT
            columnWidth = u(21f)
            stretchMode = GridView.STRETCH_COLUMN_WIDTH
            verticalSpacing = u(1f)
            selector = Ui.pressable(0x00000000, unit * 3f)
            isVerticalScrollBarEnabled = false
            clipToPadding = false
            setPadding(u(1f), u(1f), u(1f), u(1f))
            adapter = gridAdapter
            setOnItemClickListener { _, _, pos, _ -> launch(visibleApps[pos]) }
            setOnItemLongClickListener { _, _, pos, _ -> openAppMenu(visibleApps[pos]); true }
        }
        panel.addView(grid, FrameLayout.LayoutParams(-1, -1))
        page.addView(panel, LinearLayout.LayoutParams(-1, 0, 1f))
        return page
    }

    private inner class GridAdapter : BaseAdapter() {
        override fun getCount() = visibleApps.size
        override fun getItem(position: Int) = visibleApps[position]
        override fun getItemId(position: Int) = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
            val cell = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(u(0.5f), u(1.6f), u(0.5f), u(1.2f))
                val size = u(13.5f)
                addView(ImageView(context), LinearLayout.LayoutParams(size, size))
                addView(
                    Ui.text(context, 13f, lines = 2, center = true).apply {
                        px(unit * 2.8f)
                        minLines = 2
                    },
                    LinearLayout.LayoutParams(-1, -2).apply { topMargin = u(1.1f) }
                )
            }
            val app = visibleApps[position]
            repo.bind(cell.getChildAt(0) as ImageView, app)
            (cell.getChildAt(1) as TextView).apply {
                text = app.label
                alpha = if (app.key in prefs.hidden) 0.45f else 1f
            }
            return cell
        }
    }

    // ---------- Cập nhật nội dung ----------

    private fun showPage(grid: Boolean) {
        showGrid = grid
        dashPage.visibility = if (grid) View.GONE else View.VISIBLE
        gridPage.visibility = if (grid) View.VISIBLE else View.GONE
        toggle.setImageDrawable(Glyph(if (grid) Glyph.DASH else Glyph.GRID))
        if (!grid) {
            if (search.text.isNotEmpty()) search.setText("")
            hideKeyboard()
        }
    }

    private fun hideKeyboard() {
        if (!built) return
        search.clearFocus()
        root.requestFocus()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager)
            .hideSoftInputFromWindow(root.windowToken, 0)
    }

    private fun updateClock() {
        if (!built) return
        val now = Date()
        val vi = Locale("vi", "VN")
        dateLine.text = SimpleDateFormat("EEEE, d MMMM", vi).format(now)
            .replaceFirstChar { it.titlecase(vi) }
        val cal = Calendar.getInstance()
        val l = Lunar.of(
            cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.YEAR)
        )
        lunarLine.text = "Âm lịch " + l.d + "/" + l.m + (if (l.leap) " nhuận" else "")
    }

    private fun updateLocation() {
        if (!built) return
        val loc = location.last
        location.bearing?.let { lastBearing = it }
        if (loc != null) {
            map.setLocation(loc.latitude, loc.longitude, location.bearing)
            weather.refresh(loc.latitude, loc.longitude)
        }
        val compact = topMode != TOP_MAP
        val status = when {
            !location.hasPermission() -> "Chạm để bật định vị"
            loc == null -> "Chờ tín hiệu GPS"
            location.tripMeters >= 50 -> {
                val minutes = location.movingMs / 60_000
                minutes.toString() + " phút · " +
                    String.format(Locale("vi", "VN"), "%.1f km", location.tripMeters / 1000.0)
            }
            else -> ""
        }
        mapStatus.text = status
        mapStatus.visibility = if (status.isEmpty() || compact) View.GONE else View.VISIBLE

        // Mất mạng: bản đồ chỉ còn phần đã lưu, nên báo hướng xe bằng chữ cho dễ nhìn.
        val b = lastBearing
        headingChip.text = when {
            loc == null -> "Mất mạng · đang dùng bản đồ đã lưu"
            b == null -> "Mất mạng · chạy xe để biết hướng"
            else -> "Mất mạng · hướng " + compassName(b) + " " + Math.round(b).toInt() % 360 + "°"
        }
        headingChip.visibility = if (map.offline && !compact) View.VISIBLE else View.GONE
    }

    private fun compassName(deg: Float): String {
        val names = arrayOf("Bắc", "Đông Bắc", "Đông", "Đông Nam", "Nam", "Tây Nam", "Tây", "Tây Bắc")
        return names[(((deg % 360f + 360f) % 360f + 22.5f) / 45f).toInt() % 8]
    }

    private fun updateWeather() {
        if (!built) return
        val t = weather.temp
        if (t == null) {
            weatherIcon.setImageDrawable(Glyph(Glyph.CLOUD, Ui.TEXT_DIM))
            weatherTemp.text = "--°"
            weatherDesc.text = if (location.hasPermission()) "Đang chờ thời tiết" else "Cần quyền vị trí"
            return
        }
        val sunny = weather.glyph == Glyph.SUN
        weatherIcon.setImageDrawable(Glyph(weather.glyph, if (sunny) 0xFFFFC83D.toInt() else Ui.TEXT))
        weatherTemp.text = "$t°"
        weatherDesc.text = weather.description + " · " + weather.low + "°–" + weather.high + "°"
    }

    // ---------- Nguồn nhạc ----------

    private fun isYtMusic(pkg: String) = pkg == YT_MUSIC

    /** Đoán app nhạc Bluetooth của đầu xe (mỗi hãng đặt tên một kiểu), hoặc app người dùng đã chọn. */
    private fun isBluetooth(pkg: String): Boolean {
        if (pkg == prefs.btPackage || pkg in BT_APPS) return true
        val p = pkg.lowercase()
        return "bluetooth" in p || "btmusic" in p || "bt.music" in p || "a2dp" in p ||
            "btplayer" in p || "btav" in p || p.endsWith(".bt") || ".bt." in p
    }

    private fun looksLikeBtLabel(label: String): Boolean {
        val l = label.lowercase()
        return "bluetooth" in l || "blue tooth" in l || l == "bt" || l.startsWith("bt ") || " bt" in l
    }

    /**
     * App Bluetooth riêng của màn Android độ (nghe gọi, nhạc qua chip Bluetooth của màn).
     * Ưu tiên app anh đã chọn, rồi app có tên "nhạc / music", rồi app Bluetooth bất kỳ.
     */
    private fun btApp(): AppEntry? {
        repo.all.firstOrNull { it.pkg == prefs.btPackage }?.let { return it }
        val list = repo.all.filter { it.pkg != packageName && (isBluetooth(it.pkg) || looksLikeBtLabel(it.label)) }
        return list.firstOrNull { a ->
            val l = a.label.lowercase()
            "nhạc" in l || "music" in l || "audio" in l || "btav" in a.pkg || "music" in a.pkg
        } ?: list.firstOrNull()
    }

    private fun isOther(pkg: String) = !isBluetooth(pkg) && !isYtMusic(pkg) && pkg != btApp()?.pkg

    private fun controllerOf(src: Int) = when (src) {
        SRC_BT -> {
            val app = btApp()?.pkg
            media.find { it == app || isBluetooth(it) }
        }
        SRC_YTM -> media.find(::isYtMusic)
        SRC_OTHER -> media.find(::isOther)
        else -> null
    }

    /** Các trang của thẻ nhạc; trang "app khác" chỉ có khi đang có app nhạc khác (Zing, Spotify…). */
    private fun sources(): List<Int> {
        val list = arrayListOf(SRC_LOCAL, SRC_BT, SRC_YTM)
        if (media.find(::isOther) != null) list.add(SRC_OTHER)
        return list
    }

    private fun sourcePlaying(src: Int) =
        if (src == SRC_LOCAL) local.isPlaying else MediaCenter.playing(controllerOf(src))

    private fun switchSource(direction: Int) {
        if (!built) return
        val pages = sources()
        val i = pages.indexOf(source).coerceAtLeast(0)
        val next = pages[((i + direction) % pages.size + pages.size) % pages.size]
        musicSwipe.slide(direction) {
            source = next
            prefs.musicSource = next
            updateMedia()
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) {
        pkg
    }

    private fun installed(pkg: String) = packageManager.getLaunchIntentForPackage(pkg) != null

    private fun updateMedia() {
        if (!built) return
        val pages = sources()
        // Nguồn nào vừa bắt đầu phát (ví dụ điện thoại vừa nối Bluetooth và phát nhạc) thì tự chuyển sang,
        // trừ khi nguồn đang xem cũng đang phát.
        for (src in pages) {
            val now = sourcePlaying(src)
            if (now && !wasPlaying[src] && src != source && !sourcePlaying(source)) {
                source = src
                prefs.musicSource = src
            }
        }
        for (src in 0 until 4) wasPlaying[src] = src in pages && sourcePlaying(src)
        if (source !in pages) source = SRC_LOCAL

        sourceIcon.setImageDrawable(
            Glyph(
                when (source) {
                    SRC_BT -> Glyph.BLUETOOTH
                    SRC_YTM -> Glyph.YTMUSIC
                    SRC_OTHER -> Glyph.NOTE
                    else -> Glyph.FOLDER
                },
                Ui.accent
            )
        )
        sourceDots.removeAllViews()
        val dot = u(1.4f)
        for (src in pages) {
            sourceDots.addView(View(this).apply {
                background = Ui.rounded(if (src == source) Ui.accent else 0x4DFFFFFF, dot / 2f)
            }, LinearLayout.LayoutParams(if (src == source) dot * 3 else dot, dot).apply { leftMargin = u(0.7f) })
        }

        var title: String
        var artist: String
        var art: Bitmap? = null
        val playing: Boolean
        if (source == SRC_LOCAL) {
            sourceLabel.text = "Nhạc trong máy"
            val t = local.current
            when {
                !local.hasPermission() -> {
                    title = "Nhạc trong máy"
                    artist = "Chạm để cho phép đọc nhạc"
                }
                t == null && local.scanning -> {
                    title = "Đang tìm nhạc…"
                    artist = "Bộ nhớ máy, thẻ nhớ, USB"
                }
                t == null -> {
                    title = "Chưa có bài nào"
                    artist = "Chép nhạc vào USB hoặc thẻ nhớ"
                }
                else -> {
                    title = t.title
                    artist = t.artist.ifEmpty { "Bài " + (local.index + 1) + "/" + local.tracks.size }
                }
            }
            art = local.art
            playing = local.isPlaying
        } else {
            val c = controllerOf(source)
            sourceLabel.text = when (source) {
                SRC_BT -> "Bluetooth"
                SRC_YTM -> "YouTube Music"
                else -> c?.let { appLabel(it.packageName) } ?: "Ứng dụng khác"
            }
            if (c != null) {
                title = MediaCenter.title(c) ?: appLabel(c.packageName)
                artist = MediaCenter.artist(c) ?: ""
                art = MediaCenter.art(c)
            } else if (source == SRC_BT) {
                val app = btApp()
                title = "Nhạc Bluetooth của màn"
                artist = if (app != null) "Chạm để mở " + app.label else "Chạm để chọn app Bluetooth"
            } else if (!media.hasAccess()) {
                title = sourceLabel.text.toString()
                artist = "Chạm để cấp quyền điều khiển nhạc"
            } else if (source == SRC_YTM) {
                title = "YouTube Music"
                artist = if (installed(YT_MUSIC)) "Bấm phát để nghe tiếp" else "Chưa cài trên đầu xe"
            } else {
                title = "Chưa phát nhạc"
                artist = ""
            }
            playing = MediaCenter.playing(c)
        }
        songTitle.text = title
        songArtist.text = artist
        if (art != null) {
            songArt.setPadding(0, 0, 0, 0)
            songArt.setImageBitmap(art)
        } else {
            val pad = u(2.4f)
            songArt.setPadding(pad, pad, pad, pad)
            songArt.setImageDrawable(
                Glyph(
                    when (source) {
                        SRC_BT -> Glyph.BLUETOOTH
                        SRC_YTM -> Glyph.YTMUSIC
                        else -> Glyph.NOTE
                    },
                    Ui.TEXT_DIM
                )
            )
        }
        playButton.setImageDrawable(Glyph(if (playing) Glyph.PAUSE else Glyph.PLAY, 0xFF0B0E13.toInt()))
    }

    private fun musicPlayPause() {
        when (source) {
            SRC_LOCAL -> {
                when {
                    !local.hasPermission() -> requestPermissions(arrayOf(LocalPlayer.PERMISSION), REQ_AUDIO)
                    !local.scanned -> local.scan { local.resume() }
                    local.tracks.isEmpty() -> {
                        toast("Chưa thấy bài nhạc nào. Chép nhạc vào USB / thẻ nhớ rồi thử lại.")
                        local.scan()
                    }
                    else -> local.playPause()
                }
            }
            SRC_BT -> {
                val c = controllerOf(source)
                when {
                    c != null -> media.playPause(c)
                    btApp() == null -> startSource(SRC_BT)
                    else -> btKey(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
                }
            }
            else -> {
                val c = controllerOf(source)
                if (c != null) media.playPause(c) else startSource(source)
            }
        }
    }

    private fun musicNext() {
        when {
            source == SRC_LOCAL -> local.next()
            controllerOf(source) != null -> media.next(controllerOf(source))
            source == SRC_BT -> btKey(KeyEvent.KEYCODE_MEDIA_NEXT)
            else -> startSource(source)
        }
    }

    private fun musicPrevious() {
        when {
            source == SRC_LOCAL -> local.previous()
            controllerOf(source) != null -> media.previous(controllerOf(source))
            source == SRC_BT -> btKey(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            else -> startSource(source)
        }
    }

    /**
     * App Bluetooth của màn độ thường không báo tên bài ra ngoài, nhưng vẫn nghe phím media
     * của hệ thống (như nút vô lăng). Tắt hẳn trình phát trong máy trước để phím không bị nó giữ lấy.
     */
    private var btHinted = false

    private fun btKey(code: Int) {
        local.park()
        media.key(code)
        if (!btHinted) {
            btHinted = true
            toast("Đã gửi lệnh tới nhạc Bluetooth. Chưa có tiếng thì chạm vào tên bài để mở app Bluetooth.")
        }
    }

    /** Nguồn chưa có phiên phát nhạc: mở app tương ứng để bắt đầu. */
    private fun startSource(src: Int) {
        if (src == SRC_BT) {
            val app = btApp()
            if (app != null) launch(app) else pickBluetoothApp()
            return
        }
        if (!media.hasAccess()) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            toast("Bật quyền cho CarDash để điều khiển nhạc")
            return
        }
        when (src) {
            SRC_YTM -> {
                if (!installed(YT_MUSIC)) {
                    open(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$YT_MUSIC")))
                    return
                }
                // Thử bảo YouTube Music phát tiếp bài cũ; nếu nó không phản hồi thì mở app.
                for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                    try {
                        sendBroadcast(
                            Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(YT_MUSIC)
                                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(action, KeyEvent.KEYCODE_MEDIA_PLAY))
                        )
                    } catch (e: Exception) {
                        // Bỏ qua, sẽ mở app bên dưới.
                    }
                }
                handler.postDelayed({
                    if (!MediaCenter.playing(controllerOf(SRC_YTM))) {
                        packageManager.getLaunchIntentForPackage(YT_MUSIC)?.let { open(it) }
                    }
                }, 1800)
            }
            else -> media.playPause()
        }
    }

    /** Chạm vào tên bài: nhạc trong máy thì hiện danh sách bài, nguồn khác thì mở app đang phát. */
    private fun onMusicInfo() {
        if (source == SRC_LOCAL) {
            if (!local.hasPermission()) requestPermissions(arrayOf(LocalPlayer.PERMISSION), REQ_AUDIO)
            else showTrackList()
        } else openSourceApp()
    }

    private fun openSourceApp() {
        if (source == SRC_LOCAL) {
            showTrackList()
            return
        }
        if (source == SRC_BT && controllerOf(SRC_BT) == null) {
            startSource(SRC_BT)
            return
        }
        if (!media.hasAccess()) {
            open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            return
        }
        val pkg = controllerOf(source)?.packageName
        val intent = pkg?.let { packageManager.getLaunchIntentForPackage(it) }
        if (intent != null) open(intent) else startSource(source)
    }

    private fun showTrackList() {
        val list = local.tracks
        if (list.isEmpty()) {
            toast(if (local.scanning) "Đang tìm nhạc…" else "Chưa thấy bài nhạc nào trong máy")
            local.scan()
            return
        }
        val names = list.mapIndexed { i, t ->
            (if (i == local.index) "▶ " else "") + if (t.artist.isEmpty()) t.title else t.title + " · " + t.artist
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Nhạc trong máy · " + list.size + " bài")
            .setItems(names) { _, which -> local.play(which) }
            .setPositiveButton(if (local.shuffle) "Tắt ngẫu nhiên" else "Phát ngẫu nhiên") { _, _ ->
                local.shuffle = !local.shuffle
                if (local.shuffle) local.next()
            }
            .setNeutralButton("Tìm lại nhạc") { _, _ -> local.scan() }
            .setNegativeButton("Đóng", null)
            .show()
    }

    private fun reloadApps() {
        repo.reload {
            seedDefaults()
            refreshSlots()
            refreshGrid()
        }
    }

    private fun refreshGrid() {
        if (!built) return
        val hidden = prefs.hidden
        val q = query.lowercase()
        visibleApps = repo.all.filter {
            (showHidden || it.key !in hidden) && (q.isEmpty() || it.label.lowercase().contains(q))
        }
        gridTitle.text = if (showHidden) "Ứng dụng (kể cả đã ẩn)" else "Ứng dụng"
        gridAdapter.notifyDataSetChanged()
    }

    private fun refreshSlots() {
        if (!built) return
        val dock = prefs.slots(Prefs.DOCK)
        for (i in dockSlots.indices) bindSlot(dockSlots[i], repo.byKey(dock[i]))
    }

    private fun bindSlot(icon: ImageView, app: AppEntry?) {
        if (app != null) {
            icon.setPadding(0, 0, 0, 0)
            icon.contentDescription = app.label
            repo.bind(icon, app)
        } else {
            icon.tag = null
            icon.contentDescription = "Thêm ứng dụng"
            val pad = (icon.layoutParams?.width ?: u(10f)) / 4
            icon.setPadding(pad, pad, pad, pad)
            icon.setImageDrawable(Glyph(Glyph.PLUS, Ui.TEXT_DIM))
        }
    }

    /** Lần đầu chạy: tự điền vài app quen thuộc nếu máy có cài. */
    private fun seedDefaults() {
        if (prefs.seeded || repo.all.isEmpty()) return
        prefs.seeded = true
        val known = listOf(
            "com.google.android.apps.maps", "com.google.android.youtube", "com.zing.mp3",
            "com.spotify.music", "com.google.android.apps.youtube.music", "com.android.chrome",
            "com.vietmap.s1OBU", "com.waze", "com.android.dialer", "com.google.android.dialer",
            "com.android.settings", "com.android.vending"
        )
        val found = known.mapNotNull { pkg -> repo.all.firstOrNull { it.pkg == pkg } }
        val dock = found.take(Prefs.SLOTS).map { it.key }
        prefs.setSlots(Prefs.DOCK, dock + List(Prefs.SLOTS - dock.size) { "" })
    }

    // ---------- Trợ lý giọng nói ----------

    private fun isVoiceIntent(intent: Intent?): Boolean = when (intent?.action) {
        Intent.ACTION_VOICE_COMMAND, Intent.ACTION_ASSIST, Intent.ACTION_SEARCH_LONG_PRESS,
        "android.intent.action.VOICE_ASSIST", "android.speech.action.VOICE_SEARCH_HANDS_FREE" -> true
        else -> false
    }

    private fun showAssistant(status: String, heard: String, reply: String) {
        handler.removeCallbacks(closeAssistant)
        assistStatus.text = status
        assistHeard.text = heard
        assistHeard.visibility = if (heard.isEmpty()) View.GONE else View.VISIBLE
        assistReply.text = reply
        assistPanel.visibility = View.VISIBLE
    }

    private fun hideAssistant(stopSpeech: Boolean = true) {
        handler.removeCallbacks(closeAssistant)
        voice.stop()
        if (stopSpeech) speaker?.stop()
        assistPanel.visibility = View.GONE
        if (resumeLocal) {
            resumeLocal = false
            if (!local.isPlaying) local.resume()
        }
        if (resumeMusic) {
            resumeMusic = false
            if (!media.isPlaying) media.playPause()
        }
    }

    /** Bắt đầu nghe. Gọi từ nút micro, từ nút vô lăng, hoặc sau khi được cấp quyền micro. */
    private fun startVoice() {
        if (!built) {
            pendingVoice = true
            return
        }
        showPage(false)
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQ_MIC)
            return
        }
        handler.removeCallbacks(closeAssistant)
        speaker?.stop()
        // Tạm dừng nhạc để micro không thu lẫn tiếng nhạc; đóng bảng sẽ phát lại.
        if (local.isPlaying) {
            local.pause()
            resumeLocal = true
        } else if (media.isPlaying) {
            media.playPause()
            resumeMusic = true
        }
        if (!voice.available()) {
            // Máy không có dịch vụ nhận giọng chạy ngầm: thử hộp thoại nhận giọng, rồi tới gõ chữ.
            try {
                startActivityForResult(voice.intent(), REQ_SPEECH)
            } catch (e: Exception) {
                toast("Máy này không có dịch vụ nhận giọng nói, bạn gõ yêu cầu nhé")
                askByText()
            }
            return
        }
        showAssistant("Đang nghe…", "", "Ví dụ: \"chỉ đường tới Hồ Gươm\", \"mở Lạc Trôi trên YouTube\", \"hôm nay có mưa không\"")
        try {
            voice.start()
        } catch (e: Exception) {
            finishAssistant("Không khởi động được micro", speak = false)
        }
    }

    /** Gõ yêu cầu bằng chữ: dùng khi micro hoặc dịch vụ nhận giọng không hoạt động. */
    private fun askByText() {
        if (!built) return
        val input = EditText(this).apply {
            hint = "Ví dụ: chỉ đường tới Hồ Gươm"
            setSingleLine()
        }
        AlertDialog.Builder(this)
            .setTitle("Hỏi trợ lý")
            .setView(input)
            .setPositiveButton("Gửi") { _, _ ->
                val text = input.text.toString().trim()
                if (text.isNotEmpty()) {
                    showPage(false)
                    showAssistant("Đang xử lý…", text, "")
                    handleQuery(text)
                }
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun handleQuery(text: String) {
        if (!built) return
        showAssistant("Đang xử lý…", "\"" + text + "\"", "")
        val key = prefs.geminiKey
        if (key.isEmpty()) {
            val local = Command.local(text)
            if (local != null) perform(local)
            else finishAssistant("Chưa có khoá Gemini nên mình chỉ hiểu lệnh đơn giản. Vào Cài đặt, mục Khoá Gemini để dán khoá.")
            return
        }
        val apps = repo.all.map { it.label }
        val now = SimpleDateFormat("EEEE dd/MM/yyyy HH:mm", Locale("vi", "VN")).format(Date())
        val context = "Thời điểm: $now." + (weather.temp?.let { " Thời tiết: $it độ, ${weather.description}." } ?: "")
        Thread {
            var command: Command? = null
            var error = ""
            try {
                command = Gemini.ask(key, text, apps, context)
            } catch (e: Exception) {
                error = e.message ?: "không rõ nguyên nhân"
            }
            runOnUiThread {
                if (!built || assistPanel.visibility != View.VISIBLE) return@runOnUiThread
                val result = command ?: Command.local(text)
                if (result != null) perform(result)
                else finishAssistant("Gemini báo lỗi, $error", speak = false)
            }
        }.start()
    }

    /** Thực hiện lệnh rồi hiện và đọc câu trả lời. */
    private fun perform(c: Command) {
        var reply = c.reply
        when (c.action) {
            Command.OPEN_APP -> {
                val app = findApp(c.app.ifEmpty { c.query })
                if (app != null) launch(app) else reply = "Mình không thấy ứng dụng " + c.app + " trên máy"
            }
            Command.NAVIGATE -> {
                val q = Uri.encode(c.query)
                val pkg = mapPackage()
                val intent = when (pkg) {
                    null -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q"))
                    GOOGLE_MAPS -> Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=$q")).setPackage(pkg)
                    else -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$q")).setPackage(pkg)
                }
                if (packageManager.resolveActivity(intent, 0) != null) openSide(intent)
                else {
                    // App bản đồ không nhận điểm đến từ app khác: mở app để anh tự gõ.
                    packageManager.getLaunchIntentForPackage(pkg ?: "")?.let { openSide(it) }
                    reply = "Bạn gõ điểm đến " + c.query + " trong " + appLabel(pkg ?: "") + " nhé"
                }
            }
            Command.YOUTUBE -> {
                resumeMusic = false
                showVideo(true)
                web?.loadUrl(YOUTUBE_HOME + "results?search_query=" + Uri.encode(c.query))
            }
            Command.PLAY -> {
                resumeMusic = false
                resumeLocal = false
                if (!sourcePlaying(source)) musicPlayPause()
            }
            Command.PAUSE -> {
                resumeMusic = false
                resumeLocal = false
                if (local.isPlaying) local.pause()
                if (media.isPlaying) media.playPause()
            }
            Command.NEXT -> musicNext()
            Command.PREVIOUS -> musicPrevious()
            Command.HOME -> showVideo(false)
        }
        finishAssistant(reply.ifEmpty { "Xong rồi" })
    }

    /** Tìm app theo tên người dùng nói: khớp đúng tên trước, rồi tới chứa tên, không phân biệt dấu. */
    private fun findApp(name: String): AppEntry? {
        fun plain(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "").replace('đ', 'd').replace(Regex("[^a-z0-9]"), "")
        val want = plain(name)
        if (want.isEmpty()) return null
        return repo.all.firstOrNull { plain(it.label) == want }
            ?: repo.all.firstOrNull { plain(it.label).contains(want) }
            ?: repo.all.firstOrNull { want.contains(plain(it.label)) && plain(it.label).length >= 3 }
    }

    private fun finishAssistant(reply: String, speak: Boolean = true) {
        if (!built) return
        voice.stop()
        showAssistant("Trợ lý", assistHeard.text.toString(), reply)
        val tts = speaker
        if (speak && speakerReady && tts != null) {
            tts.speak(reply, TextToSpeech.QUEUE_FLUSH, null, "cardash")
            // Phòng khi máy không báo đọc xong.
            handler.postDelayed(closeAssistant, 30_000)
        } else {
            handler.postDelayed(closeAssistant, 7000)
        }
    }

    private fun openGeminiKey() {
        val input = EditText(this).apply {
            hint = "Dán khoá Gemini vào đây"
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
            setText(prefs.geminiKey)
        }
        AlertDialog.Builder(this)
            .setTitle("Khoá Gemini")
            .setMessage("Khoá chỉ lưu trên màn hình này và chỉ gửi tới máy chủ Google khi bạn hỏi trợ lý.")
            .setView(input)
            .setPositiveButton("Lưu") { _, _ ->
                prefs.geminiKey = input.text.toString()
                toast(if (prefs.geminiKey.isEmpty()) "Đã xoá khoá Gemini" else "Đã lưu khoá Gemini")
            }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    // ---------- Hành động ----------

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    private fun launch(app: AppEntry) {
        hideKeyboard()
        try {
            startActivity(
                Intent(Intent.ACTION_MAIN)
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(app.component)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            )
        } catch (e: Exception) {
            toast("Không mở được " + app.label)
        }
    }

    private fun askLocation() {
        requestPermissions(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            REQ_LOCATION
        )
    }

    private fun organicMaps(): String? = ORGANIC_MAPS.firstOrNull { installed(it) }

    /**
     * App chỉ đường sẽ dùng. Mặc định: Navitel (có bản quyền, bản đồ Việt Nam tải sẵn) nếu đã cài;
     * không có thì có mạng dùng Google Maps, mất mạng dùng Organic Maps.
     */
    private fun mapPackage(): String? {
        val navitel = NAVITEL.takeIf { installed(it) }
        val google = GOOGLE_MAPS.takeIf { installed(it) }
        val organic = organicMaps()
        return when (prefs.mapApp) {
            1 -> google ?: navitel ?: organic
            2 -> organic ?: navitel ?: google
            3 -> navitel ?: google ?: organic
            else -> navitel ?: if (map.offline) organic ?: google else google ?: organic
        }
    }

    private fun openMaps() {
        val intent = mapPackage()?.let { packageManager.getLaunchIntentForPackage(it) }
            ?: Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0"))
        openSide(intent)
    }

    private fun onSlotClick(index: Int) {
        val app = repo.byKey(prefs.slots(Prefs.DOCK)[index])
        if (app != null) launch(app) else pickApp(index)
    }

    private fun onSlotLongClick(index: Int) {
        val app = repo.byKey(prefs.slots(Prefs.DOCK)[index])
        if (app == null) {
            pickApp(index)
            return
        }
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(arrayOf("Đổi ứng dụng khác", "Bỏ khỏi dock")) { _, which ->
                if (which == 0) pickApp(index) else setSlot(index, "")
            }
            .show()
    }

    private fun setSlot(index: Int, key: String) {
        val list = prefs.slots(Prefs.DOCK)
        // Một app chỉ nằm ở một ô.
        if (key.isNotEmpty()) for (i in list.indices) if (list[i] == key) list[i] = ""
        list[index] = key
        prefs.setSlots(Prefs.DOCK, list)
        refreshSlots()
    }

    /** Hộp chọn một ứng dụng để đặt vào ô [index] của dock. */
    private fun pickApp(index: Int) {
        val apps = repo.all
        if (apps.isEmpty()) {
            toast("Chưa đọc xong danh sách ứng dụng")
            return
        }
        val adapter = object : BaseAdapter() {
            override fun getCount() = apps.size
            override fun getItem(position: Int) = apps[position]
            override fun getItemId(position: Int) = position.toLong()
            override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View {
                val row = (convertView as? LinearLayout) ?: LinearLayout(this@MainActivity).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(20f), dp(8f), dp(20f), dp(8f))
                    addView(ImageView(context), LinearLayout.LayoutParams(dp(44f), dp(44f)))
                    addView(
                        Ui.text(context, 17f),
                        LinearLayout.LayoutParams(0, -2, 1f).apply { leftMargin = dp(16f) }
                    )
                }
                repo.bind(row.getChildAt(0) as ImageView, apps[position])
                (row.getChildAt(1) as TextView).text = apps[position].label
                return row
            }
        }
        AlertDialog.Builder(this)
            .setTitle("Chọn ứng dụng")
            .setAdapter(adapter) { _, which -> setSlot(index, apps[which].key) }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    /** Ghim [app] vào ô trống đầu tiên của dock; hết ô thì hỏi thay ô nào. */
    private fun pin(app: AppEntry) {
        val list = prefs.slots(Prefs.DOCK).subList(0, dockSlots.size)
        if (app.key in list) {
            toast("Ứng dụng này đã có trên dock")
            return
        }
        val free = list.indexOfFirst { repo.byKey(it) == null }
        if (free >= 0) {
            setSlot(free, app.key)
            toast("Đã ghim " + app.label)
            return
        }
        val names = list.mapIndexed { i, key -> "Thay ô " + (i + 1) + ": " + (repo.byKey(key)?.label ?: "") }
        AlertDialog.Builder(this)
            .setTitle("Dock đã đầy")
            .setItems(names.toTypedArray()) { _, which -> setSlot(which, app.key) }
            .setNegativeButton("Huỷ", null)
            .show()
    }

    private fun openAppMenu(app: AppEntry) {
        val hidden = app.key in prefs.hidden
        val items = arrayOf(
            "Ghim vào thanh dock",
            if (hidden) "Hiện lại trong danh sách" else "Ẩn khỏi danh sách",
            "Thông tin ứng dụng",
            "Gỡ cài đặt",
            if (prefs.btPackage == app.pkg) "Đang là app nhạc Bluetooth của thẻ nhạc" else "Dùng làm app Bluetooth cho thẻ nhạc"
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> pin(app)
                    1 -> {
                        prefs.hidden = if (hidden) prefs.hidden - app.key else prefs.hidden + app.key
                        refreshGrid()
                    }
                    2 -> open(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + app.pkg))
                    )
                    3 -> open(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + app.pkg)))
                    4 -> {
                        prefs.btPackage = app.pkg
                        source = SRC_BT
                        prefs.musicSource = SRC_BT
                        updateMedia()
                        toast("Thẻ nhạc trang Bluetooth sẽ dùng " + app.label)
                    }
                }
            }
            .show()
    }

    private fun open(intent: Intent): Boolean = try {
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: Exception) {
        toast("Máy này không hỗ trợ thao tác đó")
        false
    }

    private fun isDefaultHome(): Boolean {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val info = packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
        return info?.activityInfo?.packageName == packageName
    }

    private fun openHomeSettings() {
        if (Build.VERSION.SDK_INT >= 29) {
            val roles = getSystemService(RoleManager::class.java)
            if (roles != null && roles.isRoleAvailable(RoleManager.ROLE_HOME) &&
                !roles.isRoleHeld(RoleManager.ROLE_HOME)
            ) {
                try {
                    startActivityForResult(roles.createRequestRoleIntent(RoleManager.ROLE_HOME), REQ_HOME)
                    return
                } catch (e: Exception) {
                    // Rơi xuống cách mở trang cài đặt bên dưới.
                }
            }
        }
        if (!open(Intent(Settings.ACTION_HOME_SETTINGS))) open(Intent(Settings.ACTION_SETTINGS))
    }

    /** Chép ảnh người dùng chọn vào bộ nhớ riêng (thu nhỏ nếu quá lớn) rồi dùng làm nền. */
    private fun importWallpaper(uri: Uri) {
        Thread {
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2400) sample *= 2
                val options = BitmapFactory.Options().apply { inSampleSize = sample }
                val bmp = contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, options)
                } ?: throw IllegalStateException("Không giải mã được ảnh")
                FileOutputStream(wallpaperFile).use { bmp.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                runOnUiThread {
                    prefs.wallpaperImage = true
                    applyWallpaper()
                }
            } catch (e: Exception) {
                runOnUiThread { toast("Không đọc được ảnh này") }
            }
        }.start()
    }

    private fun openSettings() {
        val items = arrayOf(
            if (isDefaultHome()) "Màn hình chính mặc định: đang là CarDash" else "Đặt làm màn hình chính mặc định",
            if (media.hasAccess()) "Quyền điều khiển nhạc: đã cấp" else "Cấp quyền hiện tên bài hát",
            if (location.hasPermission()) "Quyền vị trí: đã cấp" else "Cấp quyền vị trí (bản đồ, tốc độ, thời tiết)",
            "Chọn ảnh nền từ máy",
            "Dùng nền màu / đổi màu nền",
            "Màu nhấn: " + Ui.ACCENT_NAMES[prefs.accent.coerceIn(0, Ui.ACCENTS.size - 1)],
            if (prefs.headingUp) "Bản đồ: đang xoay theo hướng xe" else "Bản đồ: đang giữ hướng Bắc ở trên",
            "Chỉnh lề trên / dưới",
            if (showHidden) "Giấu lại các ứng dụng đã ẩn" else "Hiện cả ứng dụng đã ẩn",
            "Đặt lại số liệu chuyến đi",
            "Cài đặt hệ thống",
            if (prefs.geminiKey.isEmpty()) "Khoá Gemini: chưa nhập" else "Khoá Gemini: đã nhập",
            "Hỏi trợ lý bằng cách gõ chữ",
            "Nút Play mở: " + arrayOf("YouTube trong CarDash", videoAppName() + " cửa sổ nổi", videoAppName() + " toàn màn hình", videoAppName() + " chia đôi")[prefs.videoMode.coerceIn(0, 3)],
            "Chạm bản đồ mở: " + arrayOf("tự chọn (Navitel nếu có)", "Google Maps", "Organic Maps", "Navitel")[prefs.mapApp.coerceIn(0, 3)],
            "App nhạc Bluetooth: " + (prefs.btPackage.takeIf { it.isNotEmpty() }?.let { appLabel(it) } ?: "tự nhận"),
            "Tìm lại nhạc trong máy (" + local.tracks.size + " bài)",
            "Bản đồ đã lưu để dùng khi mất mạng"
        )
        AlertDialog.Builder(this)
            .setTitle("Cài đặt CarDash")
            .setItems(items) { _, which ->
                when (which) {
                    0 -> openHomeSettings()
                    1 -> open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                    2 -> if (location.hasPermission()) toast("Đã có quyền vị trí") else askLocation()
                    3 -> try {
                        startActivityForResult(
                            Intent(Intent.ACTION_GET_CONTENT).setType("image/*")
                                .addCategory(Intent.CATEGORY_OPENABLE),
                            REQ_WALLPAPER
                        )
                    } catch (e: Exception) {
                        toast("Máy này không có trình chọn ảnh")
                    }
                    4 -> {
                        if (prefs.wallpaperImage) prefs.wallpaperImage = false
                        else prefs.wallpaper = (prefs.wallpaper + 1) % Ui.WALLPAPERS.size
                        applyWallpaper()
                    }
                    5 -> {
                        prefs.accent = (prefs.accent + 1) % Ui.ACCENTS.size
                        Ui.accent = Ui.ACCENTS[prefs.accent]
                        rebuild()
                    }
                    6 -> {
                        prefs.headingUp = !prefs.headingUp
                        map.headingUp = prefs.headingUp
                    }
                    7 -> openPadding()
                    8 -> {
                        showHidden = !showHidden
                        refreshGrid()
                        showPage(true)
                    }
                    9 -> location.resetTrip()
                    10 -> open(Intent(Settings.ACTION_SETTINGS))
                    11 -> openGeminiKey()
                    12 -> askByText()
                    13 -> chooseVideoMode()
                    14 -> {
                        prefs.mapApp = (prefs.mapApp + 1) % 4
                        if (prefs.mapApp == 3 && !installed(NAVITEL)) toast("Chưa cài Navitel")
                        if (prefs.mapApp == 2 && organicMaps() == null) {
                            toast("Chưa cài Organic Maps: tải trên CH Play rồi tải bản đồ Việt Nam trong app để chỉ đường không cần mạng")
                        }
                        openSettings()
                    }
                    15 -> pickBluetoothApp()
                    16 -> if (local.hasPermission()) {
                        local.scan { toast("Tìm thấy " + local.tracks.size + " bài") }
                    } else requestPermissions(arrayOf(LocalPlayer.PERMISSION), REQ_AUDIO)
                    17 -> showMapStorage()
                }
            }
            .show()
    }

    /** Chọn app nhạc Bluetooth của đầu xe khi CarDash đoán sai. */
    private fun pickBluetoothApp() {
        val apps = repo.all.filter { it.pkg != packageName }
            .sortedWith(compareBy({ !(isBluetooth(it.pkg) || looksLikeBtLabel(it.label)) }, { it.label.lowercase() }))
        val names = arrayOf("Tự nhận (mặc định)") + apps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("App nhạc Bluetooth của đầu xe")
            .setItems(names) { _, which ->
                prefs.btPackage = if (which == 0) "" else apps[which - 1].pkg
                updateMedia()
            }
            .show()
    }

    /** Dung lượng ô bản đồ đã lưu, kèm nút xoá. */
    private fun showMapStorage() {
        val dir = File(filesDir, "tiles")
        Thread {
            val files = dir.walkTopDown().filter { it.isFile }.toList()
            val mb = files.sumOf { it.length() } / (1024.0 * 1024.0)
            runOnUiThread {
                AlertDialog.Builder(this)
                    .setTitle("Bản đồ đã lưu trên máy")
                    .setMessage(
                        String.format(Locale("vi", "VN"), "%.0f MB · %d ô bản đồ.\n\n", mb, files.size) +
                            "Những nơi đã xem trên bản đồ được giữ lại (tối đa khoảng 300 MB) để dùng khi mất mạng. " +
                            "Muốn có sẵn bản đồ đường hay đi: lúc có mạng, kéo bản đồ dọc tuyến đường đó ở vài mức phóng to.\n\n" +
                            "Cần chỉ đường khi mất mạng thì cài Organic Maps và tải bản đồ Việt Nam trong app đó."
                    )
                    .setPositiveButton("Đóng", null)
                    .setNegativeButton("Xoá hết") { _, _ ->
                        Thread { dir.deleteRecursively() }.start()
                        toast("Đã xoá bản đồ đã lưu")
                    }
                    .show()
            }
        }.start()
    }

    /** Dành cho màn có thanh điều khiển của xe che mất mép trên hoặc dưới. */
    private fun openPadding() {
        val items = arrayOf("Tăng lề trên", "Giảm lề trên", "Tăng lề dưới", "Giảm lề dưới")
        AlertDialog.Builder(this)
            .setTitle("Lề trên " + prefs.padTop + " · lề dưới " + prefs.padBottom)
            .setItems(items) { _, which ->
                when (which) {
                    0 -> prefs.padTop += 1
                    1 -> prefs.padTop -= 1
                    2 -> prefs.padBottom += 1
                    3 -> prefs.padBottom -= 1
                }
                rebuild()
                openPadding()
            }
            .setPositiveButton("Xong", null)
            .show()
    }

    companion object {
        private const val REQ_HOME = 1
        private const val REQ_LOCATION = 2
        private const val REQ_WALLPAPER = 3
        private const val REQ_MIC = 4
        private const val REQ_SPEECH = 5
        private const val REQ_AUDIO = 6
        private const val YOUTUBE_HOME = "https://m.youtube.com/"

        private const val TOP_MAP = 0
        private const val TOP_WEB = 1
        private const val TOP_EXTERNAL = 2

        private const val VIDEO_WEB = 0
        private const val VIDEO_FLOAT = 1
        private const val VIDEO_FULL = 2
        private const val VIDEO_SPLIT = 3
        private const val NAVITEL = "com.navitel"

        private const val SRC_LOCAL = 0
        private const val SRC_BT = 1
        private const val SRC_YTM = 2
        private const val SRC_OTHER = 3

        private const val GOOGLE_MAPS = "com.google.android.apps.maps"
        private const val YT_MUSIC = "com.google.android.apps.youtube.music"

        /** App Bluetooth của các hãng màn Android độ hay gặp (FYT, Microntek, HZBHD, Autochips…). */
        private val BT_APPS = setOf(
            "com.syu.bt", "com.syu.btav", "com.microntek.bluetooth", "com.microntek.btmusic",
            "com.hzbhd.bluetooth", "com.hzbhd.btmusic", "com.autochips.bluetooth", "com.nwd.bt", "com.nwd.btmusic"
        )
        private val ORGANIC_MAPS = listOf("app.organicmaps", "app.comaps.fdroid", "app.comaps", "com.mapswithme.maps.pro")
        /** App xem YouTube bên ngoài, theo thứ tự ưu tiên: hợp màn cảm ứng trước, SmartTube (làm cho TV) sau. */
        private val VIDEO_APPS = listOf(
            "com.google.android.youtube",
            "app.revanced.android.youtube",
            "com.github.libretube",
            "org.schabi.newpipe",
            "org.polymorphicshade.tubular",
            "org.smarttube.stable", "com.liskovsoft.smarttubetv",
            "org.smarttube.beta", "com.liskovsoft.smarttubetv.beta", "org.smarttube.android"
        )
    }
}
