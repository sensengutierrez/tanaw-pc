package com.bench.tanaw.ui

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/** A short, synthesized two-note chime played when the app opens (no asset file). */
object Chime {
    fun play() {
        Thread {
            runCatching {
                val sr = 44100
                val notes = listOf(659.25 to 0.10, 987.77 to 0.24) // E5 then B5
                val out = ArrayList<Short>()
                for ((freq, dur) in notes) {
                    val n = (sr * dur).toInt()
                    val atk = sr * 0.008
                    val rel = sr * 0.05
                    for (i in 0 until n) {
                        val t = i.toDouble() / sr
                        val env = min(1.0, i / atk) * min(1.0, (n - i) / rel)
                        val s = sin(2 * PI * freq * t) * env * 0.35
                        out.add((s * Short.MAX_VALUE).toInt().toShort())
                    }
                }
                val buf = ShortArray(out.size) { out[it] }
                val track = AudioTrack(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                    AudioFormat.Builder()
                        .setSampleRate(sr)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build(),
                    buf.size * 2, AudioTrack.MODE_STATIC, AudioManager.AUDIO_SESSION_ID_GENERATE,
                )
                track.write(buf, 0, buf.size)
                track.play()
                Thread.sleep((buf.size.toLong() * 1000 / sr) + 150)
                track.stop(); track.release()
            }
        }.start()
    }
}
