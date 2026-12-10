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
                // A clear rising three-note arpeggio (E5, G#5, B5) so it's audible.
                val notes = listOf(659.25 to 0.12, 830.61 to 0.12, 987.77 to 0.34)
                val out = ArrayList<Short>()
                for ((freq, dur) in notes) {
                    val n = (sr * dur).toInt()
                    val atk = sr * 0.006
                    val rel = sr * 0.06
                    for (i in 0 until n) {
                        val t = i.toDouble() / sr
                        val env = min(1.0, i / atk) * min(1.0, (n - i) / rel)
                        // Base tone plus a soft second harmonic for a fuller, louder sound.
                        val s = (sin(2 * PI * freq * t) + 0.3 * sin(4 * PI * freq * t)) * env * 0.5
                        out.add((s.coerceIn(-1.0, 1.0) * Short.MAX_VALUE).toInt().toShort())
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
