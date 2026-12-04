package app.tvgon

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent

/** Mở TV Gọn ngay khi tivi khởi động xong. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        try {
            context.startActivity(
                Intent(context, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (e: Exception) {
            // Không mở được thì thôi, bấm Home vẫn vào được.
        }
    }
}

/**
 * Chế độ "Giữ màn hình chính": khi màn hình chính cũ của tivi (của Google hoặc TCL) hiện lên,
 * mở ngay TV Gọn đè lên. Chỉ so đúng tên màn hình chính, không đụng tới ứng dụng khác.
 */
class HomeGuardService : AccessibilityService() {
    private var homeScreens: Set<String> = emptySet()
    private var lastLaunch = 0L
    private var lastScan = 0L

    override fun onServiceConnected() {
        super.onServiceConnected()
        scan()
    }

    /** Tên các màn hình chính khác trên tivi (trừ TV Gọn). */
    private fun scan() {
        lastScan = SystemClock.uptimeMillis()
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        homeScreens = try {
            packageManager.queryIntentActivities(intent, 0)
                .map { it.activityInfo }
                .filter { it.packageName != packageName }
                .map { it.name }
                .toSet()
        } catch (e: Exception) {
            emptySet()
        } + KNOWN_HOMES
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val cls = event.className?.toString() ?: return
        if (SystemClock.uptimeMillis() - lastScan > 10 * 60_000L) scan()
        if (cls !in homeScreens) return
        val now = SystemClock.uptimeMillis()
        if (now - lastLaunch < 1500) return
        lastLaunch = now
        try {
            startActivity(
                Intent(this, MainActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            )
        } catch (e: Exception) {
            // Bỏ qua.
        }
    }

    override fun onInterrupt() {}

    companion object {
        /** Màn hình chính quen thuộc của Android TV / Google TV, phòng khi chúng đã bị tắt khỏi danh sách. */
        val KNOWN_HOMES = setOf(
            "com.google.android.leanbacklauncher.MainActivity",
            "com.google.android.tvlauncher.MainActivity",
            "com.google.android.apps.tv.launcherx.home.HomeActivity"
        )
    }
}
