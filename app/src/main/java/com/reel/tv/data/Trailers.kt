package com.reel.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Fire TV has no Google services, so YouTube trailers are resolved to direct stream URLs
 * (the same way NewPipe/SmartTube work) and played in our own player.
 */
object Trailers {
    /** [full]: sharper than 1080p, for the full-screen trailer only, when there is one this TV's video chip can play. */
    data class Streams(val video: String, val audio: String?, val light: String? = null, val full: String? = null) {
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

    /**
     * Always finds a trailer when the title has one: the chosen one (tried twice, since YouTube sometimes fails a
     * request), then the title's other trailers.
     */
    suspend fun resolve(youtubeKey: String): Streams? {
        for (key in listOf(youtubeKey) + alternates[youtubeKey].orEmpty().take(3)) {
            repeat(2) { attempt ->
                resolveOne(key)?.let { if (key != youtubeKey) cache[youtubeKey] = it; return it }
                if (attempt == 0) kotlinx.coroutines.delay(400)
            }
        }
        return null
    }

    private suspend fun resolveOne(youtubeKey: String): Streams? = withContext(Dispatchers.IO) {
        cache[youtubeKey]?.let { return@withContext it }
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
            // YouTube's 4K is VP9 or AV1, never H.264. HDR ones are left out: they can look washed out here.
            val full = info.videoOnlyStreams.filter { v ->
                v.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP && v.isUrl && v.height in 1..2160 && (v.height > 1080 || v.width > 2000) &&
                    !codec(v).let { it.startsWith("vp9.2") || it.startsWith("vp09.02") || (it.startsWith("av01") && it.split('.').getOrNull(3)?.startsWith("10") == true) }
            }.sortedWith(compareByDescending<org.schabi.newpipe.extractor.stream.VideoStream> { it.width * it.height }
                .thenBy { runCatching { it.fps }.getOrDefault(30) > 30 }.thenBy { codec(it).startsWith("av01") })
                .firstOrNull { v -> BigVideo.plays(codec(v), v.width, v.height, runCatching { v.fps }.getOrDefault(30)) }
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
                video != null -> Streams(video.content, audio?.content, light?.content, full?.content)
                muxed != null -> Streams(muxed.content, null)
                else -> null
            }
        }.getOrNull()?.also { cache[youtubeKey] = it }
    }
}

/** Whether the TV's own video chip (never software) plays a format at a size. */
private object BigVideo {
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
                c.getCapabilitiesForType(mime).videoCapabilities?.areSizeAndRateSupported(w, h, fps.coerceAtLeast(24).toDouble()) == true
        }
    }.getOrDefault(false)
}
