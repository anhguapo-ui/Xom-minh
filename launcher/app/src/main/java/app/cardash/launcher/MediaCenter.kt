package app.cardash.launcher

import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.view.KeyEvent

/** Dịch vụ rỗng: chỉ cần tồn tại để hệ thống cho phép đọc phiên phát nhạc. */
class MediaListener : NotificationListenerService()

/**
 * Theo dõi mọi phiên phát nhạc đang có trên máy (Bluetooth, YouTube Music, app khác)
 * và gửi lệnh lùi / phát / tới cho từng phiên.
 */
class MediaCenter(private val ctx: Context, private val onChange: () -> Unit) {
    private val manager = ctx.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val component = ComponentName(ctx, MediaListener::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private var listening = false

    /** Các phiên của app khác (bỏ qua trình phát nhạc trong máy của chính CarDash). */
    var sessions: List<MediaController> = emptyList()
        private set

    /** Phiên nên hiện nhất: phiên đang phát, nếu không có thì phiên mới nhất. */
    val controller: MediaController?
        get() = sessions.firstOrNull { playing(it) } ?: sessions.firstOrNull()

    private val callback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = onChange()
        override fun onPlaybackStateChanged(state: PlaybackState?) = onChange()
        override fun onSessionDestroyed() = refresh()
    }

    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { list -> use(list) }

    fun hasAccess(): Boolean {
        val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners")
            ?: return false
        return flat.split(':').any {
            ComponentName.unflattenFromString(it)?.packageName == ctx.packageName
        }
    }

    fun start() {
        if (!hasAccess()) {
            use(null)
            return
        }
        try {
            if (!listening) {
                manager.addOnActiveSessionsChangedListener(sessionsListener, component, handler)
                listening = true
            }
            use(manager.getActiveSessions(component))
        } catch (e: SecurityException) {
            use(null)
        }
    }

    fun stop() {
        if (listening) {
            manager.removeOnActiveSessionsChangedListener(sessionsListener)
            listening = false
        }
        for (c in sessions) c.unregisterCallback(callback)
        sessions = emptyList()
    }

    private fun refresh() {
        try {
            use(if (hasAccess()) manager.getActiveSessions(component) else null)
        } catch (e: SecurityException) {
            use(null)
        }
    }

    private fun use(list: List<MediaController>?) {
        val next = list.orEmpty().filter { it.packageName != ctx.packageName }
        for (c in sessions) c.unregisterCallback(callback)
        sessions = next
        for (c in next) c.registerCallback(callback, handler)
        onChange()
    }

    /** Phiên của app thoả [match], ưu tiên phiên đang phát. */
    fun find(match: (String) -> Boolean): MediaController? {
        val list = sessions.filter { match(it.packageName) }
        return list.firstOrNull { playing(it) } ?: list.firstOrNull()
    }

    val title: String? get() = title(controller)
    val artist: String? get() = artist(controller)
    val art: Bitmap? get() = art(controller)
    val isPlaying: Boolean get() = playing(controller)

    fun playPause() = playPause(controller)
    fun next() = next(controller)
    fun previous() = previous(controller)

    fun playPause(c: MediaController?) {
        if (c == null) key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
        else if (playing(c)) c.transportControls.pause()
        else c.transportControls.play()
    }

    fun next(c: MediaController?) = c?.transportControls?.skipToNext() ?: key(KeyEvent.KEYCODE_MEDIA_NEXT)

    fun previous(c: MediaController?) =
        c?.transportControls?.skipToPrevious() ?: key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)

    /** Không có phiên nào để điều khiển thì vẫn bấm được nhờ phím media của hệ thống. */
    fun key(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    companion object {
        fun playing(c: MediaController?): Boolean = c?.playbackState?.state.let {
            it == PlaybackState.STATE_PLAYING || it == PlaybackState.STATE_BUFFERING
        }

        fun title(c: MediaController?): String? = c?.metadata?.let {
            it.getString(MediaMetadata.METADATA_KEY_TITLE)
                ?: it.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
        }?.takeIf { it.isNotBlank() }

        fun artist(c: MediaController?): String? = c?.metadata?.let {
            it.getString(MediaMetadata.METADATA_KEY_ARTIST)
                ?: it.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
                ?: it.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
        }

        fun art(c: MediaController?): Bitmap? = c?.metadata?.let {
            it.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: it.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: it.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        }
    }
}
