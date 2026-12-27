package com.reel.tv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.SniffFailure
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.SubtitleParser

/**
 * Keeps hold of the index inside the file being played (which moment is at which place in the file). The player uses
 * it for its own jumps but doesn't share it; knowing it means the video after an intro can be fetched before you skip.
 */
@OptIn(UnstableApi::class)
internal object SeekIndex {
    @Volatile private var url: String? = null
    @Volatile private var map: SeekMap? = null

    /** Where to land for [ms]: a full picture just by it if there is one (that starts at once), else null. */
    fun landing(forUrl: String, ms: Long): SeekPoint? {
        val p = points(forUrl, ms) ?: return null
        return listOf(p.second, p.first).filter { it.timeUs / 1000 in (ms - 3_000)..(ms + 1_000) }
            .minByOrNull { kotlin.math.abs(it.timeUs / 1000 - ms) }
    }

    /** The place in the file the player will read from to start at [ms]. */
    fun position(forUrl: String, ms: Long): Long? = (landing(forUrl, ms) ?: points(forUrl, ms)?.first)?.position?.takeIf { it > 0 }

    private fun points(forUrl: String, ms: Long): SeekMap.SeekPoints? {
        if (forUrl != url) return null
        return runCatching { map?.takeIf { it.isSeekable }?.getSeekPoints(ms * 1000) }.getOrNull()
    }

    class Factory(private val real: ExtractorsFactory = DefaultExtractorsFactory()) : ExtractorsFactory {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled: Boolean): ExtractorsFactory {
            real.experimentalSetTextTrackTranscodingEnabled(textTrackTranscodingEnabled); return this
        }
        override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): ExtractorsFactory {
            real.setSubtitleParserFactory(subtitleParserFactory); return this
        }
        override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies: Int): ExtractorsFactory {
            real.experimentalSetCodecsToParseWithinGopSampleDependencies(codecsToParseWithinGopSampleDependencies); return this
        }
        override fun createExtractors(): Array<Extractor> = real.createExtractors()
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            real.createExtractors(uri, responseHeaders).map { Tap(it, uri.toString()) as Extractor }.toTypedArray()
    }

    /** Passes everything straight through, noting the index as it goes by. */
    private class Tap(private val real: Extractor, private val from: String) : Extractor {
        override fun sniff(input: ExtractorInput): Boolean = real.sniff(input)
        override fun getSniffFailureDetails(): List<SniffFailure> = real.sniffFailureDetails
        override fun init(output: ExtractorOutput) = real.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output.track(id, type)
            override fun endTracks() = output.endTracks()
            override fun seekMap(seekMap: SeekMap) {
                map = null; url = from; map = seekMap
                output.seekMap(seekMap)
            }
        })
        override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = real.read(input, seekPosition)
        override fun seek(position: Long, timeUs: Long) = real.seek(position, timeUs)
        override fun release() = real.release()
        override fun getUnderlyingImplementation(): Extractor = real.underlyingImplementation
    }
}
