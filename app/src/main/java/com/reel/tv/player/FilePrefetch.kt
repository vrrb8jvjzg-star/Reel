package com.reel.tv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.reel.tv.data.Http

/**
 * The first and last few MB of a film's file, read while you're still on its details page.
 *
 * Before a film can start, the player reads the start of the file (what's in it) and usually also the end (big MKV
 * and MP4 files keep their index there), each a separate trip to Premiumize's server: that was most of the 2-6s
 * between "link" and "tracks". With these in memory the player gets them instantly.
 */
object FilePrefetch {
    class Entry(val size: Long, val head: ByteArray, val tailStart: Long, val tail: ByteArray)

    private const val HEAD = 1L * 1024 * 1024
    private const val TAIL = 3L * 1024 * 1024
    private val entries = object : LinkedHashMap<String, Entry>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Entry>?) = size > 4
    }
    private val busy = java.util.Collections.synchronizedSet(HashSet<String>())

    fun get(url: String): Entry? = synchronized(entries) { entries[url] }

    /** Blocking (call off the main thread). */
    fun fetch(url: String) {
        if (get(url) != null || !busy.add(url)) return
        try {
            val (head, size) = range(url, 0, HEAD - 1) ?: return
            if (size <= 0) return
            val tailStart = maxOf(head.size.toLong(), size - TAIL)
            val tail = if (tailStart < size) range(url, tailStart, size - 1)?.first ?: return else ByteArray(0)
            synchronized(entries) { entries[url] = Entry(size, head, tailStart, tail) }
        } catch (_: Throwable) {
        } finally { busy.remove(url) }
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
        val inHead = e != null && pos < e.head.size
        val inTail = e != null && pos >= e.tailStart && pos < e.size && e.tail.isNotEmpty()
        if (e == null || (!inHead && !inTail)) {
            viaUpstreamOnly = true
            return upstream.open(dataSpec)
        }
        viaUpstreamOnly = false
        if (inHead) { mem = e.head; memBase = 0 } else { mem = e.tail; memBase = e.tailStart }
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) pos + dataSpec.length else e.size
        return end - pos
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (viaUpstreamOnly) return upstream.read(buffer, offset, length)
        if (length == 0) return 0
        if (pos >= end) return C.RESULT_END_OF_INPUT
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
        upOpen = false; viaUpstreamOnly = false; mem = null; spec = null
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
        val size: Long; val head: ByteArray; val tail: ByteArray
        if (e != null && e.head.size >= CHUNK && e.tail.size >= CHUNK && e.tailStart + e.tail.size == e.size) {
            size = e.size; head = e.head.copyOf(CHUNK); tail = e.tail.copyOfRange(e.tail.size - CHUNK, e.tail.size)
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

