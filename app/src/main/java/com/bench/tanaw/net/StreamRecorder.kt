package com.bench.tanaw.net

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import android.view.Surface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records the PC screen being watched (the stream itself, not the phone's own
 * screen, so the side bar / game pad never show up in the video) plus the PC's
 * sound into an MP4 in the phone's Movies/TanawPC folder.
 *
 * Light on the phone: hardware H.264 + AAC encoders, frames drawn at a fixed
 * [FPS] from the latest received picture (repeating it while the PC screen is
 * still), audio padded with silence when the PC sends none (muted), so picture
 * and sound always stay in step. The bit rate is set from the picture size so a
 * game stays sharp instead of blurring.
 */
class StreamRecorder private constructor(
    private val context: Context,
    private val width: Int,
    private val height: Int,
) {
    companion object {
        const val FPS = 20
        private const val AUDIO_RATE = 48000
        private const val AUDIO_CH = 2

        /** Starts recording at the size of [first] (the current PC frame). */
        fun start(context: Context, first: Bitmap): StreamRecorder? = runCatching {
            // H.264 wants even sizes; keep it at most 1920 wide for light encoding.
            var w = first.width; var h = first.height
            if (w > 1920) { h = h * 1920 / w; w = 1920 }
            w = w and 1.inv(); h = h and 1.inv()
            StreamRecorder(context.applicationContext, w, h).also { it.begin(first) }
        }.getOrNull()
    }

    @Volatile private var latest: Bitmap? = null
    @Volatile private var running = false
    private val pcmLock = Object()
    private var pcm = ShortArray(AUDIO_RATE * AUDIO_CH * 2) // ~2 s ring
    private var pcmLen = 0

    private lateinit var video: MediaCodec
    private lateinit var audio: MediaCodec
    private lateinit var surface: Surface
    private lateinit var muxer: MediaMuxer
    private var pfd: ParcelFileDescriptor? = null
    private var uri: Uri? = null
    private var file: File? = null
    private var vTrack = -1
    private var aTrack = -1
    private var muxStarted = false
    /** Encoded samples that arrive before both tracks are known (kept, not lost). */
    private val pending = ArrayList<Triple<Boolean, java.nio.ByteBuffer, MediaCodec.BufferInfo>>()
    private var thread: Thread? = null
    @Volatile var startedAtMs = 0L
        private set
    /** Where the finished video was saved, for the "saved" message. */
    var savedName: String = ""
        private set

    private fun begin(first: Bitmap) {
        latest = first
        val vf = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            val bps = (width.toLong() * height * FPS / 8).toInt().coerceIn(2_500_000, 8_000_000)
            setInteger(MediaFormat.KEY_BIT_RATE, bps)
            setInteger(MediaFormat.KEY_FRAME_RATE, FPS)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
        }
        video = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        video.configure(vf, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        surface = video.createInputSurface()

        val af = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, AUDIO_RATE, AUDIO_CH).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, 160_000)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 16384)
        }
        audio = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        audio.configure(af, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)

        val name = "TanawPC_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date()) + ".mp4"
        savedName = "Movies/TanawPC/$name"
        muxer = if (Build.VERSION.SDK_INT >= 29) {
            val cv = ContentValues().apply {
                put(MediaStore.Video.Media.DISPLAY_NAME, name)
                put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
                put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/TanawPC")
                put(MediaStore.Video.Media.IS_PENDING, 1)
            }
            val u = context.contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, cv)
                ?: error("cannot create video")
            uri = u
            val fd = context.contentResolver.openFileDescriptor(u, "rw") ?: error("cannot open video")
            pfd = fd
            MediaMuxer(fd.fileDescriptor, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        } else {
            // Android 8/9: app's own Movies folder (no storage permission needed).
            val dir = File(context.getExternalFilesDir(Environment.DIRECTORY_MOVIES), "TanawPC").apply { mkdirs() }
            val f = File(dir, name)
            file = f
            savedName = f.absolutePath
            MediaMuxer(f.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        }

        video.start(); audio.start()
        running = true
        startedAtMs = System.currentTimeMillis()
        thread = Thread({ loop() }, "tanaw-recorder").apply { start() }
    }

    /** Newest PC picture; drawn on the next video tick. */
    fun onFrame(bmp: Bitmap) { latest = bmp }

    /** PC sound packet ([2][ch][u32 rate] + µ-law), as the player receives it. */
    fun onAudio(data: ByteArray) {
        if (!running || data.size <= 6) return
        val ch = data[1].toInt() and 0xff
        val r = ((data[2].toInt() and 0xff) shl 24) or ((data[3].toInt() and 0xff) shl 16) or
            ((data[4].toInt() and 0xff) shl 8) or (data[5].toInt() and 0xff)
        if (ch !in 1..2 || r < 4000 || r > 48000) return
        val src = Mulaw.decode(data, 6)
        val out = toStereo48k(src, r, ch)
        synchronized(pcmLock) {
            if (pcmLen + out.size > pcm.size) {
                // Too far behind: drop the oldest so we never grow unbounded.
                val drop = pcmLen + out.size - pcm.size
                System.arraycopy(pcm, drop, pcm, 0, pcmLen - drop)
                pcmLen -= drop
            }
            System.arraycopy(out, 0, pcm, pcmLen, out.size)
            pcmLen += out.size
        }
    }

    fun stop(): Boolean {
        if (!running) return false
        running = false
        thread?.join(4000)
        return finish()
    }

    // --- internals ---

    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val dst = Rect()

    private fun loop() {
        val t0 = System.nanoTime()
        var frameNo = 0L
        var audioSamples = 0L // per channel, written so far
        val bufInfo = MediaCodec.BufferInfo()
        while (running) {
            val due = t0 + frameNo * 1_000_000_000L / FPS
            val wait = due - System.nanoTime()
            if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
            drawFrame()
            frameNo++
            // Audio: write exactly as many samples as wall time says, padding
            // with silence when the PC sent none, so sound stays in step.
            val elapsedUs = (System.nanoTime() - t0) / 1000
            val wantSamples = elapsedUs * AUDIO_RATE / 1_000_000
            if (wantSamples > audioSamples) {
                val n = (wantSamples - audioSamples).toInt()
                feedAudio(n, audioSamples * 1_000_000 / AUDIO_RATE)
                audioSamples += n
            }
            drain(video, bufInfo, false, isVideo = true)
            drain(audio, bufInfo, false, isVideo = false)
        }
        // End of stream for both encoders, then drain what's left.
        runCatching { video.signalEndOfInputStream() }
        runCatching {
            val i = audio.dequeueInputBuffer(10_000)
            if (i >= 0) audio.queueInputBuffer(i, 0, 0, audioSamples * 1_000_000 / AUDIO_RATE, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
        }
        drain(video, bufInfo, true, isVideo = true)
        drain(audio, bufInfo, true, isVideo = false)
    }

    private fun drawFrame() {
        val bmp = latest ?: return
        if (bmp.isRecycled) return
        val c = runCatching {
            if (Build.VERSION.SDK_INT >= 23) surface.lockHardwareCanvas() else surface.lockCanvas(null)
        }.getOrNull() ?: return
        try {
            c.drawColor(Color.BLACK)
            // Fit the picture, keeping its shape, if the PC's size changed mid-recording.
            val s = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
            val dw = (bmp.width * s).toInt(); val dh = (bmp.height * s).toInt()
            dst.set((width - dw) / 2, (height - dh) / 2, (width + dw) / 2, (height + dh) / 2)
            c.drawBitmap(bmp, null, dst, paint)
        } finally {
            surface.unlockCanvasAndPost(c)
        }
    }

    private fun feedAudio(samplesPerCh: Int, ptsUs: Long) {
        var left = samplesPerCh
        var pts = ptsUs
        while (left > 0) {
            val idx = audio.dequeueInputBuffer(5_000)
            if (idx < 0) return
            val buf = audio.getInputBuffer(idx) ?: return
            buf.clear()
            val n = minOf(left, buf.capacity() / (2 * AUDIO_CH), 4096)
            val chunk = ShortArray(n * AUDIO_CH)
            synchronized(pcmLock) {
                val take = minOf(pcmLen, chunk.size)
                System.arraycopy(pcm, 0, chunk, 0, take)
                System.arraycopy(pcm, take, pcm, 0, pcmLen - take)
                pcmLen -= take
            }
            buf.order(java.nio.ByteOrder.LITTLE_ENDIAN).asShortBuffer().put(chunk)
            audio.queueInputBuffer(idx, 0, chunk.size * 2, pts, 0)
            pts += n.toLong() * 1_000_000 / AUDIO_RATE
            left -= n
        }
    }

    private fun drain(codec: MediaCodec, info: MediaCodec.BufferInfo, untilEos: Boolean, isVideo: Boolean) {
        val deadline = System.nanoTime() + if (untilEos) 3_000_000_000L else 0L
        while (true) {
            val idx = codec.dequeueOutputBuffer(info, if (untilEos) 10_000 else 0)
            when {
                idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                    if (!untilEos || System.nanoTime() > deadline) return
                }
                idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                    synchronized(this) {
                        if (isVideo) vTrack = muxer.addTrack(codec.outputFormat)
                        else aTrack = muxer.addTrack(codec.outputFormat)
                        if (vTrack >= 0 && aTrack >= 0 && !muxStarted) {
                            muxer.start(); muxStarted = true
                            for ((v, b, i) in pending) muxer.writeSampleData(if (v) vTrack else aTrack, b, i)
                            pending.clear()
                        }
                    }
                }
                idx >= 0 -> {
                    val out = codec.getOutputBuffer(idx)
                    val track = if (isVideo) vTrack else aTrack
                    if (out != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                        out.position(info.offset); out.limit(info.offset + info.size)
                        if (muxStarted && track >= 0) {
                            muxer.writeSampleData(track, out, info)
                        } else if (pending.size < 200) {
                            val copy = java.nio.ByteBuffer.allocate(info.size).put(out).also { it.flip() }
                            val ci = MediaCodec.BufferInfo().also { it.set(0, info.size, info.presentationTimeUs, info.flags) }
                            pending.add(Triple(isVideo, copy, ci))
                        }
                    }
                    codec.releaseOutputBuffer(idx, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) return
                }
            }
        }
    }

    private fun finish(): Boolean {
        val ok = muxStarted
        runCatching { video.stop() }; runCatching { video.release() }
        runCatching { audio.stop() }; runCatching { audio.release() }
        runCatching { surface.release() }
        runCatching { if (muxStarted) muxer.stop() }
        runCatching { muxer.release() }
        runCatching { pfd?.close() }
        val u = uri
        if (u != null) {
            if (ok) {
                val cv = ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }
                runCatching { context.contentResolver.update(u, cv, null, null) }
            } else runCatching { context.contentResolver.delete(u, null, null) }
        }
        if (!ok) file?.delete()
        return ok
    }

    /** Resample PC audio to 48 kHz stereo (linear), the format the AAC encoder takes. */
    private fun toStereo48k(src: ShortArray, rate: Int, ch: Int): ShortArray {
        val inFrames = src.size / ch
        if (inFrames == 0) return ShortArray(0)
        val outFrames = (inFrames.toLong() * AUDIO_RATE / rate).toInt()
        val out = ShortArray(outFrames * 2)
        for (i in 0 until outFrames) {
            val pos = i.toDouble() * rate / AUDIO_RATE
            val a = pos.toInt().coerceAtMost(inFrames - 1)
            val b = (a + 1).coerceAtMost(inFrames - 1)
            val f = pos - a
            for (c in 0 until 2) {
                val sc = if (ch == 1) 0 else c
                val va = src[a * ch + sc]; val vb = src[b * ch + sc]
                out[i * 2 + c] = (va + (vb - va) * f).toInt().toShort()
            }
        }
        return out
    }
}
