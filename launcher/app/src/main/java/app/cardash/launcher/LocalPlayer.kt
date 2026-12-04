package app.cardash.launcher

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore

class Track(val id: Long, val uri: Uri, val title: String, val artist: String)

/**
 * Trình phát nhạc có sẵn trong máy (bộ nhớ trong, thẻ nhớ, USB).
 * Có phiên phát nhạc riêng nên nút tới / lùi trên vô lăng điều khiển được.
 */
class LocalPlayer(private val ctx: Context, private val onChange: () -> Unit) {
    private val sp = ctx.getSharedPreferences("cardash_local", Context.MODE_PRIVATE)
    private val audio = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val handler = Handler(Looper.getMainLooper())

    var tracks: List<Track> = emptyList()
        private set
    var index = -1
        private set
    var scanned = false
        private set
    var scanning = false
        private set
    var isPlaying = false
        private set
    var art: Bitmap? = null
        private set
    var shuffle: Boolean
        get() = sp.getBoolean("shuffle", false)
        set(v) = sp.edit().putBoolean("shuffle", v).apply()

    val current: Track? get() = tracks.getOrNull(index)

    private var player: MediaPlayer? = null
    private var prepared = false
    private var failures = 0
    private var resumeOnGain = false
    private var focusRequest: AudioFocusRequest? = null
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()

    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        when (change) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                resumeOnGain = false
                pause()
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (isPlaying) {
                pause()
                resumeOnGain = true
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> player?.setVolume(0.3f, 0.3f)
            AudioManager.AUDIOFOCUS_GAIN -> {
                player?.setVolume(1f, 1f)
                if (resumeOnGain) {
                    resumeOnGain = false
                    resume()
                }
            }
        }
    }

    private val session = MediaSession(ctx, "CarDashLocal").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() = resume()
            override fun onPause() = pause()
            override fun onStop() = pause()
            override fun onSkipToNext() = next()
            override fun onSkipToPrevious() = previous()
        })
        @Suppress("DEPRECATION")
        setFlags(MediaSession.FLAG_HANDLES_MEDIA_BUTTONS or MediaSession.FLAG_HANDLES_TRANSPORT_CONTROLS)
    }

    fun hasPermission(): Boolean =
        ctx.checkSelfPermission(PERMISSION) == PackageManager.PERMISSION_GRANTED

    /** Đọc danh sách bài hát từ thư viện nhạc của máy (chạy nền). */
    fun scan(then: (() -> Unit)? = null) {
        if (scanning || !hasPermission()) return
        scanning = true
        onChange()
        Thread {
            val list = try {
                query()
            } catch (e: Exception) {
                emptyList()
            }
            handler.post {
                val keep = current?.id ?: sp.getLong("trackId", -1L)
                tracks = list
                index = list.indexOfFirst { it.id == keep }.takeIf { it >= 0 } ?: if (list.isEmpty()) -1 else 0
                scanned = true
                scanning = false
                if (player == null) current?.let { loadArt(it) }
                onChange()
                then?.invoke()
            }
        }.start()
    }

    private fun query(): List<Track> {
        val out = ArrayList<Track>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val projection = arrayOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST
        )
        ctx.contentResolver.query(
            base, projection, MediaStore.Audio.Media.IS_MUSIC + " != 0", null,
            MediaStore.Audio.Media.TITLE + " COLLATE NOCASE"
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val artist = c.getString(artistCol)?.takeIf { it != "<unknown>" } ?: ""
                out.add(Track(id, ContentUris.withAppendedId(base, id), c.getString(titleCol) ?: "Không tên", artist))
            }
        }
        return out
    }

    fun play(i: Int, startAt: Int = 0) {
        if (tracks.isEmpty()) return
        index = ((i % tracks.size) + tracks.size) % tracks.size
        val track = tracks[index]
        sp.edit().putLong("trackId", track.id).putInt("position", 0).apply()
        releasePlayer()
        if (!requestFocus()) {
            isPlaying = false
            publish()
            return
        }
        val mp = MediaPlayer()
        player = mp
        prepared = false
        try {
            mp.setAudioAttributes(attributes)
            mp.setDataSource(ctx, track.uri)
            mp.setOnPreparedListener {
                if (player !== it) return@setOnPreparedListener
                prepared = true
                failures = 0
                if (startAt > 0) it.seekTo(startAt)
                it.start()
                isPlaying = true
                publish()
            }
            mp.setOnCompletionListener { if (player === it) next() }
            mp.setOnErrorListener { p, _, _ ->
                if (player === p) skipBroken()
                true
            }
            mp.prepareAsync()
        } catch (e: Exception) {
            skipBroken()
            return
        }
        art = null
        loadArt(track)
        isPlaying = true
        publish()
    }

    /** Bài lỗi (file hỏng, USB vừa rút): thử bài kế, quá 5 bài lỗi liền thì dừng. */
    private fun skipBroken() {
        failures++
        if (failures < 5 && tracks.size > 1) handler.post { next() }
        else {
            failures = 0
            releasePlayer()
            isPlaying = false
            publish()
        }
    }

    fun playPause() = if (isPlaying) pause() else resume()

    fun resume() {
        val mp = player
        if (mp != null && prepared) {
            if (!requestFocus()) return
            mp.start()
            isPlaying = true
            publish()
        } else if (mp == null && tracks.isNotEmpty()) {
            val saved = if (current?.id == sp.getLong("trackId", -1L)) sp.getInt("position", 0) else 0
            play(index.coerceAtLeast(0), saved)
        }
    }

    fun pause() {
        val mp = player
        if (mp != null && prepared && mp.isPlaying) {
            mp.pause()
            sp.edit().putInt("position", mp.currentPosition).apply()
        }
        isPlaying = false
        publish()
    }

    fun next() {
        if (tracks.isEmpty()) return
        val n = if (shuffle && tracks.size > 1) {
            var r: Int
            do r = (Math.random() * tracks.size).toInt() while (r == index)
            r
        } else index + 1
        play(n)
    }

    fun previous() {
        if (tracks.isEmpty()) return
        val mp = player
        if (mp != null && prepared && mp.currentPosition > 4000) {
            mp.seekTo(0)
            publish()
        } else play(index - 1)
    }

    /** Nhường hẳn phím media cho app khác: dừng, nhớ chỗ đang nghe, tắt phiên phát. Bấm phát lại sẽ nghe tiếp. */
    fun park() {
        if (player == null) return
        pause()
        releasePlayer()
        session.isActive = false
        onChange()
    }

    fun release() {
        pause()
        releasePlayer()
        session.release()
    }

    private fun releasePlayer() {
        player?.let {
            try {
                it.release()
            } catch (e: Exception) {
                // Đã giải phóng.
            }
        }
        player = null
        prepared = false
    }

    private fun requestFocus(): Boolean {
        val result = if (Build.VERSION.SDK_INT >= 26) {
            val req = focusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener(focusListener, handler)
                .build()
                .also { focusRequest = it }
            audio.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audio.requestAudioFocus(focusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        return result == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    }

    /** Ảnh bìa nhúng trong file nhạc, thu nhỏ cho nhẹ. */
    private fun loadArt(track: Track) {
        Thread {
            val bmp = try {
                val r = MediaMetadataRetriever()
                try {
                    r.setDataSource(ctx, track.uri)
                    r.embeddedPicture?.let { bytes ->
                        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                        var sample = 1
                        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 500) sample *= 2
                        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                    }
                } finally {
                    r.release()
                }
            } catch (e: Exception) {
                null
            }
            handler.post {
                if (current?.id == track.id) {
                    art = bmp
                    publish()
                }
            }
        }.start()
    }

    /** Báo cho giao diện và cho hệ thống (màn hình khoá, nút vô lăng) trạng thái mới. */
    private fun publish() {
        val t = current
        val position = player?.takeIf { prepared }?.currentPosition?.toLong() ?: 0L
        session.setPlaybackState(
            PlaybackState.Builder()
                .setActions(
                    PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                        PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                        PlaybackState.ACTION_STOP
                )
                .setState(
                    if (isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED,
                    position, 1f
                )
                .build()
        )
        if (t != null) {
            session.setMetadata(
                MediaMetadata.Builder()
                    .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                    .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                    .apply { art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
                    .build()
            )
        }
        session.isActive = player != null
        onChange()
    }

    companion object {
        val PERMISSION: String =
            if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
            else Manifest.permission.READ_EXTERNAL_STORAGE
    }
}
