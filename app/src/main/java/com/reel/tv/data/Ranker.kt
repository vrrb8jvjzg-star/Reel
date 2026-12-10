package com.reel.tv.data

import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.Display

/** What the TV/HDMI chain can display, so we don't autoplay a Dolby Vision-only file on a non-DV screen. */
object DeviceCaps {
    var hdr10 = false; private set
    var dolbyVision = false; private set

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
    }
}

/** Orders sources so the first one is the one we'd autoplay. */
object Ranker {
    fun score(s: Source): Int {
        var score = 0
        val tags = s.tags
        val maxRes = Prefs.maxResolution

        if ("CAM" in tags) score -= 5000
        if (s.resolution > maxRes) score -= 3000
        score += (minOf(s.resolution, maxRes) / 10) * 3 // 2160 -> 648, 1080 -> 324

        when (s.cached) {
            true -> score += 400
            false -> score -= 1500 // would have to download first
            null -> {}
        }

        // ---- HDR preference
        val dvOnly = "DV" in tags && "HDR" !in tags && "HDR10+" !in tags
        val hdr = "DV" in tags || "HDR" in tags || "HDR10+" in tags
        when (Prefs.hdrPref) {
            "SDR_ONLY" -> if (hdr) score -= 2500
            "PREFER_HDR10" -> {
                if ("HDR10+" in tags || "HDR" in tags) score += if (DeviceCaps.hdr10) 50 else -20
                if (dvOnly) score -= 800
            }
            "ANY" -> if (dvOnly && !DeviceCaps.dolbyVision) score -= 800
            else -> { // PREFER_DV
                if ("DV" in tags) score += if (DeviceCaps.dolbyVision) 50 else if (dvOnly) -800 else 0
                if ("HDR10+" in tags || "HDR" in tags) score += if (DeviceCaps.hdr10) 30 else -20
            }
        }

        // ---- Audio preference
        val lossless = "ATMOS" in tags || "TRUEHD" in tags || "DTS-HD" in tags
        val surround = lossless || "DD+" in tags || "DD" in tags || "5.1" in tags || "7.1" in tags
        when (Prefs.audioPref) {
            "BEST" -> { if (lossless) score += 45; if ("ATMOS" in tags) score += 15; if ("STEREO" in tags && !surround) score -= 40 }
            "SURROUND" -> { if (surround) score += 35; if ("STEREO" in tags && !surround) score -= 60 }
            "STEREO" -> { if (lossless) score -= 30 } // e.g. TV speakers: smaller files, no passthrough needed
        }

        if (Prefs.preferRemux) {
            if ("REMUX" in tags) score += 60
            if ("BLURAY" in tags) score += 25
        } else {
            if ("REMUX" in tags) score -= 60
            if ("WEB" in tags) score += 30
        }

        val capGb = Prefs.maxSizeGb
        if (capGb > 0 && s.sizeBytes > capGb * 1_000_000_000L) score -= 2000
        if (s.sizeBytes in 1L..300_000_000L) score -= 200 // suspiciously small
        if (s.url == null) score -= 50 // needs a resolve step
        return score
    }

    /**
     * A link that already meets your top preferences: your maximum resolution (up to 4K), the HDR/Dolby Vision
     * type you prefer, and lossless audio if you chose "best audio". Used to stop searching early only when the
     * link you'd actually want is already in.
     */
    fun ideal(s: Source): Boolean {
        val tags = s.tags
        if ("CAM" in tags) return false
        val want = minOf(Prefs.maxResolution, 2160)
        if (s.resolution < want) return false
        val capGb = Prefs.maxSizeGb
        if (capGb > 0 && s.sizeBytes > capGb * 1_000_000_000L) return false
        val hdrOk = when (Prefs.hdrPref) {
            "SDR_ONLY" -> !("DV" in tags || "HDR" in tags || "HDR10+" in tags)
            "PREFER_HDR10" -> "HDR" in tags || "HDR10+" in tags
            "ANY" -> true
            else -> if (DeviceCaps.dolbyVision) "DV" in tags else ("HDR" in tags || "HDR10+" in tags || "DV" in tags)
        }
        val audioOk = when (Prefs.audioPref) {
            "BEST" -> "ATMOS" in tags || "TRUEHD" in tags || "DTS-HD" in tags
            "SURROUND" -> listOf("ATMOS", "TRUEHD", "DTS-HD", "DD+", "DD", "5.1", "7.1").any { it in tags }
            else -> true
        }
        return hdrOk && audioOk
    }

    fun rank(list: List<Source>): List<Source> =
        list.sortedWith(compareByDescending<Source> { score(it) }.thenByDescending { it.sizeBytes })
}
