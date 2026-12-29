package com.reel.tv.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow

/** All user settings. Keys stay on the device; nothing is sent anywhere except the services they belong to. */
enum class DebridProvider(val label: String, val tag: String) {
    PREMIUMIZE("Premiumize", "PM"), REALDEBRID("Real-Debrid", "RD"), TORBOX("TorBox", "TB")
}

object Prefs {
    private lateinit var sp: SharedPreferences

    /** Bumped on every change so Compose screens can re-read settings. */
    val version = MutableStateFlow(0)

    fun init(ctx: Context) {
        sp = ctx.getSharedPreferences("reel_settings", Context.MODE_PRIVATE)
    }

    /** Quiet storage for looked-up values (no settings refresh). */
    fun lookup(key: String): String? = sp.getString("lookup:$key", null)
    fun storeLookup(key: String, v: String) { sp.edit().putString("lookup:$key", v).apply() }

    private fun str(key: String, def: String = "") = sp.getString(key, def) ?: def
    private fun putStr(key: String, v: String) { sp.edit().putString(key, v).apply(); version.value++ }
    private fun bool(key: String, def: Boolean) = sp.getBoolean(key, def)
    private fun putBool(key: String, v: Boolean) { sp.edit().putBoolean(key, v).apply(); version.value++ }
    private fun int(key: String, def: Int) = sp.getInt(key, def)
    private fun putInt(key: String, v: Int) { sp.edit().putInt(key, v).apply(); version.value++ }

    var premiumizeKey: String
        get() = str("pm_key").trim()
        set(v) = putStr("pm_key", v.trim())

    /** Which debrid service resolves links: PREMIUMIZE, REALDEBRID or TORBOX. */
    var debridProvider: DebridProvider
        get() = runCatching { DebridProvider.valueOf(str("debrid", DebridProvider.PREMIUMIZE.name)) }.getOrDefault(DebridProvider.PREMIUMIZE)
        set(v) = putStr("debrid", v.name)

    var realDebridKey: String
        get() = str("rd_key").trim()
        set(v) = putStr("rd_key", v.trim())

    var torboxKey: String
        get() = str("tb_key").trim()
        set(v) = putStr("tb_key", v.trim())

    val debridKey: String
        get() = when (debridProvider) {
            DebridProvider.PREMIUMIZE -> premiumizeKey
            DebridProvider.REALDEBRID -> realDebridKey
            DebridProvider.TORBOX -> torboxKey
        }

    // ---- Trakt (your own API app from trakt.tv/oauth/applications) ----
    var traktClientId: String
        get() = str("trakt_id").trim()
        set(v) = putStr("trakt_id", v.trim())

    var traktClientSecret: String
        get() = str("trakt_secret").trim()
        set(v) = putStr("trakt_secret", v.trim())

    // The Trakt sign-in belongs to whoever's watching (see Profiles); the Trakt app above is shared.
    var traktAccess: String
        get() = str(Profiles.key("trakt_access"))
        set(v) = putStr(Profiles.key("trakt_access"), v)

    var traktRefresh: String
        get() = str(Profiles.key("trakt_refresh"))
        set(v) = putStr(Profiles.key("trakt_refresh"), v)

    var traktExpiresAt: Long
        get() = sp.getLong(Profiles.key("trakt_expires"), 0L)
        set(v) { sp.edit().putLong(Profiles.key("trakt_expires"), v).apply(); version.value++ }

    var traktUser: String
        get() = str(Profiles.key("trakt_user"))
        set(v) = putStr(Profiles.key("trakt_user"), v)

    fun traktUserFor(id: String) = str(Profiles.key("trakt_user", id))
    fun traktAccessFor(id: String) = str(Profiles.key("trakt_access", id))
    fun forgetTrakt(id: String) {
        sp.edit().apply { listOf("trakt_access", "trakt_refresh", "trakt_expires", "trakt_user").forEach { remove(Profiles.key(it, id)) } }.apply()
    }

    val traktLinked: Boolean get() = traktAccess.isNotBlank() && traktClientId.isNotBlank()

    // ---- Look ----
    var colourScheme: String
        get() = str("scheme", "Cinema")
        set(v) = putStr("scheme", v)

    /** TMDB v3 API key or v4 read access token (both work). */
    var tmdbKey: String
        get() = str("tmdb_key").trim()
        set(v) = putStr("tmdb_key", v.trim())

    /** One Stremio-compatible addon URL per line (the same URL you'd paste into DebridStream/Stremio). */
    var addons: String
        get() = str("addons")
        set(v) = putStr("addons", v)

    /** Built-in link finders you've switched off (see Scrapers). */
    var disabledScrapers: Set<String>
        get() = str("scrapers_off").split(',').filter { it.isNotBlank() }.toSet()
        set(v) = putStr("scrapers_off", v.joinToString(","))

    val addonList: List<String>
        get() = addons.lines().map { normaliseAddon(it) }.filter { it.isNotBlank() }.distinct()

    var autoplay: Boolean
        get() = bool("autoplay", true)
        set(v) = putBool("autoplay", v)

    var autoplayNext: Boolean
        get() = bool("autoplay_next", true)
        set(v) = putBool("autoplay_next", v)

    /** Read by the screen as live state, so switching the meter off removes it straight away. */
    val perfOverlayState by lazy { androidx.compose.runtime.mutableStateOf(bool("perf_overlay", false)) }
    var perfOverlay: Boolean
        get() = bool("perf_overlay", false)
        set(v) { putBool("perf_overlay", v); perfOverlayState.value = v }

    var trailerAutoplay: Boolean
        get() = bool("trailer_autoplay", true)
        set(v) = putBool("trailer_autoplay", v)

    var trailerSound: Boolean
        get() = bool("trailer_sound", false)
        set(v) = putBool("trailer_sound", v)

    /** 2160, 1080 or 720 */
    var maxResolution: Int
        get() = int("max_res", 2160)
        set(v) = putInt("max_res", v)

    /** 0 = no limit */
    var maxSizeGb: Int
        get() = int("max_size_gb", 0)
        set(v) = putInt("max_size_gb", v)

    /** ANY, PREFER_DV, PREFER_HDR10, SDR_ONLY */
    /** The view-based Home (smoother on this TV). Off = the previous Compose Home. */
    var nativeHome: Boolean
        get() = bool("native_home", true)
        set(v) = putBool("native_home", v)

    // ---- OpenSubtitles.com (foreign-parts-only subtitles)
    var osApiKey: String
        get() = str("os_key", "")
        set(v) = putStr("os_key", v)
    var osUser: String
        get() = str("os_user", "")
        set(v) = putStr("os_user", v)
    var osPass: String
        get() = str("os_pass", "")
        set(v) = putStr("os_pass", v)

    // ---- Link filtering (DebridStream-style)
    /** Qualities you've switched off: REMUX, DV, DV-P5, DV-P7, HDR, UPSCALE, AV1, HEVC, 1080P, 4K, ATMOS, TRUEHD, DTS-HD, DTS. */
    var hiddenQualities: Set<String>
        get() = str("hide_q", "").split(',').filter { it.isNotBlank() }.toSet()
        set(v) = putStr("hide_q", v.joinToString(","))
    var preferAtmos: Boolean
        get() = bool("pref_atmos", true)
        set(v) = putBool("pref_atmos", v)
    var preferDV: Boolean
        get() = bool("pref_dv", true)
        set(v) = putBool("pref_dv", v)
    var preferHDR: Boolean
        get() = bool("pref_hdr", true)
        set(v) = putBool("pref_hdr", v)
    var prefer3D: Boolean
        get() = bool("pref_3d", false)
        set(v) = putBool("pref_3d", v)
    /** "en", "any", etc. */
    var linkLanguage: String
        get() = str("link_lang", "en")
        set(v) = putStr("link_lang", v)
    /** Mbit/s, 0 = no limit. */
    var maxBitrate: Int
        // 70 Mbit/s by default (Dec 2026): higher-bitrate files overwhelmed this TV's Dolby Vision decoder.
        get() = (if (str("max_bitrate_v2", "") == "") "70" else str("max_bitrate", "70")).toIntOrNull() ?: 70
        set(v) { putStr("max_bitrate", v.toString()); putStr("max_bitrate_v2", "1") }

    var hdrPref: String
        get() = str("hdr_pref", "PREFER_DV")
        set(v) = putStr("hdr_pref", v)

    /** BEST (Atmos/TrueHD/DTS-HD first), SURROUND (5.1 DD/DD+ is fine), ANY */
    var audioPref: String
        get() = str("audio_pref", "BEST")
        set(v) = putStr("audio_pref", v)

    // ---- Player options (the ⚙ panel while watching) ----
    var showTimeLeft: Boolean
        get() = bool("p_time_left", true)
        set(v) = putBool("p_time_left", v)

    var hideProvider: Boolean
        get() = bool("p_hide_provider", false)
        set(v) = putBool("p_hide_provider", v)

    var showBitrate: Boolean
        get() = bool("p_bitrate", false)
        set(v) = putBool("p_bitrate", v)

    var rewindAfterPause: Boolean
        get() = bool("p_rewind", false)
        set(v) = putBool("p_rewind", v)

    /** Decode audio with FFmpeg first instead of passing it through to the TV / soundbar. */
    var forceSoftwareAudio: Boolean
        get() = bool("p_soft_audio", false)
        set(v) = putBool("p_soft_audio", v)

    /** DTS brought up to about the loudness of Dolby on the TV's own speakers. */
    var boostDts: Boolean
        get() = bool("p_boost_dts", true)
        set(v) = putBool("p_boost_dts", v)

    var downmixStereo: Boolean
        get() = bool("p_downmix", false)
        set(v) = putBool("p_downmix", v)

    /** 0 = small, 1 = medium, 2 = large, 3 = extra large */
    /** Subtitles in the black bar where it's deep enough, rather than on the picture. */
    var subtitlesInBar: Boolean
        get() = bool("sub_in_bar", false)
        set(v) = putBool("sub_in_bar", v)
    var subtitleSize: Int
        get() = int("sub_size", 1)
        set(v) = putInt("sub_size", v)

    var subtitleBackground: Boolean
        get() = bool("sub_bg", false)
        set(v) = putBool("sub_bg", v)

    /** Skip intros/recaps automatically instead of showing the button. */
    var autoSkipIntro: Boolean
        get() = bool("auto_skip", false)
        set(v) = putBool("auto_skip", v)

    /** true = prefer REMUX/BluRay, false = prefer smaller WEB files */
    var preferRemux: Boolean
        get() = bool("prefer_remux", true)
        set(v) = putBool("prefer_remux", v)

    /** ISO 639-1, e.g. "en" */
    var subLang: String
        get() = str("sub_lang", "en")
        set(v) = putStr("sub_lang", v.trim().lowercase())

    var subsAuto: Boolean
        get() = bool("subs_auto", false)
        set(v) = putBool("subs_auto", v)

    var matchFrameRate: Boolean
        // Off by default: on a TV with Fire TV built in, switching the screen's refresh rate as a film starts can
        // knock it out of Dolby Vision/HDR mode (a washed-out picture). DebridStream warns the same.
        get() = bool("match_fps_v2", false)
        set(v) = putBool("match_fps_v2", v)

    /**
     * Like DebridStream: Dolby Vision profile 7 (Blu-ray remuxes, whose extra layer this TV can't decode) plays as
     * its HDR10 picture through the normal decoder. Profiles 5 and 8 always use the Dolby Vision decoder.
     */
    var dvAsHdr10: Boolean
        get() = bool("dv_p7_hdr10", true)
        set(v) = putBool("dv_p7_hdr10", v)

    // ---- Live TV ----
    /** Open on the Live TV screen instead of Home. */
    var startOnLive: Boolean
        get() = bool("start_live", false)
        set(v) = putBool("start_live", v)

    /** Minutes added to every channel's guide times, for a provider whose listings are out (yours: an hour). */
    var liveGuideShift: Int
        get() = int("live_guide_shift", 0)
        set(v) = putInt("live_guide_shift", v)

    /** Xtream stream format: false = MPEG-TS (default, like UHF), true = HLS. */
    var liveHls: Boolean
        get() = bool("live_hls", false)
        set(v) = putBool("live_hls", v)


    /** Play the focused channel in the preview window. */
    var livePreview: Boolean
        get() = bool("live_preview", true)
        set(v) = putBool("live_preview", v)

    val isConfigured: Boolean
        get() = tmdbKey.isNotBlank() && hasLinkSources

    /** Built-in finders switched on, or your own addons. */
    val hasLinkSources: Boolean
        get() = addonList.isNotEmpty() || disabledScrapers.size < Scrapers.builtIn.size

    val hasCatalogue: Boolean
        get() = tmdbKey.isNotBlank()

    fun normaliseAddon(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        if (s.startsWith("stremio://")) s = "https://" + s.removePrefix("stremio://")
        s = s.removeSuffix("/manifest.json").removeSuffix("/")
        return s
    }
}
