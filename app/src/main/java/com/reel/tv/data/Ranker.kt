package com.reel.tv.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/** What the TV/HDMI chain can display, so we don't autoplay a Dolby Vision-only file on a non-DV screen. */
object DeviceCaps {
    var hdr10 = false; private set
    var dolbyVision = false; private set
    /** The audio output takes TrueHD / DTS-HD as they are (a receiver or soundbar that decodes them). */
    var losslessAudio = false; private set

    fun init(ctx: Context) {
        runCatching {
            val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
            val display = dm.getDisplay(Display.DEFAULT_DISPLAY) ?: return
            @Suppress("DEPRECATION")
            val types: IntArray = if (Build.VERSION.SDK_INT >= 34) {
                display.mode.supportedHdrTypes
            } else {
                display.hdrCapabilities?.supportedHdrTypes ?: IntArray(0)
            }
            hdr10 = types.any { it == Display.HdrCapabilities.HDR_TYPE_HDR10 || it == Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS }
            dolbyVision = types.any { it == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION }
        }
        runCatching {
            val caps = androidx.media3.exoplayer.audio.AudioCapabilities.getCapabilities(ctx)
            losslessAudio = caps.supportsEncoding(androidx.media3.common.C.ENCODING_DOLBY_TRUEHD) ||
                caps.supportsEncoding(androidx.media3.common.C.ENCODING_DTS_HD)
        }
    }
}

/** Orders sources so the first one is the one we'd autoplay. */
object Ranker {
    /** Film/episode length in minutes, for the max-bitrate filter (set before ranking). */
    @Volatile var runtimeMin: Int = 0
    @Volatile var isEpisode: Boolean = false

    /** Episodes over 15 GB are left out: bitrates that high (e.g. a 42 GB episode) are too much for this TV's decoder. */
    private const val EPISODE_MAX_BYTES = 15L * 1024 * 1024 * 1024

    private fun allowedMaxRes(): Int {
        val hidden = Prefs.hiddenQualities
        return when {
            "4K" !in hidden -> 2160
            "1080P" !in hidden -> 1080
            else -> 720
        }
    }

    /** False if the link has a quality you've switched off in Link Filtering. */
    fun visible(s: Source): Boolean {
        val hidden = Prefs.hiddenQualities
        if (isEpisode && s.sizeBytes > EPISODE_MAX_BYTES) return false
        if (hidden.isEmpty() && Prefs.maxBitrate <= 0) return true
        if ("4K" in hidden && s.resolution >= 2160) return false
        if ("1080P" in hidden && s.resolution in 1080..1440) return false
        for (q in listOf("REMUX", "DV", "DV-P5", "DV-P7", "HDR", "UPSCALE", "AV1", "HEVC", "ATMOS", "TRUEHD", "DTS-HD", "DTS")) {
            if (q in hidden && (q in s.tags || (q == "HDR" && "HDR10+" in s.tags))) return false
        }
        val mbps = bitrate(s)
        if (Prefs.maxBitrate > 0 && mbps != null && mbps > Prefs.maxBitrate) return false
        return true
    }

    private fun bitrate(s: Source): Double? =
        if (runtimeMin > 0 && s.sizeBytes > 0) s.sizeBytes * 8.0 / (runtimeMin * 60.0) / 1_000_000.0 else null

    fun score(s: Source): Int {
        var score = 0
        val tags = s.tags
        val maxRes = allowedMaxRes()

        if ("CAM" in tags) score -= 5000
        if (s.resolution > maxRes) score -= 3000
        score += (minOf(s.resolution, maxRes) / 10) * 3 // 2160 -> 648, 1080 -> 324

        when (s.cached) {
            true -> score += 400
            false -> score -= 1500 // would have to download first
            null -> {}
        }

        // ---- Picture: Dolby Vision / HDR preferences (only what this TV can show)
        val dvOnly = "DV" in tags && "HDR" !in tags && "HDR10+" !in tags
        if (dvOnly && !DeviceCaps.dolbyVision) score -= 800
        if (Prefs.preferDV && "DV" in tags && DeviceCaps.dolbyVision) score += 60
        if (Prefs.preferHDR && ("HDR" in tags || "HDR10+" in tags)) score += if (DeviceCaps.hdr10) 40 else -20

        // ---- Sound
        val lossless = "TRUEHD" in tags || "DTS-HD" in tags
        if (DeviceCaps.losslessAudio) {
            if (Prefs.preferAtmos && "ATMOS" in tags) score += 60
            if (lossless) score += 25
        } else {
            // TV speakers / no lossless passthrough: TrueHD and DTS-HD get converted (TrueHD Atmos loses Atmos), so
            // Dolby Digital Plus, Atmos above all, is the better pick; lossless tracks get no bonus.
            if (Prefs.preferAtmos && "ATMOS" in tags && !lossless) score += 60
            if ("DD+" in tags || "DDP" in tags) score += 20
            // DTS comes out quiet on TV speakers: between otherwise equal links, the Dolby one.
            if (("DTS-HD" in tags || "DTS" in tags) && listOf("DD+", "DDP", "DD", "ATMOS", "TRUEHD").none { it in tags }) score -= 25
        }
        if ("STEREO" in tags && listOf("ATMOS", "TRUEHD", "DTS-HD", "DD+", "DD", "5.1", "7.1").none { it in tags }) score -= 40

        // ---- 3D: only when asked for
        if ("3D" in tags) score += if (Prefs.prefer3D) 150 else -600

        // ---- Language
        val lang = Prefs.linkLanguage
        if (lang != "any") {
            val langs = tags.filter { it.startsWith("L:") }.map { it.removePrefix("L:") }
            when {
                lang in langs || "multi" in langs -> score += 80
                langs.isNotEmpty() -> score -= 400 // another language only
            }
        }

        // Bitrate is what quality comes down to, so higher wins among links that meet your preferences.
        // Use Max bitrate in Link Filtering to cap it if a link is too heavy to start quickly.
        val mbps = bitrate(s)
        if (mbps != null && mbps < 4 && s.resolution >= 2160) score -= 60 // suspiciously starved 4K

        val capGb = Prefs.maxSizeGb
        if (capGb > 0 && s.sizeBytes > capGb * 1_000_000_000L) score -= 2000
        if (s.sizeBytes in 1L..300_000_000L) score -= 200 // suspiciously small
        if (s.url == null) score -= 50 // needs a resolve step
        return score
    }

    /** A link at the best resolution you allow, with the picture/sound you prefer: good enough to stop searching. */
    fun ideal(s: Source): Boolean {
        if (!visible(s) || "CAM" in s.tags) return false
        if (s.resolution < allowedMaxRes()) return false
        val hdrOk = !(Prefs.preferDV || Prefs.preferHDR) || "DV" in s.tags || "HDR" in s.tags || "HDR10+" in s.tags
        return hdrOk
    }

    /** Your filters applied (if they'd remove everything, all links are kept so something can still play), best first. */
    fun rank(list: List<Source>): List<Source> {
        // Never anything outside your preferences (and never a cinema recording): if nothing fits, nothing is offered.
        val shown = list.filter { visible(it) && "CAM" !in it.tags }
        // Scored once each (sorting used to work every score out again and again).
        return shown.map { it to score(it) }
            .sortedWith(compareByDescending<Pair<Source, Int>> { it.second }.thenByDescending { it.first.sizeBytes }).map { it.first }
    }

}
