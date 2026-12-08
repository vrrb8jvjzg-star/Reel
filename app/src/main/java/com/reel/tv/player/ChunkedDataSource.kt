package com.reel.tv.player

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener

/**
 * Reads a file in fixed-size byte ranges (2 MB) instead of one open-ended request.
 * YouTube slows down long open-ended downloads to playback speed, which is what made some trailers buffer;
 * short ranged requests are served at full speed (the same trick NewPipe and SmartTube use).
 */
@OptIn(UnstableApi::class)
class ChunkedDataSource(private val upstream: DataSource, private val chunk: Long = 2L * 1024 * 1024) : DataSource {
    private var spec: DataSpec? = null
    private var pos = 0L
    private var end = C.LENGTH_UNSET.toLong()
    private var chunkLeft = 0L

    override fun addTransferListener(transferListener: TransferListener) = upstream.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        spec = dataSpec
        pos = dataSpec.position
        val wanted = dataSpec.length
        val first = if (wanted != C.LENGTH_UNSET.toLong()) minOf(wanted, chunk) else chunk
        val got = upstream.open(dataSpec.buildUpon().setLength(first).build())
        chunkLeft = if (got == C.LENGTH_UNSET.toLong()) Long.MAX_VALUE else got
        val total = totalLength()
        end = when {
            wanted != C.LENGTH_UNSET.toLong() -> pos + wanted
            total > 0 -> total
            got != C.LENGTH_UNSET.toLong() && got < first -> pos + got // small file, all of it already
            else -> C.LENGTH_UNSET.toLong()
        }
        return if (end > 0) end - pos else C.LENGTH_UNSET.toLong()
    }

    /** Total file size from "Content-Range: bytes 0-2097151/48213377". */
    private fun totalLength(): Long {
        val header = upstream.responseHeaders.entries.firstOrNull { it.key.equals("Content-Range", ignoreCase = true) }
            ?.value?.firstOrNull() ?: return -1
        return header.substringAfter('/', "").trim().toLongOrNull() ?: -1
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (end > 0 && pos >= end) return C.RESULT_END_OF_INPUT
        if (chunkLeft <= 0) {
            if (end <= 0) return C.RESULT_END_OF_INPUT
            upstream.close()
            val len = minOf(chunk, end - pos)
            val got = upstream.open(spec!!.buildUpon().setPosition(pos).setLength(len).build())
            chunkLeft = if (got == C.LENGTH_UNSET.toLong()) len else got
        }
        val n = upstream.read(buffer, offset, minOf(length.toLong(), chunkLeft).toInt())
        if (n == C.RESULT_END_OF_INPUT) {
            chunkLeft = 0
            return if (end > 0 && pos < end) read(buffer, offset, length) else n
        }
        pos += n
        chunkLeft -= n
        return n
    }

    override fun getUri(): Uri? = upstream.uri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream.responseHeaders

    override fun close() {
        upstream.close()
    }

    class Factory(private val upstream: DataSource.Factory) : DataSource.Factory {
        override fun createDataSource(): DataSource = ChunkedDataSource(upstream.createDataSource())
    }
}
