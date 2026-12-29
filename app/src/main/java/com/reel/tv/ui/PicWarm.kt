package com.reel.tv.ui

import android.content.Context
import android.graphics.drawable.ColorDrawable
import coil.decode.DecodeResult
import coil.decode.Decoder
import coil.request.CachePolicy
import coil.request.ImageRequest
import com.reel.tv.data.Title
import com.reel.tv.data.Tmdb
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Fetches pictures before they're needed. Only two at a time, so the picture you're actually looking at never queues
 * behind ones that might be wanted later.
 */
internal object PicWarm {
    private val gate = Semaphore(2)

    /** A picture saved to storage without being decoded: no work for the processor, nothing pushed out of memory. */
    private val skipDecode = Decoder.Factory { _, _, _ -> Decoder { DecodeResult(ColorDrawable(0), false) } }

    /** While a film plays, the connection is all its own: anything fetched ahead waits. */
    private suspend fun afterFilm() { while (TrailerPlayers.filmPlaying || com.reel.tv.data.PlayFirst.on) kotlinx.coroutines.delay(2_000) }

    suspend fun toDisk(ctx: Context, url: String?) {
        if (url == null) return
        afterFilm()
        gate.withPermit {
            runCatching {
                coil.Coil.imageLoader(ctx).execute(
                    ImageRequest.Builder(ctx).data(url).memoryCachePolicy(CachePolicy.DISABLED).decoderFactory(skipDecode).size(1, 1).build()
                )
            }
        }
    }

    /** Exactly what a tile asks for (so the tile finds it in memory and shows it in the same frame). */
    fun posterRequest(ctx: Context, t: Title): ImageRequest = ImageRequest.Builder(ctx)
        .data(Tmdb.img(t.poster, "w500")).size(POSTER_SIZE).transformations(TrimPosterFrame).build()

    fun wideRequest(ctx: Context, t: Title): ImageRequest = ImageRequest.Builder(ctx)
        .data(Tmdb.img(t.backdrop ?: t.poster, "w1280")).size(WIDE_SIZE).build()

    suspend fun toMemory(ctx: Context, r: ImageRequest) { afterFilm(); gate.withPermit { runCatching { coil.Coil.imageLoader(ctx).execute(r) } } }

    /** Exactly what an episode's tile asks for. */
    fun stillRequest(ctx: Context, url: String, attempt: Int = 0): ImageRequest = ImageRequest.Builder(ctx).data(url).size(480, 270)
        // Asking again has to look like a different request, or the tile takes no notice. The picture is the same one.
        .apply { if (attempt > 0) setParameter("attempt", attempt, memoryCacheKey = null) }.build()

    /** Episode pictures, in order, several at a time; in memory ready to show, or just saved to storage. */
    suspend fun stills(ctx: Context, urls: List<String>, memory: Boolean) = coroutineScope {
        val loader = coil.Coil.imageLoader(ctx)
        val some = Semaphore(6)
        urls.map { u ->
            async {
                some.withPermit {
                    afterFilm()
                    val r = if (memory) stillRequest(ctx, u)
                        else ImageRequest.Builder(ctx).data(u).memoryCachePolicy(CachePolicy.DISABLED).decoderFactory(skipDecode).size(1, 1).build()
                    if (runCatching { loader.execute(r) }.getOrNull() is coil.request.ErrorResult) {
                        kotlinx.coroutines.delay(600)
                        runCatching { loader.execute(r) }
                    }
                }
            }
        }.awaitAll()
        Unit
    }

    /** Everything a row shows with [target] selected, decoded and ready; gives up waiting after [maxMs]. */
    suspend fun rowReady(ctx: Context, items: List<Title>, target: Int, maxMs: Long) {
        val loader = coil.Coil.imageLoader(ctx)
        val want = ((target - 1)..(target + 4)).mapNotNull { items.getOrNull(it) }.map { posterRequest(ctx, it) } +
            ((target - 1)..(target + 1)).mapNotNull { items.getOrNull(it) }.map { wideRequest(ctx, it) }
        withTimeoutOrNull(maxMs) { coroutineScope { want.map { r -> async { runCatching { loader.execute(r) } } }.awaitAll() } }
    }
}
