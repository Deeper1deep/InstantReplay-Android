package com.deeper1deep.instantreplay.capture

import android.annotation.SuppressLint
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.projection.MediaProjection
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Log
import android.view.Surface
import com.deeper1deep.instantreplay.data.Compression
import com.deeper1deep.instantreplay.data.Prefs
import com.deeper1deep.instantreplay.data.Quality
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.max
import kotlin.math.min

/** Computes encoder geometry/bitrate from user settings. Pure function so it can be unit tested. */
object EncoderConfig {
    data class Out(val width: Int, val height: Int, val fps: Int, val bitrate: Int)

    fun compute(
        screenW: Int, screenH: Int, quality: Quality, fps: Int,
        compression: Compression, light: Boolean,
    ): Out {
        val short = min(screenW, screenH)
        var target = when (quality) {
            Quality.AUTO -> min(short, 1080)
            else -> min(short, quality.shortSide)
        }
        var useFps = fps
        if (light) {
            target = min(target, 720)
            useFps = min(useFps, 30)
        }
        val scale = target.toDouble() / short
        val w = even((screenW * scale).toInt())
        val h = even((screenH * scale).toInt())
        val bitrate = (w.toLong() * h * useFps * compression.bitsPerPixel).toLong()
            .coerceIn(1_000_000L, 20_000_000L).toInt()
        return Out(w, h, useFps, bitrate)
    }

    private fun even(v: Int) = max(2, v and 1.inv())
}

/**
 * Continuous screen encoder. One VirtualDisplay + one video encoder run for the whole session;
 * encoded samples are written into short MP4 segments that rotate on keyframes. Saving a replay
 * never touches this pipeline, so recording is never interrupted.
 */
class RollingEngine(
    private val context: Context,
    private val projection: MediaProjection,
    private val store: SegmentStore,
    private val prefs: Prefs,
    private val onFatal: (String) -> Unit,
    private val onSegment: () -> Unit,
) {
    private val tag = "RollingEngine"
    private val running = AtomicBoolean(false)

    private var videoCodec: MediaCodec? = null
    private var inputSurface: Surface? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var videoThread: Thread? = null

    private var audioCodec: MediaCodec? = null
    private var audioRecord: AudioRecord? = null
    private var audioThread: Thread? = null
    private var audioEncodeThread: Thread? = null

    private val lock = Object()
    private var videoFormat: MediaFormat? = null
    private var audioFormat: MediaFormat? = null
    private var muxer: MediaMuxer? = null
    private var videoTrack = -1
    private var audioTrack = -1
    private var partFile: File? = null
    private var segStartMs = 0L
    private var segBasePtsUs = 0L
    private var segStartRealtimeUs = 0L
    private var audioWanted = false

    private val segmentLenMs = 5_000L
    @Volatile var lastFrameMs = 0L
        private set
    @Volatile var audioRunning = false
        private set

    lateinit var config: EncoderConfig.Out
        private set

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            if (running.get()) onFatal("Screen capture was stopped by the system")
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            com.deeper1deep.instantreplay.data.RecorderState.update {
                it.copy(message = if (isVisible) null else "The recorded app is not visible - nothing is being captured until you return to it")
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun start(metrics: DisplayMetrics, withAudio: Boolean) {
        check(running.compareAndSet(false, true)) { "already running" }
        config = EncoderConfig.compute(
            metrics.widthPixels, metrics.heightPixels, prefs.quality, prefs.fps,
            prefs.compression, prefs.lightMode,
        )
        projection.registerCallback(projectionCallback, null)

        val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, config.width, config.height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, config.bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, config.fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
            // Repeat last frame when screen is static so segments never starve.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / max(1, config.fps / 2))
        }
        val vc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        vc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = vc.createInputSurface()
        vc.start()
        videoCodec = vc

        virtualDisplay = projection.createVirtualDisplay(
            "InstantReplay", config.width, config.height, metrics.densityDpi,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null,
        )

        audioWanted = withAudio && startAudio()
        videoThread = Thread({ videoLoop(vc) }, "ir-video").also { it.start() }
    }

    /** Starts AudioPlaybackCapture; returns false (and records without audio) if unavailable. */
    @SuppressLint("MissingPermission")
    private fun startAudio(): Boolean = try {
        val cfg = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .build()
        val af = AudioFormat.Builder()
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(SAMPLE_RATE)
            .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
            .build()
        val minBuf = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord.Builder()
            .setAudioPlaybackCaptureConfig(cfg)
            .setAudioFormat(af)
            .setBufferSizeInBytes(max(minBuf * 4, 32 * 1024))
            .build()
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release(); false
        } else {
            val ac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            ac.configure(
                MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, 2).apply {
                    setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
                    setInteger(MediaFormat.KEY_BIT_RATE, 128_000)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 64 * 1024)
                },
                null, null, MediaCodec.CONFIGURE_FLAG_ENCODE,
            )
            ac.start()
            rec.startRecording()
            audioCodec = ac
            audioRecord = rec
            audioRunning = true
            audioThread = Thread({ audioFeedLoop(rec, ac) }, "ir-audio-in").also { it.start() }
            audioEncodeThread = Thread({ audioDrainLoop(ac) }, "ir-audio-out").also { it.start() }
            true
        }
    } catch (t: Throwable) {
        Log.w(tag, "Audio capture unavailable: ${t.message}")
        false
    }

    private fun audioFeedLoop(rec: AudioRecord, codec: MediaCodec) {
        val buf = ByteArray(8 * 1024)
        try {
            while (running.get()) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) { Thread.sleep(5); continue }
                var off = 0
                while (off < n && running.get()) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx < 0) continue
                    val ib = codec.getInputBuffer(idx) ?: continue
                    ib.clear()
                    val len = min(ib.remaining(), n - off)
                    ib.put(buf, off, len)
                    codec.queueInputBuffer(idx, 0, len, System.nanoTime() / 1000, 0)
                    off += len
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "audio feed ended: ${t.message}")
        }
    }

    private fun audioDrainLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (running.get()) {
                val idx = codec.dequeueOutputBuffer(info, 20_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) { audioFormat = codec.outputFormat }
                    idx >= 0 -> {
                        val out = codec.getOutputBuffer(idx)
                        if (out != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            writeAudio(out, info)
                        }
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(tag, "audio drain ended: ${t.message}")
        }
    }

    private fun videoLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (running.get()) {
                val idx = codec.dequeueOutputBuffer(info, 50_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) { videoFormat = codec.outputFormat }
                    idx >= 0 -> {
                        val out = codec.getOutputBuffer(idx)
                        if (out != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            writeVideo(out, info, codec)
                        }
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
                if (usageLow()) { onFatal("Storage is almost full - recording stopped safely"); break }
            }
        } catch (t: Throwable) {
            if (running.get()) onFatal("Encoder error: ${t.message}")
        }
    }

    private var lastSpaceCheck = 0L
    private fun usageLow(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastSpaceCheck < 5_000) return false
        lastSpaceCheck = now
        return store.dir.usableSpace < MIN_FREE_BYTES
    }

    private fun writeVideo(buf: java.nio.ByteBuffer, info: MediaCodec.BufferInfo, codec: MediaCodec) {
        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        synchronized(lock) {
            val now = System.currentTimeMillis()
            lastFrameMs = now
            val vf = videoFormat ?: return
            if (audioWanted && audioFormat == null) return // wait until both formats exist
            if (muxer != null && key && now - segStartMs >= segmentLenMs) closeSegmentLocked(now)
            if (muxer == null) {
                if (!key) return // segments must start on a keyframe
                openSegmentLocked(vf, now, info.presentationTimeUs)
            }
            val m = muxer ?: return
            val bi = MediaCodec.BufferInfo().apply {
                set(info.offset, info.size, max(0L, info.presentationTimeUs - segBasePtsUs), info.flags)
            }
            buf.position(info.offset); buf.limit(info.offset + info.size)
            try { m.writeSampleData(videoTrack, buf, bi) } catch (t: Throwable) { Log.w(tag, "video write: ${t.message}") }
        }
    }

    private fun writeAudio(buf: java.nio.ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(lock) {
            val m = muxer ?: return
            if (audioTrack < 0) return
            val pts = info.presentationTimeUs - segBasePtsUs
            if (pts < 0) return
            val bi = MediaCodec.BufferInfo().apply { set(info.offset, info.size, pts, info.flags) }
            buf.position(info.offset); buf.limit(info.offset + info.size)
            try { m.writeSampleData(audioTrack, buf, bi) } catch (t: Throwable) { Log.w(tag, "audio write: ${t.message}") }
        }
    }

    private fun openSegmentLocked(vf: MediaFormat, nowMs: Long, basePts: Long) {
        val part = store.newPartFile(nowMs)
        val m = MediaMuxer(part.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        videoTrack = m.addTrack(vf)
        audioTrack = if (audioWanted) audioFormat?.let { m.addTrack(it) } ?: -1 else -1
        m.start()
        muxer = m; partFile = part; segStartMs = nowMs; segBasePtsUs = basePts
    }

    private fun closeSegmentLocked(endMs: Long) {
        val m = muxer ?: return
        try { m.stop() } catch (t: Throwable) { Log.w(tag, "muxer stop: ${t.message}") }
        try { m.release() } catch (_: Throwable) {}
        muxer = null; videoTrack = -1; audioTrack = -1
        partFile?.let { p ->
            if (p.length() > 0) store.finish(p, segStartMs, endMs) else p.delete()
        }
        partFile = null
        store.prune(endMs, prefs.bufferMinutes * 60_000L + segmentLenMs * 3, prefs.maxBufferMb * 1024L * 1024L)
        onSegment()
    }

    /** Stops everything. The in-progress segment is finalized so its last seconds remain usable. */
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { projection.unregisterCallback(projectionCallback) }
        runCatching { audioRecord?.stop() }
        listOf(videoThread, audioThread, audioEncodeThread).forEach { runCatching { it?.join(500) } }
        synchronized(lock) { closeSegmentLocked(System.currentTimeMillis()) }
        runCatching { virtualDisplay?.release() }
        runCatching { inputSurface?.release() }
        runCatching { videoCodec?.stop(); videoCodec?.release() }
        runCatching { audioCodec?.stop(); audioCodec?.release() }
        runCatching { audioRecord?.release() }
        runCatching { projection.stop() }
        audioRunning = false
    }

    /** Resizes the virtual display on rotation without recreating the session. */
    fun onConfigurationChanged(metrics: DisplayMetrics) {
        // The encoder surface has fixed size; keep the display at encoder size and let the system letterbox.
        virtualDisplay?.resize(config.width, config.height, metrics.densityDpi)
    }

    /** Asks the encoder for a keyframe (used so a save can include fresh data quickly). */
    fun requestKeyFrame() {
        videoCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        const val MIN_FREE_BYTES = 300L * 1024 * 1024
    }
}
