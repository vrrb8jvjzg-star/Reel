package com.reel.tv.player

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.ffmpeg.FfmpegLibrary
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.ForwardingAudioSink
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.max

/**
 * DTS is mixed for home cinemas, far quieter than Dolby comes out of the TV's own speakers (Dolby tells the TV how loud
 * speech is; DTS doesn't). This brings it up by about 8 dB, easing off for a moment when something loud comes along so
 * nothing distorts, and never makes anything quieter than it was.
 */
class BoostMath(private val rate: Int, private val channels: Int) {
    private var env = 0f
    private var gain = 1f
    private val fall = Math.exp(-1.0 / (0.25 * rate)).toFloat()

    /** One moment of sound, all channels, scaled in place (-1..1). */
    fun frame(s: FloatArray, want: Float) {
        // What it comes to once the TV folds it down to two speakers: front, centre and surrounds together.
        val front = if (channels > 1) max(abs(s[0]), abs(s[1])) else abs(s[0])
        val centre = if (channels > 2) abs(s[2]) else 0f
        var round = 0f
        for (i in 4 until channels) round = max(round, abs(s[i]))
        val level = if (channels > 2) front + 0.7f * centre + 0.7f * round else front
        env = max(level, env * fall)
        gain += (want - gain) * RAMP // comes in gently rather than with a jump
        val g = if (env * gain > CEILING) max(1f, CEILING / env) else gain
        for (i in 0 until channels) s[i] = (s[i] * g).coerceIn(-1f, 1f)
    }

    companion object { const val LOUDER = 2.5f; private const val CEILING = 0.95f; private const val RAMP = 0.001f }
}

@OptIn(UnstableApi::class)
class QuietBoost : BaseAudioProcessor() {
    @Volatile var on = false
    private var math: BoostMath? = null
    private var one = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat =
        if (inputAudioFormat.encoding == C.ENCODING_PCM_16BIT) inputAudioFormat else AudioProcessor.AudioFormat.NOT_SET

    override fun onFlush() {
        val f = inputAudioFormat
        if (f.sampleRate > 0 && f.channelCount > 0) { math = BoostMath(f.sampleRate, f.channelCount); one = FloatArray(f.channelCount) }
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val n = inputBuffer.remaining()
        if (n == 0) return
        val out = replaceOutputBuffer(n)
        val m = math
        if (!on || m == null) { out.put(inputBuffer); out.flip(); return }
        val c = one.size
        var at = inputBuffer.position()
        val end = inputBuffer.limit()
        while (at + c * 2 <= end) {
            for (i in 0 until c) one[i] = inputBuffer.getShort(at + i * 2) / 32768f
            m.frame(one, BoostMath.LOUDER)
            for (i in 0 until c) out.putShort((one[i] * 32767f).toInt().toShort())
            at += c * 2
        }
        inputBuffer.position(end)
        out.flip()
    }

    companion object {
        fun isDts(mime: String?) = mime == MimeTypes.AUDIO_DTS || mime == MimeTypes.AUDIO_DTS_HD || mime == MimeTypes.AUDIO_DTS_X || mime == MimeTypes.AUDIO_DTS_EXPRESS
    }
}

/** DTS handed to the TV as it is can't be made louder: it's decoded here instead (only when there's no soundbar or receiver that takes it). */
@OptIn(UnstableApi::class)
class DecodeDtsHere(sink: AudioSink) : ForwardingAudioSink(sink) {
    private fun ours(f: Format) = QuietBoost.isDts(f.sampleMimeType) && runCatching { FfmpegLibrary.supportsFormat(f.sampleMimeType!!) }.getOrDefault(false)
    override fun supportsFormat(format: Format): Boolean = !ours(format) && super.supportsFormat(format)
    override fun getFormatSupport(format: Format): Int = if (ours(format)) AudioSink.SINK_FORMAT_UNSUPPORTED else super.getFormatSupport(format)
}
