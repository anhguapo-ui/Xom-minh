package app.tvgon

import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.os.Looper
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/** Chụp màn hình launcher với vài ứng dụng giả và một ảnh nền tự vẽ (không dùng ảnh thật). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w960dp-h540dp-land-television-mdpi")
class ScreenshotTest {
    private val out = File("build/screens").apply { mkdirs() }

    private fun addApp(pkg: String, label: String) {
        val app = RuntimeEnvironment.getApplication()
        val spm = shadowOf(app.packageManager)
        val ai = ApplicationInfo().apply {
            packageName = pkg
            nonLocalizedLabel = label
        }
        spm.installPackage(PackageInfo().apply {
            packageName = pkg
            applicationInfo = ai
        })
        val c = ComponentName(pkg, "$pkg.Main")
        spm.addActivityIfNotPresent(c).apply {
            nonLocalizedLabel = label
            applicationInfo = ai
        }
        spm.addIntentFilterForActivity(c, IntentFilter(Intent.ACTION_MAIN).apply { addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER) })
    }

    private fun shot(activity: MainActivity, name: String) {
        // Ảnh nền được dựng ở luồng phụ: chờ một chút rồi chạy hết việc trên luồng chính.
        Thread.sleep(1500)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(2000))
        val root = activity.window.decorView
        val bmp = Bitmap.createBitmap(root.width, root.height, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        FileOutputStream(File(out, "$name.png")).use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun fakePhoto(w: Int = 1280, h: Int = 720) {
        val dir = File(RuntimeEnvironment.getApplication().filesDir, "photos").apply { mkdirs() }
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = LinearGradient(0f, 0f, w.toFloat(), h.toFloat(), 0xFFFFB74D.toInt(), 0xFF26A69A.toInt(), Shader.TileMode.CLAMP)
        c.drawRect(0f, 0f, w.toFloat(), h.toFloat(), p)
        p.shader = null
        p.color = Color.argb(150, 255, 255, 255)
        c.drawCircle(w * 0.25f, h * 0.35f, minOf(w, h) * 0.2f, p)
        c.drawCircle(w * 0.7f, h * 0.6f, minOf(w, h) * 0.28f, p)
        FileOutputStream(File(dir, "0001.jpg")).use { b.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    }

    @Test
    fun twoApps() {
        addApp("com.google.android.youtube.tv", "YouTube")
        addApp("com.viettel.tv360", "TV360")
        addApp("com.netflix.ninja", "Netflix")
        addApp("com.teamsmart.videomanager.tv", "SmartTube")
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(a, "tv-1-home")
    }

    @Test
    fun withPhoto() {
        addApp("com.google.android.youtube.tv", "YouTube")
        addApp("com.viettel.tv360", "TV360")
        fakePhoto()
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(a, "tv-2-photo")
    }

    @Test
    fun portraitPhoto() {
        addApp("com.google.android.youtube.tv", "YouTube")
        addApp("com.viettel.tv360", "TV360")
        fakePhoto(720, 1280)
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(a, "tv-4-portrait")
    }

    @Test
    fun noApps() {
        val a = Robolectric.buildActivity(MainActivity::class.java).setup().get()
        shot(a, "tv-3-empty")
    }
}
