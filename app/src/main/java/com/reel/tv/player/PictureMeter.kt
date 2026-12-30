package com.reel.tv.player

import android.content.Context
import android.os.Handler
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.util.concurrent.atomic.AtomicLong

/**
 * How much there is in the picture, going by how much data it takes to describe it. The TV won't let the app look at the
 * picture itself, but a black screen needs next to nothing (a few kbit/s) and any real picture hundreds of times that.
 * Providers pad black out to a normal size with filler (long runs of FF), which is left out of the count.
 */
@OptIn(UnstableApi::class)
class PictureMeter {
    /** Bytes of real picture so far. */
    val bytes = AtomicLong()

    fun factory(context: Context) = object : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
            eventHandler: Handler, eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
        ) {
            super.buildVideoRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, eventHandler, eventListener, allowedVideoJoiningTimeMs, out)
            val i = out.indexOfFirst { it is MediaCodecVideoRenderer }
            if (i >= 0) out[i] = object : MediaCodecVideoRenderer(
                Builder(context).setCodecAdapterFactory(codecAdapterFactory).setMediaCodecSelector(mediaCodecSelector)
                    .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs).setEnableDecoderFallback(enableDecoderFallback)
                    .setEventHandler(eventHandler).setEventListener(eventListener).setMaxDroppedFramesToNotify(50)
            ) {
                override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
                    buffer.data?.let { bytes.addAndGet(real(it)) }
                    super.onQueueInputBuffer(buffer)
                }
            }
        }
    }

    companion object {
        /** Its size without the filler, judged from one byte in every 32. */
        fun real(b: java.nio.ByteBuffer): Long {
            val n = b.limit() - b.position()
            if (n < 2_000) return n.toLong()
            var ff = 0; var seen = 0
            var i = b.position()
            while (i < b.limit()) { if (b.get(i) == 0xFF.toByte()) ff++; seen++; i += 32 }
            return n.toLong() * (seen - ff) / seen
        }
    }
}
