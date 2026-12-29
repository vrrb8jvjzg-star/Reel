package com.reel.tv.player

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import com.google.mlkit.common.sdkinternal.MlKitContext
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.TextRecognizer
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import java.util.concurrent.Executors

/** Reads the words in the video picture as it stands (never our own subtitles, which are on a layer above it). All on the TV itself. */
class PictureReader(private val context: Context) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r ->
        Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, "picture-words")
    }
    private var recognizer: TextRecognizer? = null
    private var picture: Bitmap? = null
    private var busy = false
    private var closed = false
    private var failed = 0
    private var blank = 0

    /** False once it's clear this TV doesn't let the picture be read (or not for this video). */
    val usable: Boolean get() = !closed && Build.VERSION.SDK_INT >= 26 && failed < 3 && blank < 6

    /** Main thread. Loading takes a moment, so it's done before the first line is due. */
    fun warmUp() { if (usable) runCatching { ready() }.onFailure { failed = 3 } }

    private fun ready(): TextRecognizer = recognizer ?: run {
        MlKitContext.initializeIfNeeded(context.applicationContext)
        TextRecognition.getClient(TextRecognizerOptions.Builder().setExecutor(worker).build()).also { recognizer = it }
    }

    /** Main thread, and answers there: the words, or null if they couldn't be read. Says false if it's still on the last one. */
    fun read(view: SurfaceView, done: (String?) -> Unit): Boolean {
        if (busy || !usable || view.width <= 0 || view.height <= 0 || view.holder.surface?.isValid != true) return false
        val h = (WIDTH.toLong() * view.height / view.width).toInt().coerceIn(200, 1000)
        val into = picture?.takeIf { it.height == h } ?: Bitmap.createBitmap(WIDTH, h, Bitmap.Config.ARGB_8888).also { picture = it }
        busy = true
        fun finish(words: String?, bad: Boolean) {
            busy = false
            if (bad) failed++ else failed = 0
            if (!closed) done(words)
        }
        return runCatching {
            PixelCopy.request(view, into, { result ->
                if (closed) { busy = false; return@request }
                if (result != PixelCopy.SUCCESS) { finish(null, true); return@request }
                if (isBlank(into)) { blank++; finish(null, false); return@request }
                blank = 0
                runCatching {
                    ready().process(InputImage.fromBitmap(into, 0))
                        .addOnSuccessListener { finish(it.text, false) }
                        .addOnFailureListener { finish(null, true) }
                }.onFailure { finish(null, true) }
            }, main)
        }.onFailure { busy = false; failed++ }.isSuccess
    }

    /** Some TVs hand back plain black for video they won't let apps see. */
    private fun isBlank(b: Bitmap): Boolean {
        for (y in 8 until b.height step 24) for (x in 8 until b.width step 24) if (b.getPixel(x, y) and 0x00F8F8F8 != 0) return false
        return true
    }

    fun close() {
        closed = true
        runCatching { recognizer?.close() }
        recognizer = null; picture = null
        worker.shutdown()
    }

    private companion object { const val WIDTH = 1280 }
}
