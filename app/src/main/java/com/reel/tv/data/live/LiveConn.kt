package com.reel.tv.data.live

/**
 * Your IPTV plan allows one stream at a time. Whatever is about to open a stream (the preview, a stream test or the
 * full-screen player) takes the connection here first, which stops whoever had it, so two never overlap and the
 * provider never refuses the new one. Main thread only.
 */
object LiveConn {
    private var owner: Any? = null
    private var stopper: (() -> Unit)? = null

    fun take(who: Any, stop: () -> Unit) {
        if (owner === who) { stopper = stop; return }
        val s = stopper
        owner = who; stopper = stop
        runCatching { s?.invoke() }
    }

    fun drop(who: Any) { if (owner === who) { owner = null; stopper = null } }

    /** Stops whatever holds the connection (OK pressed to watch: the preview stops before the player opens). */
    fun stopAll() {
        val s = stopper
        owner = null; stopper = null
        runCatching { s?.invoke() }
    }
}
