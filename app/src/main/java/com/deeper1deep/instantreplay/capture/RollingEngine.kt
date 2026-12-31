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
import com.deeper1deep.instantreplay.util.AppLog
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

    /** One step smaller (same aspect ratio) for encoders that reject a size. */
    fun shrink(o: Out): Out = o.copy(width = even((o.width * 0.75).toInt()), height = even((o.height * 0.75).toInt()))

    private fun even(v: Int) = max(2, v and 1.inv())
}

/** Real physical size of the default display in its CURRENT rotation (not the app window, not a cached value). */
object DisplayGeometry {
    @Suppress("DEPRECATION")
    fun real(context: Context): DisplayMetrics {
        val dm = DisplayMetrics()
        val d = context.getSystemService(DisplayManager::class.java).getDisplay(android.view.Display.DEFAULT_DISPLAY)
        d.getRealMetrics(dm)
        return dm
    }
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
    @Volatile private var videoGen = 0
    private val reconfLock = Object()
    private var reconfThread: android.os.HandlerThread? = null
    private var reconfHandler: android.os.Handler? = null
    private var displayListener: DisplayManager.DisplayListener? = null
    private var density = 0
    private val sourceTracker = SourceTracker()
    private var segW = 0
    private var segH = 0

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
    @Volatile private var audioWanted = false
    private var sessionStartMs = 0L
    private var openFailures = 0

    private val segmentLenMs = 5_000L
    /** Set by [flushCurrentSegment]: rotate at the next keyframe however young the segment is. */
    @Volatile private var rotateRequested = false
    /** Bumped every time a segment is finalised, so a flush can tell its segment landed on disk. */
    @Volatile private var closedSegments = 0
    @Volatile var lastFrameMs = 0L
        private set
    @Volatile var audioRunning = false
        private set

    @Volatile lateinit var config: EncoderConfig.Out
        private set

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            AppLog.w(tag, "projection onStop")
            if (running.get()) onFatal("Screen capture was stopped by the system")
        }

        /** API 34+: the captured surface changed size (single-app window resized / rotated). */
        override fun onCapturedContentResize(width: Int, height: Int) {
            AppLog.i(tag, "captured content resized to ${width}x$height")
            reconfHandler?.post {
                val real = DisplayGeometry.real(context)
                sourceTracker.onContent(width, height, android.os.SystemClock.elapsedRealtime())
                AppLog.i(tag, "source: content ${width}x$height, display ${real.widthPixels}x${real.heightPixels}, encoder ${config.width}x${config.height}")
                scheduleAdapt()
            }
        }

        override fun onCapturedContentVisibilityChanged(isVisible: Boolean) {
            com.deeper1deep.instantreplay.data.RecorderState.update {
                it.copy(message = if (isVisible) null else "The recorded app is not visible - nothing is being captured until you return to it")
            }
        }
    }

    /** Size of what is really being captured right now (display in its current rotation, or the single app's window). */
    private fun currentSource(): Pair<Int, Int> {
        val real = DisplayGeometry.real(context)
        return sourceTracker.current(real.widthPixels, real.heightPixels, android.os.SystemClock.elapsedRealtime())
    }

    private fun computeConfig(w: Int, h: Int) = EncoderConfig.compute(w, h, prefs.quality, prefs.fps, prefs.compression, prefs.lightMode)

    /** Creates + starts an AVC surface encoder; steps the size down if the codec rejects it. */
    private fun openEncoder(start: EncoderConfig.Out): Triple<MediaCodec, Surface, EncoderConfig.Out> {
        var c = start
        var last: Throwable? = null
        repeat(4) {
            try {
                val fmt = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, c.width, c.height).apply {
                    setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                    setInteger(MediaFormat.KEY_BIT_RATE, c.bitrate)
                    setInteger(MediaFormat.KEY_FRAME_RATE, c.fps)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                    setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_VBR)
                    // Repeat last frame when screen is static so segments never starve.
                    setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 1_000_000L / max(1, c.fps / 2))
                }
                val vc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                try {
                    vc.configure(fmt, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                    val surf = vc.createInputSurface()
                    vc.start()
                    return Triple(vc, surf, c)
                } catch (t: Throwable) { runCatching { vc.release() }; throw t }
            } catch (t: Throwable) {
                last = t; c = EncoderConfig.shrink(c)
            }
        }
        throw IllegalStateException("No supported video size (${start.width}x${start.height}): ${last?.message}")
    }

    @SuppressLint("MissingPermission")
    fun start(metrics: DisplayMetrics, withAudio: Boolean) {
        check(running.compareAndSet(false, true)) { "already running" }
        density = metrics.densityDpi
        val (sw, sh) = currentSource()
        projection.registerCallback(projectionCallback, null)
        reconfThread = android.os.HandlerThread("ir-reconf").also { it.start() }
        reconfHandler = android.os.Handler(reconfThread!!.looper)

        val (vc, surface, cfg) = openEncoder(computeConfig(sw, sh))
        config = cfg
        AppLog.i(tag, "start: source ${sw}x$sh -> encoder ${cfg.width}x${cfg.height}@${cfg.fps} ${cfg.bitrate / 1000} kbps, audio=$withAudio")
        inputSurface = surface
        videoCodec = vc

        virtualDisplay = projection.createVirtualDisplay(
            "InstantReplay", config.width, config.height, density,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, inputSurface, null, null,
        ) ?: throw IllegalStateException("Could not create the capture display")

        // Follow rotations / size changes of the real display for the whole session.
        val dmgr = context.getSystemService(DisplayManager::class.java)
        displayListener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) {}
            override fun onDisplayRemoved(displayId: Int) {}
            override fun onDisplayChanged(displayId: Int) { if (displayId == android.view.Display.DEFAULT_DISPLAY) scheduleAdapt() }
        }.also { dmgr.registerDisplayListener(it, reconfHandler) }
        // Do not rely solely on OEM display callbacks; detect portrait↔landscape changes continuously.
        reconfHandler?.postDelayed(rotationPoll, 500)

        sessionStartMs = System.currentTimeMillis()
        audioWanted = withAudio && startAudio()
        val gen = videoGen
        videoThread = Thread({ videoLoop(vc, gen) }, "ir-video").also { it.start() }
    }

    /** Debounced: re-measure the source shortly after the last change (rotation fires several events). */
    private fun scheduleAdapt() {
        val h = reconfHandler ?: return
        h.removeCallbacks(adaptRunnable)
        h.postDelayed(adaptRunnable, 350)
    }
    private val adaptRunnable = Runnable {
        if (running.get()) runCatching { val (w, h) = currentSource(); reconfigure(w, h) }.onFailure { AppLog.w(tag, "reconfigure failed: ${it.message}") }
    }

    /**
     * Fallback rotation watcher. Some Android/OEM builds do not reliably deliver a display-change
     * callback for orientation changes while MediaProjection is active. Poll the real display
     * geometry and rebuild the encoder as soon as its aspect/orientation changes.
     */
    private val rotationPoll = object : Runnable {
        override fun run() {
            if (!running.get()) return
            try {
                val (w, h) = currentSource()
                val target = computeConfig(w, h)
                if (target.width != config.width || target.height != config.height) {
                    AppLog.i(tag, "rotation poll detected source ${w}x${h}; encoder ${config.width}x${config.height} -> ${target.width}x${target.height}")
                    reconfigure(w, h)
                }
            } catch (t: Throwable) {
                AppLog.w(tag, "rotation poll failed: ${t.message}")
            } finally {
                if (running.get()) reconfHandler?.postDelayed(this, 500)
            }
        }
    }

    /**
     * Rebuilds the video encoder for a new source size without stopping the session: the current segment is
     * finalised (kept on disk), a new encoder + surface are attached to the same VirtualDisplay, and the next
     * segment starts with the new size. Segments record their size in their file name so replays never mix sizes.
     */
    private fun reconfigure(srcW: Int, srcH: Int) { synchronized<Unit>(reconfLock) {
        if (!running.get()) return@synchronized
        val target = computeConfig(srcW, srcH)
        if (target.width == config.width && target.height == config.height) return@synchronized
        AppLog.i(tag, "geometry ${config.width}x${config.height} -> ${target.width}x${target.height}")
        val (vc, surface, cfg) = openEncoder(target)
        if (cfg.width == config.width && cfg.height == config.height) { runCatching { vc.stop(); vc.release(); surface.release() }; return@synchronized }
        val oldCodec = videoCodec; val oldSurface = inputSurface; val oldThread = videoThread
        synchronized(lock) {
            closeSegmentLocked(System.currentTimeMillis())   // finalise what was recorded at the old size
            videoFormat = null                                // next segment waits for the new encoder's format
            videoGen++
            config = cfg
        }
        videoCodec = vc; inputSurface = surface
        virtualDisplay?.setSurface(surface)
        virtualDisplay?.resize(cfg.width, cfg.height, density)
        val gen = videoGen
        videoThread = Thread({ videoLoop(vc, gen) }, "ir-video").also { it.start() }
        runCatching { oldThread?.join(800) }
        runCatching { oldCodec?.stop() }; runCatching { oldCodec?.release() }; runCatching { oldSurface?.release() }
        runCatching { vc.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        Unit
    } }

    /** Starts AudioPlaybackCapture; returns false (and records without audio) if unavailable. Every resource is released on failure. */
    @SuppressLint("MissingPermission")
    private fun startAudio(): Boolean {
        if (audioThread != null) return audioRunning          // one audio pipeline per session
        var rec: AudioRecord? = null
        var ac: MediaCodec? = null
        try {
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
            if (minBuf <= 0) { AppLog.w(tag, "Audio capture unavailable: unsupported format (min buffer $minBuf)"); return false }
            rec = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(cfg)
                .setAudioFormat(af)
                .setBufferSizeInBytes(max(minBuf * 4, 32 * 1024))
                .build()
            if (rec.state != AudioRecord.STATE_INITIALIZED) { AppLog.w(tag, "Audio capture unavailable: AudioRecord not initialised"); rec.release(); return false }
            ac = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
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
            val r = rec; val c = ac
            audioThread = Thread({ audioFeedLoop(r, c) }, "ir-audio-in").also { it.start() }
            audioEncodeThread = Thread({ audioDrainLoop(c) }, "ir-audio-out").also { it.start() }
            return true
        } catch (t: Throwable) {
            AppLog.w(tag, "Audio capture unavailable: ${t.message}")
            audioCodec = null; audioRecord = null; audioRunning = false
            runCatching { rec?.stop() }; runCatching { rec?.release() }
            runCatching { ac?.stop() }; runCatching { ac?.release() }
            return false
        }
    }

    private fun audioFeedLoop(rec: AudioRecord, codec: MediaCodec) {
        val buf = ByteArray(8 * 1024)
        val clock = AudioClock(SAMPLE_RATE)
        var errors = 0
        try {
            while (running.get()) {
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) {
                    // 0 = nothing yet; negative = AudioRecord error. Persistent errors end audio, never the recording.
                    if (n < 0 && ++errors > 200) { AppLog.w(tag, "audio read keeps failing ($n); audio stopped"); break }
                    Thread.sleep(5); continue
                }
                errors = 0
                val frames = n / BYTES_PER_FRAME
                val chunkPts = clock.next(frames, System.nanoTime() / 1000)   // same monotonic base as the video surface
                var off = 0
                while (off < n && running.get()) {
                    val idx = codec.dequeueInputBuffer(10_000)
                    if (idx < 0) continue
                    val ib = codec.getInputBuffer(idx) ?: continue
                    ib.clear()
                    val len = min(ib.remaining(), n - off) / BYTES_PER_FRAME * BYTES_PER_FRAME
                    if (len <= 0) break
                    ib.put(buf, off, len)
                    codec.queueInputBuffer(idx, 0, len, clock.at(chunkPts, off / BYTES_PER_FRAME), 0)
                    off += len
                }
            }
        } catch (t: Throwable) {
            AppLog.w(tag, "audio feed ended: ${t.message}")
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
            AppLog.w(tag, "audio drain ended: ${t.message}")
        }
    }

    private fun videoLoop(codec: MediaCodec, gen: Int) {
        val info = MediaCodec.BufferInfo()
        try {
            while (running.get() && gen == videoGen) {
                val idx = codec.dequeueOutputBuffer(info, 50_000)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> synchronized(lock) { if (gen == videoGen) videoFormat = codec.outputFormat }
                    idx >= 0 -> {
                        val out = codec.getOutputBuffer(idx)
                        if (out != null && info.size > 0 && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0) {
                            writeVideo(out, info, gen)
                        }
                        codec.releaseOutputBuffer(idx, false)
                    }
                }
                if (usageLow()) { onFatal("Storage is almost full - recording stopped safely"); break }
            }
        } catch (t: Throwable) {
            if (running.get() && gen == videoGen) { AppLog.e(tag, "encoder error", t); onFatal("Encoder error: ${t.message}") }
        }
    }

    private var lastSpaceCheck = 0L
    private fun usageLow(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastSpaceCheck < 5_000) return false
        lastSpaceCheck = now
        return store.dir.usableSpace < MIN_FREE_BYTES
    }

    private fun writeVideo(buf: java.nio.ByteBuffer, info: MediaCodec.BufferInfo, gen: Int) {
        val key = (info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME) != 0
        synchronized(lock) {
            if (gen != videoGen) return   // frame from a retired encoder (old size)
            val now = System.currentTimeMillis()
            lastFrameMs = now
            val vf = videoFormat ?: return
            if (audioWanted && audioFormat == null) {
                // The AAC encoder normally reports its format within milliseconds. If it never does, record video only
                // instead of freezing the whole recording while waiting for audio that is not coming.
                if (now - sessionStartMs < AUDIO_FORMAT_TIMEOUT_MS) return
                AppLog.w(tag, "audio format never arrived; continuing with video only")
                audioWanted = false
            }
            if (muxer != null && key && (now - segStartMs >= segmentLenMs || rotateRequested)) {
                rotateRequested = false
                closeSegmentLocked(now)
            }
            if (muxer == null) {
                if (!key) return // segments must start on a keyframe
                if (!openSegmentLocked(vf, now, info.presentationTimeUs)) return
            }
            val m = muxer ?: return
            val bi = MediaCodec.BufferInfo().apply {
                set(info.offset, info.size, max(0L, info.presentationTimeUs - segBasePtsUs), info.flags)
            }
            buf.position(info.offset); buf.limit(info.offset + info.size)
            try { m.writeSampleData(videoTrack, buf, bi) } catch (t: Throwable) { AppLog.w(tag, "video write: ${t.message}") }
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
            try { m.writeSampleData(audioTrack, buf, bi) } catch (t: Throwable) { AppLog.w(tag, "audio write: ${t.message}") }
        }
    }

    /** @return false if the segment file could not be created (the frame is dropped and the next keyframe retries). */
    private fun openSegmentLocked(vf: MediaFormat, nowMs: Long, basePts: Long): Boolean {
        val part = store.newPartFile(nowMs)   // re-creates the buffer folder if it was wiped
        var m: MediaMuxer? = null
        try {
            m = MediaMuxer(part.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            val vt = m.addTrack(vf)
            val at = if (audioWanted) audioFormat?.let { m.addTrack(it) } ?: -1 else -1
            m.start()
            videoTrack = vt; audioTrack = at
        } catch (t: Throwable) {
            runCatching { m?.release() }; part.delete()
            openFailures++
            AppLog.w(tag, "could not open segment ($openFailures): ${t.message}")
            if (openFailures >= MAX_OPEN_FAILURES) onFatal("Could not write to storage: ${t.message}")
            return false
        }
        openFailures = 0
        muxer = m; partFile = part; segStartMs = nowMs; segBasePtsUs = basePts
        segW = config.width; segH = config.height
        return true
    }

    private fun closeSegmentLocked(endMs: Long) {
        val m = muxer ?: return
        try { m.stop() } catch (t: Throwable) { AppLog.w(tag, "muxer stop: ${t.message}") }
        try { m.release() } catch (_: Throwable) {}
        muxer = null; videoTrack = -1; audioTrack = -1
        partFile?.let { p ->
            if (p.length() > 0) store.finish(p, segStartMs, endMs, segW, segH) else p.delete()
        }
        partFile = null
        closedSegments++
        store.prune(endMs, prefs.bufferMinutes * 60_000L + segmentLenMs * 3, prefs.maxBufferMb * 1024L * 1024L)
        onSegment()
    }

    /** Stops everything. The in-progress segment is finalized so its last seconds remain usable. */
    fun stop() {
        if (!running.compareAndSet(true, false)) return
        runCatching { displayListener?.let { context.getSystemService(DisplayManager::class.java).unregisterDisplayListener(it) } }
        reconfHandler?.removeCallbacksAndMessages(null)
        runCatching { projection.unregisterCallback(projectionCallback) }
        runCatching { audioRecord?.stop() }
        synchronized(reconfLock) {   // wait for an in-flight reconfigure to finish before tearing down
            listOf(videoThread, audioThread, audioEncodeThread).forEach { runCatching { it?.join(500) } }
            synchronized(lock) { closeSegmentLocked(System.currentTimeMillis()) }
            runCatching { virtualDisplay?.release() }
            runCatching { inputSurface?.release() }
            runCatching { videoCodec?.stop(); videoCodec?.release() }
            runCatching { audioCodec?.stop(); audioCodec?.release() }
            runCatching { audioRecord?.release() }
        }
        runCatching { reconfThread?.quitSafely() }
        runCatching { projection.stop() }
        audioRunning = false
    }

    /** The device was rotated / resized: re-measure the source and rebuild the encoder if the size changed. */
    fun onConfigurationChanged(@Suppress("UNUSED_PARAMETER") metrics: DisplayMetrics) = scheduleAdapt()

    /** Asks the encoder for a keyframe (used so a save can include fresh data quickly). */
    fun requestKeyFrame() {
        runCatching {
            videoCodec?.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) })
        }
    }

    /**
     * Finalises the in-progress segment now (rotate at the next keyframe, which is requested
     * immediately) so a save includes the moment the user pressed save for, instead of ending
     * up to a whole segment before it. Blocks the calling thread: call off the main thread.
     *
     * @return true when a segment was finalised (by this flush or a natural rotation racing it);
     * false when nothing was in progress, recording stopped, or no keyframe arrived in time
     * (e.g. a FLAG_SECURE app producing no frames) — the caller then saves what is completed.
     */
    fun flushCurrentSegment(timeoutMs: Long = 2_500L): Boolean {
        if (!running.get()) return false
        val before = closedSegments
        val inProgress = synchronized(lock) { muxer != null }
        if (!inProgress) return false
        rotateRequested = true
        requestKeyFrame()
        val deadline = System.currentTimeMillis() + timeoutMs
        while (running.get() && closedSegments == before && System.currentTimeMillis() < deadline) {
            Thread.sleep(25)
        }
        val flushed = closedSegments != before
        if (!flushed) {
            rotateRequested = false
            AppLog.w(tag, "flush timed out after ${timeoutMs}ms; saving completed segments only")
        }
        return flushed
    }

    companion object {
        const val SAMPLE_RATE = 44_100
        private const val BYTES_PER_FRAME = 4   // 16-bit stereo
        const val MIN_FREE_BYTES = 300L * 1024 * 1024
        private const val AUDIO_FORMAT_TIMEOUT_MS = 3_000L
        private const val MAX_OPEN_FAILURES = 3
    }
}
