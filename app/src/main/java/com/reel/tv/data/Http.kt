package com.reel.tv.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object Http {
    const val UA = "Reel/1.0 (Android TV)"

    val client: OkHttpClient = OkHttpClient.Builder()
        // TMDB pages ask for many things at once: let more run side by side to the same server (default 5).
        .dispatcher(okhttp3.Dispatcher().apply { maxRequestsPerHost = 12 })
        // Connections to every link finder stay open between searches (the default keeps five in all).
        .connectionPool(okhttp3.ConnectionPool(16, 5, TimeUnit.MINUTES))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    private var cacheDir: java.io.File? = null
    fun init(dir: java.io.File) { cacheDir = dir }

    /**
     * TMDB answers kept on storage for as long as TMDB says they're good for (a few hours), so details, logos and
     * episode lists seen earlier come back without the internet, even after a restart.
     */
    val catalogue: OkHttpClient by lazy {
        cacheDir?.let { client.newBuilder().cache(okhttp3.Cache(java.io.File(it, "tmdb"), 40L * 1024 * 1024)).build() } ?: client
    }

    /**
     * Films and shows: if nothing arrives for 12 seconds the connection is dead, so give up on it and let the player
     * open a new one where it left off (it used to sit there for 30).
     *
     * One connection per read, never shared: on a shared one (HTTP/2), what was still on its way from the old place
     * after fast forwarding had to come in first and held up the new place. Dropping a connection of its own ends that.
     */
    val media: OkHttpClient by lazy {
        client.newBuilder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS)
            .protocols(listOf(okhttp3.Protocol.HTTP_1_1)).connectionPool(okhttp3.ConnectionPool(3, 1, TimeUnit.MINUTES)).build()
    }

    /** Pictures: a connection that has gone quiet is given up on quickly, so the picture can be asked for again. */
    val pictures: OkHttpClient by lazy {
        client.newBuilder().connectTimeout(6, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build()
    }

    /**
     * Opens the secure connections to the main servers in the background (each costs this TV a noticeable moment
     * the first time), so the first rows, pictures and Play don't wait for it. Pictures share these connections.
     */
    fun warmConnections() {
        Thread({
            listOf("https://api.themoviedb.org/", "https://image.tmdb.org/", "https://api.trakt.tv/", "https://www.premiumize.me/",
                "https://opensubtitles-v3.strem.io/").plus(Scrapers.active.mapNotNull { sc -> runCatching { java.net.URI(sc.template.substringBefore("/stream")).let { "https://${it.host}/" } }.getOrNull() }).distinct().forEach { u ->
                runCatching { client.newCall(Request.Builder().url(u).head().header("User-Agent", UA).build()).execute().close() }
            }
        }, "warm-connections").apply { isDaemon = true; priority = Thread.MIN_PRIORITY }.start()
    }

    suspend fun get(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 0, via: OkHttpClient = client): String =
        withContext(Dispatchers.IO) {
            val c = if (timeoutMs > 0) via.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build() else via
            val req = Request.Builder().url(url).header("User-Agent", UA)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            c.newCall(req).execute().use { r ->
                if (!r.isSuccessful) throw IOException("HTTP ${r.code} from ${r.request.url.host}")
                r.body?.string() ?: ""
            }
        }

    /** A text file whose alphabet may not be the one it claims (subtitles, mostly). */
    suspend fun getText(url: String, timeoutMs: Long = 10_000): String = withContext(Dispatchers.IO) {
        val c = client.newBuilder().callTimeout(timeoutMs, TimeUnit.MILLISECONDS).build()
        c.newCall(Request.Builder().url(url).header("User-Agent", UA).build()).execute().use { r ->
            if (!r.isSuccessful) throw IOException("HTTP ${r.code} from ${r.request.url.host}")
            TextFix.read(r.body?.bytes() ?: ByteArray(0))
        }
    }

    suspend fun postForm(url: String, form: Map<String, String>, headers: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val body = FormBody.Builder().apply { form.forEach { (k, v) -> add(k, v) } }.build()
            val req = Request.Builder().url(url).post(body).header("User-Agent", UA)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            client.newCall(req).execute().use { r ->
                val text = r.body?.string() ?: ""
                if (!r.isSuccessful && text.isBlank()) throw IOException("HTTP ${r.code} from ${r.request.url.host}")
                text
            }
        }

    data class Reply(val code: Int, val body: String)

    /** Any method, JSON or no body, never throws on HTTP errors: callers check [Reply.code]. */
    suspend fun send(
        method: String,
        url: String,
        json: String? = null,
        headers: Map<String, String> = emptyMap(),
    ): Reply = withContext(Dispatchers.IO) {
        val body = json?.toRequestBody("application/json".toMediaType())
            ?: if (method == "POST" || method == "PUT") ByteArray(0).toRequestBody() else null
        val req = Request.Builder().url(url).method(method, body).header("User-Agent", UA)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        client.newCall(req).execute().use { r -> Reply(r.code, r.body?.string() ?: "") }
    }

    suspend fun postMultipart(url: String, fields: Map<String, String>, headers: Map<String, String> = emptyMap()): String =
        withContext(Dispatchers.IO) {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .apply { fields.forEach { (k, v) -> addFormDataPart(k, v) } }
                .build()
            val req = Request.Builder().url(url).post(body).header("User-Agent", UA)
                .apply { headers.forEach { (k, v) -> header(k, v) } }
                .build()
            client.newCall(req).execute().use { r ->
                val text = r.body?.string() ?: ""
                if (!r.isSuccessful && text.isBlank()) throw IOException("HTTP ${r.code} from ${r.request.url.host}")
                text
            }
        }

    /** Fetches and parses off the main thread (TMDB details can be hundreds of KB). */
    suspend fun getJson(url: String, headers: Map<String, String> = emptyMap(), timeoutMs: Long = 0, via: OkHttpClient = client): JSONObject {
        val body = get(url, headers, timeoutMs, via)
        return withContext(Dispatchers.Default) { JSONObject(body) }
    }
}

/** JSON helpers: org.json returns the string "null" for JSON nulls, which we never want. */
fun JSONObject.str(key: String): String? =
    if (!has(key) || isNull(key)) null else optString(key).takeIf { it.isNotBlank() }

fun JSONArray.objects(): List<JSONObject> = (0 until length()).mapNotNull { optJSONObject(it) }
