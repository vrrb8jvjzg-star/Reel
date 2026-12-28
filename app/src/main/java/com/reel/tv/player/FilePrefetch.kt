package com.reel.tv.player

import android.net.Uri
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.reel.tv.data.Http

/**
 * The first and last few MB of a film's file, read while you're still on its details page (or, if you press Play
 * straight away, at the same moment as each other).
 *
 * Before a film can start, the player reads the start of the file (what's in it) and usually also the end (big MKV
 * and MP4 files keep their index there), each a separate trip to Premiumize's server: that was most of the 2-6s
 * between "link" and "tracks". Both are asked for together, and the player reads them as they arrive.
 */
object FilePrefetch {
    /** A stretch of the file that may still be arriving. */
    class Piece {
        private val lock = Object()
        private var data = ByteArray(0)
        private var start = 0L
        private var size = -1L        // the whole file's
        private var filled = 0
        private var known = false     // where it starts and how long it is
        private var over = false      // finished, or failed

        internal fun begin(at: Long, length: Int, whole: Long) = synchronized(lock) { data = ByteArray(length); start = at; size = whole; known = true; lock.notifyAll() }
        internal fun fill(from: java.io.InputStream) {
            while (true) {
                val at = synchronized(lock) { filled }
                if (at >= data.size) break
                val n = from.read(data, at, minOf(64 * 1024, data.size - at))
                if (n < 0) break
                synchronized(lock) { filled = at + n; lock.notifyAll() }
            }
        }
        internal fun end() = synchronized(lock) { over = true; lock.notifyAll() }
        val failed: Boolean get() = synchronized(lock) { over && filled == 0 }

        private fun await(ms: Long, ready: () -> Boolean): Boolean {
            val until = SystemClock.elapsedRealtime() + ms
            while (!ready() && !over) {
                val left = until - SystemClock.elapsedRealtime()
                if (left <= 0) return false
                lock.wait(left)
            }
            return ready()
        }

        /** The whole file's size if this piece covers [pos], else -1. Waits a moment to find out. */
        fun covers(pos: Long, ms: Long): Long = synchronized(lock) {
            if (!await(ms) { known }) -1L
            else if (size > 0 && pos >= start && pos < start + (if (over) filled else data.size)) size else -1L
        }

        /** Bytes copied from [pos]; 0 if it hasn't got there and isn't going to. */
        fun read(pos: Long, into: ByteArray, offset: Int, length: Int, ms: Long): Int = synchronized(lock) {
            val i = pos - start
            if (i < 0 || i >= data.size || !await(ms) { filled > i }) return 0
            val n = minOf(length.toLong(), filled - i).toInt()
            System.arraycopy(data, i.toInt(), into, offset, n)
            n
        }

        /** All of [from, from+n), or null. */
        fun slice(from: Long, n: Int, ms: Long): ByteArray? = synchronized(lock) {
            if (!await(ms) { known }) return null
            val i = from - start
            if (i < 0 || i + n > data.size || !await(ms) { filled >= i + n }) null else data.copyOfRange(i.toInt(), i.toInt() + n)
        }
    }

    class Entry(val head: Piece = Piece(), val tail: Piece = Piece())

    private const val HEAD = 3 * 1024 * 1024
    private const val TAIL = 3 * 1024 * 1024
    private val entries = object : LinkedHashMap<String, Entry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 4
    }

    fun get(url: String): Entry? = synchronized(entries) { entries[url]?.takeIf { !it.head.failed } }

    /** Returns at once; both ends are read on their own threads. */
    fun start(url: String) {
        val e = Entry()
        synchronized(entries) {
            if (entries[url]?.head?.failed == false) return
            entries.remove(url)
            entries[url] = e
        }
        Thread({ read(url, "bytes=0-${HEAD - 1}", HEAD, e.head) }, "film-start").apply { isDaemon = true }.start()
        Thread({ read(url, "bytes=-$TAIL", TAIL, e.tail) }, "film-end").apply { isDaemon = true }.start()
    }

    private fun read(url: String, range: String, most: Int, into: Piece) {
        try {
            val req = okhttp3.Request.Builder().url(url).header("Range", range).header("User-Agent", Http.UA).build()
            Http.media.newCall(req).execute().use { r ->
                val cr = r.header("Content-Range") ?: return
                if (r.code != 206) return
                val whole = cr.substringAfter('/', "").trim().toLongOrNull() ?: return
                val at = cr.substringAfter("bytes").trim().substringBefore('-').toLongOrNull() ?: return
                val body = r.body ?: return
                into.begin(at, minOf(most.toLong(), whole - at).toInt(), whole)
                body.byteStream().use { into.fill(it) }
            }
        } catch (_: Throwable) {
        } finally { into.end() }
    }

    /** One stretch from the middle of the file being played: the video just after an intro. */
    class Spot(val url: String, val start: Long, val bytes: ByteArray, val size: Long)
    @Volatile var spot: Spot? = null
        private set

    /** Blocking (call off the main thread). */
    fun fetchSpot(url: String, start: Long, length: Int) {
        spot = null // let go of the last one first
        runCatching {
            val (b, size) = range(url, start, start + length - 1) ?: return
            if (size > 0 && b.isNotEmpty()) spot = Spot(url, start, b, size)
        }
    }

    fun dropSpot() { spot = null }

    private fun range(url: String, from: Long, to: Long): Pair<ByteArray, Long>? {
        val req = okhttp3.Request.Builder().url(url).header("Range", "bytes=$from-$to").header("User-Agent", Http.UA).build()
        Http.client.newCall(req).execute().use { r ->
            if (r.code != 206) return null
            val total = r.header("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull() ?: -1
            val body = r.body?.bytes() ?: return null
            return body to total
        }
    }
}

/** Serves reads from [FilePrefetch] when it has those bytes; everything else goes to the network as usual. */
@OptIn(UnstableApi::class)
class PrefetchDataSource(private val upstream: DataSource) : DataSource {
    private var spec: DataSpec? = null
    private var mem: ByteArray? = null
    private var piece: FilePrefetch.Piece? = null
    private var memBase = 0L     // file position of mem[0]
    private var pos = 0L
    private var end = C.LENGTH_UNSET.toLong() // file position to stop at (or unset)
    private var upOpen = false
    private var viaUpstreamOnly = false

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        pos = dataSpec.position
        val e = FilePrefetch.get(dataSpec.uri.toString())
        val sp = FilePrefetch.spot?.takeIf { it.url == dataSpec.uri.toString() && pos >= it.start && pos < it.start + it.bytes.size }
        if (sp != null) {
            viaUpstreamOnly = false
            mem = sp.bytes; memBase = sp.start
            end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) pos + dataSpec.length else sp.size
            return end - pos
        }
        for (p in listOfNotNull(e?.head, e?.tail)) {
            val whole = p.covers(pos, 2_500)
            if (whole <= 0) continue
            viaUpstreamOnly = false
            piece = p
            end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) pos + dataSpec.length else whole
            return end - pos
        }
        viaUpstreamOnly = true
        return upstream.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (viaUpstreamOnly) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
        piece?.takeIf { !upOpen }?.let { p ->
            val n = p.read(pos, buffer, offset, minOf(length.toLong(), end - pos).toInt(), 3_000)
            if (n > 0) { pos += n; return n }
        }
        val m = mem
        if (m != null && !upOpen) {
            val idx = pos - memBase
            if (idx in 0 until m.size) {
                val n = minOf(length.toLong(), m.size - idx, end - pos).toInt()
                System.arraycopy(m, idx.toInt(), buffer, offset, n)
                pos += n
                return n
            }
        }
        if (!upOpen) {
            upOpen = true
            upstream.open(spec!!.buildUpon().setPosition(pos).setLength(end - pos).build())
        }
        val n = upstream.read(buffer, offset, minOf(length.toLong(), end - pos).toInt())
        if (n > 0) pos += n
        return n
    }

    override fun getUri(): Uri? = spec?.uri

    override fun getResponseHeaders(): Map<String, List<String>> =
        if (viaUpstreamOnly || upOpen) upstream.responseHeaders else emptyMap()

    override fun close() {
        if (viaUpstreamOnly || upOpen) upstream.close()
        upOpen = false; viaUpstreamOnly = false; mem = null; piece = null; spec = null
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = PrefetchDataSource(upstream.createDataSource())
    }
}

/**
 * The OpenSubtitles file fingerprint: the file size plus the first and last 64 KB summed as 64-bit numbers. Taken
 * from the start/end already read for quick starts when possible, otherwise two small reads.
 */
object SubHash {
    private const val CHUNK = 65_536

    fun of(url: String): Pair<String, Long>? = runCatching {
        val e = FilePrefetch.get(url)
        val whole = e?.head?.covers(0, 5_000) ?: -1L
        val h0 = if (whole > CHUNK * 2) e!!.head.slice(0, CHUNK, 5_000) else null
        val t0 = if (h0 != null) e!!.tail.slice(whole - CHUNK, CHUNK, 8_000) else null
        val size: Long; val head: ByteArray; val tail: ByteArray
        if (h0 != null && t0 != null) {
            size = whole; head = h0; tail = t0
        } else {
            val (h, total) = read(url, 0, CHUNK - 1L) ?: return null
            if (total < CHUNK * 2) return null
            size = total; head = h; tail = read(url, total - CHUNK, total - 1)?.first ?: return null
        }
        var sum = size
        for (b in listOf(head, tail)) {
            val buf = java.nio.ByteBuffer.wrap(b, 0, CHUNK).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            while (buf.remaining() >= 8) sum += buf.long
        }
        String.format("%016x", sum) to size
    }.getOrNull()

    private fun read(url: String, from: Long, to: Long): Pair<ByteArray, Long>? {
        val req = okhttp3.Request.Builder().url(url).header("Range", "bytes=$from-$to").header("User-Agent", com.reel.tv.data.Http.UA).build()
        return com.reel.tv.data.Http.client.newCall(req).execute().use { r ->
            if (r.code != 206) return null
            val total = r.header("Content-Range")?.substringAfter('/', "")?.trim()?.toLongOrNull() ?: return null
            val b = r.body?.bytes() ?: return null
            if (b.size != (to - from + 1).toInt()) return null
            b to total
        }
    }
}

