package com.bench.tanaw.net

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Plays the host's audio packets ([2][u8 channels][u32 rate] + µ-law). The
 * AudioTrack is (re)created whenever the channel count or sample rate changes.
 */
class AudioPlayer {
    private var track: AudioTrack? = null
    private var rate = 0
    private var channels = 0
    @Volatile var muted = false

    @Synchronized
    fun play(data: ByteArray) {
        if (muted || data.size <= 6) return
        val ch = data[1].toInt() and 0xff
        val r = ((data[2].toInt() and 0xff) shl 24) or
            ((data[3].toInt() and 0xff) shl 16) or
            ((data[4].toInt() and 0xff) shl 8) or
            (data[5].toInt() and 0xff)
        if (ch !in 1..2 || r < 4000 || r > 48000) return
        val t = ensure(r, ch) ?: return
        val pcm = Mulaw.decode(data, 6)
        t.write(pcm, 0, pcm.size)
    }

    private fun ensure(r: Int, ch: Int): AudioTrack? {
        if (track != null && r == rate && ch == channels) return track
        release()
        rate = r; channels = ch
        val mask = if (ch == 1) AudioFormat.CHANNEL_OUT_MONO else AudioFormat.CHANNEL_OUT_STEREO
        val min = AudioTrack.getMinBufferSize(r, mask, AudioFormat.ENCODING_PCM_16BIT)
        if (min <= 0) return null
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(r)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(mask)
                    .build()
            )
            .setBufferSizeInBytes(maxOf(min, r * ch * 2 / 4)) // ~250 ms
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        t.play()
        track = t
        return t
    }

    @Synchronized
    fun release() {
        track?.let { runCatching { it.stop() }; it.release() }
        track = null; rate = 0; channels = 0
    }
}
