package com.th4rv4.zukidock.aa

import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import com.th4rv4.zukidock.Log
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Hardware H.264 decoding straight onto the screen. Frames are shown as soon as they are
 * decoded; Android Auto's own pacing is all the timing we need.
 */
class VideoDecoder(surface: Surface, width: Int, height: Int) : Session.VideoSink {

    private val thread = HandlerThread("aa-video").apply { start() }
    private val freeInputs = LinkedBlockingQueue<Int>()
    private val codec: MediaCodec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
    @Volatile private var released = false
    private var frames = 0L
    private var dropped = 0L

    init {
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_PRIORITY, 0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
        }
        codec.setCallback(object : MediaCodec.Callback() {
            override fun onInputBufferAvailable(c: MediaCodec, index: Int) {
                freeInputs.offer(index)
            }

            override fun onOutputBufferAvailable(c: MediaCodec, index: Int, info: MediaCodec.BufferInfo) {
                if (released) return
                try { c.releaseOutputBuffer(index, true) } catch (_: IllegalStateException) {}
            }

            override fun onError(c: MediaCodec, e: MediaCodec.CodecException) {
                Log.e("Video: decoder error", e)
            }

            override fun onOutputFormatChanged(c: MediaCodec, format: MediaFormat) {
                Log.i("Video: decoding ${format.getInteger(MediaFormat.KEY_WIDTH)}x${format.getInteger(MediaFormat.KEY_HEIGHT)}")
            }
        }, Handler(thread.looper))
        codec.configure(format, surface, null, 0)
        codec.start()
        Log.i("Video: decoder ${codec.name} started")
    }

    override fun onCodecConfig(data: ByteArray, offset: Int, length: Int) {
        Log.i("Video: codec config, $length bytes")
        queue(data, offset, length, 0, MediaCodec.BUFFER_FLAG_CODEC_CONFIG)
    }

    override fun onFrame(data: ByteArray, offset: Int, length: Int, timestampUs: Long) {
        if (queue(data, offset, length, timestampUs, 0)) {
            if (++frames == 1L) Log.i("Video: first frame")
        } else if (++dropped % 30 == 1L) {
            Log.w("Video: decoder busy, dropped $dropped frames so far")
        }
    }

    private fun queue(data: ByteArray, offset: Int, length: Int, ptsUs: Long, flags: Int): Boolean {
        if (released) return false
        val index = freeInputs.poll(INPUT_WAIT_MS, TimeUnit.MILLISECONDS) ?: return false
        return try {
            val buf = codec.getInputBuffer(index) ?: return false
            if (length > buf.capacity()) {
                Log.w("Video: frame of $length bytes is bigger than the decoder's ${buf.capacity()}")
                codec.queueInputBuffer(index, 0, 0, ptsUs, 0)
                return false
            }
            buf.clear()
            buf.put(data, offset, length)
            codec.queueInputBuffer(index, 0, length, ptsUs, flags)
            true
        } catch (e: IllegalStateException) {
            false
        }
    }

    fun release() {
        if (released) return
        released = true
        try { codec.stop() } catch (_: Exception) {}
        try { codec.release() } catch (_: Exception) {}
        thread.quitSafely()
        Log.i("Video: decoder released after $frames frames ($dropped dropped)")
    }

    companion object {
        private const val INPUT_WAIT_MS = 40L
    }
}
