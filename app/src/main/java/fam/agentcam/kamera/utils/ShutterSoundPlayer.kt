package fam.agentcam.kamera.utils

import android.content.Context
import android.media.AudioAttributes
import android.media.SoundPool

/** Lightweight asset-backed shutter sound player. */
class ShutterSoundPlayer(private val context: Context) {
    private var pool: SoundPool? = SoundPool.Builder()
        .setMaxStreams(1)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        )
        .build()
    private var shutterId: Int = 0

    init {
        runCatching {
            context.assets.openFd("shutter.mp3").use { fd ->
                shutterId = pool?.load(fd, 1) ?: 0
            }
        }.onFailure {
            PLog.w("ShutterSoundPlayer", "Failed to load shutter.mp3", it)
        }
    }

    fun play() {
        val id = shutterId
        if (id != 0) {
            pool?.play(id, 1f, 1f, 1, 0, 1f)
        }
    }

    fun release() {
        pool?.release()
        pool = null
        shutterId = 0
    }
}
