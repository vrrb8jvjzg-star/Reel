package com.reel.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.AgeRestrictedContentException
import org.schabi.newpipe.extractor.exceptions.ContentNotAvailableException
import org.schabi.newpipe.extractor.exceptions.GeographicRestrictionException
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.exceptions.SignInConfirmNotBotException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Fire TV has no Google services, so YouTube trailers are resolved to direct stream URLs
 * (the same way NewPipe/SmartTube work) and played in our own player.
 */
object Trailers {
    /** [full]: sharper than 1080p, for the full-screen trailer only, when there is one this TV's video chip can play. [fullSdr]: the same without HDR, if [full] is HDR. */
    data class Streams(val video: String, val audio: String?, val light: String? = null, val full: String? = null, val fullSdr: String? = null, val key: String = "", val until: Long = 0L) {
        /** Home's tiles and hero: a lighter (≤720p, ≤30fps) picture, far less work for the TV than 1080p. */
        fun forHome() = if (light != null) copy(video = light) else this
    }

    private val cache = ConcurrentHashMap<String, Streams>()
    @Volatile private var initialised = false

    private object OkDownloader : Downloader() {
        private const val BROWSER_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0"

        override fun execute(request: Request): Response {
            val method = request.httpMethod()
            val data = request.dataToSend()
            val body = data?.toRequestBody() ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody() else null
            val b = okhttp3.Request.Builder().url(request.url()).method(method, body).header("User-Agent", BROWSER_UA)
            request.headers().forEach { (k, values) ->
                b.removeHeader(k)
                values.forEach { v -> b.addHeader(k, v) }
            }
            Http.client.newCall(b.build()).execute().use { r ->
                if (r.code == 429) throw ReCaptchaException("reCaptcha challenge requested", request.url())
                return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
            }
        }
    }

    private fun ensureInit() {
        if (initialised) return
        synchronized(this) {
            if (!initialised) { NewPipe.init(OkDownloader); initialised = true }
        }
    }

    /** Starts the YouTube extractor in the background at launch, so the first hero trailer isn't waiting on it. */
    fun warmUp() { Thread { runCatching { ensureInit() } }.start() }

    /** Best progressive video-only stream ≤1080p (plus audio), or a muxed fallback. */
    /** Other trailers for the same title, tried in order if one won't load. */
    private val alternates = ConcurrentHashMap<String, List<String>>()
    fun registerAlternates(keys: List<String>) { keys.forEach { k -> alternates[k] = keys.filter { it != k } } }
    fun invalidate(youtubeKey: String) { cache.remove(youtubeKey) }

    /** Why the last lookup came to nothing, in plain words. */
    @Volatile var whyNot: String? = null
        private set

    private enum class Miss { GONE, REFUSED, OTHER }
    private class Found(val streams: Streams?, val miss: Miss = Miss.OTHER, val why: String? = null)

    /** Lookups going on now, so pressing Trailer joins the one that began when its button was highlighted. */
    private val inFlight = ConcurrentHashMap<String, kotlinx.coroutines.Deferred<Found>>()
    private val scope = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)

    private fun cached(key: String): Streams? = cache[key]?.let { s ->
        if (System.currentTimeMillis() < s.until) s else { cache.remove(key); null }
    }

    /** Looks the trailer up ahead of time (its button is highlighted). */
    fun getReady(youtubeKey: String) { if (cached(youtubeKey) == null) lookUp(youtubeKey) }

    private fun lookUp(key: String): kotlinx.coroutines.Deferred<Found> = synchronized(inFlight) {
        inFlight[key]?.takeIf { it.isActive } ?: scope.async { resolveOne(key) }.also { inFlight[key] = it }
    }

    /**
     * Always finds a trailer when the title has one: the chosen one (tried twice, since YouTube sometimes fails a
     * request), then the title's other trailers. [avoid]: ones already found not to play.
     */
    suspend fun resolve(youtubeKey: String, avoid: Set<String> = emptySet()): Streams? {
        cached(youtubeKey)?.takeIf { it.key !in avoid }?.let { return it }
        var why: String? = null
        var refused = 0
        for (key in (listOf(youtubeKey) + alternates[youtubeKey].orEmpty().take(3)).filter { it !in avoid }) {
            for (attempt in 0..1) {
                val f = cached(key)?.let { Found(it) } ?: lookUp(key).await()
                f.streams?.let { if (key != youtubeKey) cache[youtubeKey] = it; return it }
                if (why == null) why = f.why
                // Asking over and over only makes YouTube dig its heels in.
                if (f.miss == Miss.REFUSED && ++refused >= 3) { whyNot = why; return null }
                if (f.miss == Miss.GONE) break
                if (attempt == 0) kotlinx.coroutines.delay(400)
            }
        }
        whyNot = why
        return null
    }

    private fun explain(e: Throwable): Found = when (e) {
        is SignInConfirmNotBotException, is ReCaptchaException -> Found(null, Miss.REFUSED, "YouTube Is Turning Requests Away")
        is AgeRestrictedContentException -> Found(null, Miss.GONE, "Age-Restricted On YouTube")
        is GeographicRestrictionException -> Found(null, Miss.GONE, "Not Shown In This Country")
        is ContentNotAvailableException -> Found(null, Miss.GONE, "No Longer On YouTube")
        is java.io.IOException -> Found(null, Miss.OTHER, "Couldn't Reach YouTube")
        else -> Found(null, Miss.OTHER, "Couldn't Read YouTube's Reply")
    }

    /** YouTube's links say when they run out (about six hours). */
    private fun expiry(url: String): Long =
        (Regex("[?&/]expire[=/](\\d{9,11})").find(url)?.groupValues?.get(1)?.toLongOrNull()?.times(1000) ?: (System.currentTimeMillis() + 4 * 3_600_000L)) - 10 * 60_000L

    private suspend fun resolveOne(youtubeKey: String): Found = withContext(Dispatchers.IO) {
        runCatching {
            ensureInit()
            val info = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$youtubeKey")
            val videos = info.videoOnlyStreams.filter {
                it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl && it.height in 1..1080
            }
            // H.264 first: YouTube's MP4s are often AV1 now, which this TV can't decode ("Trailer Unavailable").
            fun codec(v: org.schabi.newpipe.extractor.stream.VideoStream) = runCatching { v.codec ?: "" }.getOrDefault("").lowercase()
            val video = videos.filter { codec(it).startsWith("avc") }.maxByOrNull { it.height }
                ?: videos.filter { !codec(it).startsWith("av01") }.maxByOrNull { it.height }
                ?: videos.maxByOrNull { it.height }
            // YouTube's 4K is VP9 or AV1, never H.264; its HDR ones are separate, 10-bit versions.
            val sharp = info.videoOnlyStreams.filter { v ->
                v.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && v.isUrl && v.height in 1..2160 && (v.height > 1080 || v.width > 2000)
            }.sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.width * it.height }
                .thenBy { runCatching { it.fps }.getOrDefault(30) > 30 }.thenBy { codec(it).startsWith("av01") })
                .filter { v -> BigVideo.plays(codec(v), v.width, v.height, runCatching { v.fps }.getOrDefault(30)) }
            val sdr = sharp.firstOrNull { !BigVideo.isHdr(codec(it)) }
            // HDR first on an HDR TV, as long as it isn't a smaller picture than the ordinary one.
            val hdr = if (DeviceCaps.hdr10) sharp.firstOrNull { BigVideo.isHdr(codec(it)) }?.takeIf { sdr == null || it.width >= sdr.width } else null
            val full = hdr ?: sdr
            // For Home: H.264 (the TV's easiest decode) at 720p or below and no more than 30fps.
            val light = videos.filter { it.height <= 720 && runCatching { it.fps <= 30 }.getOrDefault(true) }
                .let { l -> l.filter { codec(it).startsWith("avc") }.ifEmpty { l.filter { !codec(it).startsWith("av01") } }.ifEmpty { l.filter { it.format == MediaFormat.MPEG_4 } }.ifEmpty { l } }
                .maxByOrNull { it.height }
            val audios = info.audioStreams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
            // Trailers can carry several dubbed soundtracks: always take English (or the original track) where there is one.
            fun isEnglish(a: org.schabi.newpipe.extractor.stream.AudioStream) = runCatching { a.audioLocale?.language == "en" }.getOrDefault(false)
            fun isOriginal(a: org.schabi.newpipe.extractor.stream.AudioStream) = runCatching {
                a.audioTrackType == null || a.audioTrackType == org.schabi.newpipe.extractor.stream.AudioTrackType.ORIGINAL
            }.getOrDefault(true)
            val pool = audios.filter { isEnglish(it) && isOriginal(it) }
                .ifEmpty { audios.filter { isEnglish(it) && runCatching { it.audioTrackType != org.schabi.newpipe.extractor.stream.AudioTrackType.DESCRIPTIVE }.getOrDefault(true) } }
                .ifEmpty { audios.filter { isOriginal(it) } }
                .ifEmpty { audios }
            val audio = pool.filter { it.format == MediaFormat.M4A }.ifEmpty { pool }.maxByOrNull { it.averageBitrate }
            val muxed = info.videoStreams
                .filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && it.isUrl }
                .maxByOrNull { it.height }
            when {
                video != null -> Streams(video.content, audio?.content, light?.content, full?.content, sdr?.content?.takeIf { hdr != null })
                muxed != null -> Streams(muxed.content, null)
                else -> null
            }
        }.fold({ s ->
            if (s == null) Found(null, Miss.GONE, "No Playable Version On YouTube")
            else s.copy(key = youtubeKey, until = expiry(s.video)).let { cache[youtubeKey] = it; Found(it) }
        }, { e -> android.util.Log.w("Reel", "trailer $youtubeKey", e); explain(e) })
    }
}

/** Whether the TV's own video chip (never software) plays a format at a size. */
private object BigVideo {
    // VP9 profile 2 and AV1 Main 10, plain and marked HDR10 / HDR10+ (the numbers don't clash between the two).
    private val tenBit = setOf(2, 4, 0x1000, 0x2000, 0x4000)

    /** "vp9.2", "vp09.02…" or 10-bit AV1. */
    fun isHdr(codec: String) = codec.startsWith("vp9.2") || codec.startsWith("vp09.02") ||
        (codec.startsWith("av01") && codec.split('.').getOrNull(3)?.startsWith("10") == true)

    fun plays(codec: String, w: Int, h: Int, fps: Int): Boolean = runCatching {
        val mime = when {
            codec.startsWith("vp9") || codec.startsWith("vp09") -> "video/x-vnd.on2.vp9"
            codec.startsWith("av01") -> "video/av01"
            else -> return false
        }
        android.media.MediaCodecList(android.media.MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
            !c.isEncoder && c.supportedTypes.any { it.equals(mime, ignoreCase = true) } &&
                (if (android.os.Build.VERSION.SDK_INT >= 29) c.isHardwareAccelerated
                else !c.name.startsWith("OMX.google", true) && !c.name.startsWith("c2.android", true)) &&
                (!isHdr(codec) || c.getCapabilitiesForType(mime).profileLevels.any { it.profile in tenBit }) &&
                c.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(w, h, fps.coerceAtLeast(24).toDouble()) == true
        }
    }.getOrDefault(false)
}
