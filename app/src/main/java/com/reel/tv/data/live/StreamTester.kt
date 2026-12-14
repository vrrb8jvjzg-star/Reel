package com.reel.tv.data.live

import com.reel.tv.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Checks a live stream actually delivers video: connects and reads the first 400 KB within a few seconds. One at a
 * time on purpose, as providers often allow only one connection.
 */
object StreamTester {
    data class Result(val ok: Boolean, val ms: Long, val kbps: Int, val note: String)

    private val client by lazy { Http.client.newBuilder().connectTimeout(5, TimeUnit.SECONDS).readTimeout(6, TimeUnit.SECONDS).build() }

    suspend fun test(url: String, headers: Map<String, String>): Result {
        // Takes the one connection first, stopping any preview.
        val me = Any()
        withContext(Dispatchers.Main) { LiveConn.take(me) {} }
        return try { run(url, headers) } finally { withContext(Dispatchers.Main) { LiveConn.drop(me) } }
    }

    private suspend fun run(url: String, headers: Map<String, String>): Result = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        runCatching {
            val rb = Request.Builder().url(url).header("User-Agent", headers["User-Agent"] ?: Http.UA)
            client.newCall(rb.build()).execute().use { r ->
                if (!r.isSuccessful) return@withContext Result(false, 0, 0, "Error ${r.code}")
                val src = r.body?.byteStream() ?: return@withContext Result(false, 0, 0, "No Data")
                val buf = ByteArray(32 * 1024)
                var got = 0L
                val first = System.currentTimeMillis()
                while (got < 400_000 && System.currentTimeMillis() - first < 6_000) {
                    val n = src.read(buf); if (n < 0) break; got += n
                }
                val ms = System.currentTimeMillis() - t0
                val kbps = (got * 8 / maxOf(1, System.currentTimeMillis() - first)).toInt()
                if (got < 150_000) Result(false, ms, kbps, "Too Slow") else Result(true, ms, kbps, "${"%.1f".format(ms / 1000.0)}s · ${kbps / 1000} Mbps")
            }
        }.getOrElse { Result(false, System.currentTimeMillis() - t0, 0, "Didn't Load") }
    }
}
