package com.reel.tv.data.live

import com.reel.tv.data.str
import org.json.JSONObject

enum class PlaylistType(val label: String) { XTREAM("Xtream Codes"), M3U("M3U link") }

/** An IPTV provider login. Stored only on the TV. */
data class Playlist(
    val id: String,
    val name: String,
    val type: PlaylistType,
    val url: String,
    val username: String = "",
    val password: String = "",
    val epgUrl: String = "",
    val userAgent: String = "",
) {
    /** Xtream server root, e.g. http://host:8080 (tolerates pasted player_api.php / get.php links). */
    val server: String
        get() {
            var s = url.trim()
            if (!s.startsWith("http://") && !s.startsWith("https://")) s = "http://$s"
            listOf("/player_api.php", "/get.php", "/xmltv.php").forEach { marker ->
                val i = s.indexOf(marker)
                if (i > 0) s = s.substring(0, i)
            }
            return s.trimEnd('/')
        }

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("name", name).put("type", type.name).put("url", url)
        .put("user", username).put("pass", password).put("epg", epgUrl).put("ua", userAgent)

    companion object {
        fun fromJson(o: JSONObject) = Playlist(
            id = o.getString("id"),
            name = o.optString("name"),
            type = runCatching { PlaylistType.valueOf(o.optString("type")) }.getOrDefault(PlaylistType.M3U),
            url = o.optString("url"),
            username = o.optString("user"),
            password = o.optString("pass"),
            epgUrl = o.optString("epg"),
            userAgent = o.optString("ua"),
        )
    }
}

data class Channel(
    val key: String,
    val playlistId: String,
    val name: String,
    val group: String,
    val logo: String?,
    val url: String,
    val epgId: String?,
    val number: Int,
    val catchupDays: Int,
    val streamId: String?,
    /** Set from your edits (not saved with the provider's list): forced guide source, guide time shift, and the provider's own name. */
    val epgSource: String? = null,
    val epgOffsetMin: Int = 0,
    val providerName: String = name,
    /** Your channels: the other streams behind it, best first, tried in turn if the main one fails or stalls. */
    val backups: List<String> = emptyList(),
    /** Measured quality of each stream (main first, then backups): height and frame rate, 0 if not tested. */
    val heights: List<Int> = emptyList(),
    val fpss: List<Int> = emptyList(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("k", key).put("p", playlistId).put("n", name).put("g", group)
        .put("l", logo ?: JSONObject.NULL).put("u", url).put("e", epgId ?: JSONObject.NULL)
        .put("no", number).put("c", catchupDays).put("s", streamId ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Channel(
            key = o.getString("k"),
            playlistId = o.optString("p"),
            name = o.optString("n"),
            group = o.optString("g"),
            logo = o.str("l"),
            url = o.optString("u"),
            epgId = o.str("e"),
            number = o.optInt("no"),
            catchupDays = o.optInt("c"),
            streamId = o.str("s"),
        )
    }
}

data class Programme(val start: Long, val stop: Long, val title: String, val desc: String) {
    fun isLive(now: Long) = now in start until stop
    fun progress(now: Long): Float =
        if (stop <= start) 0f else ((now - start).toFloat() / (stop - start)).coerceIn(0f, 1f)
}

/** Your changes to one channel, layered on top of what the provider sends (so a playlist refresh keeps them). */
data class ChannelEdit(
    val name: String? = null,
    val logo: String? = null,
    /** null = automatic; a playlist id = that playlist's guide; "*<url>" = an extra guide. */
    val epgSource: String? = null,
    /** The channel id inside that guide, e.g. "RacingUK.uk". null = match by name. */
    val epgId: String? = null,
    val offsetMin: Int = 0,
    val hidden: Boolean = false,
) {
    val isEmpty get() = name == null && logo == null && epgSource == null && epgId == null && offsetMin == 0 && !hidden

    fun toJson(): JSONObject = JSONObject().apply {
        name?.let { put("n", it) }; logo?.let { put("l", it) }; epgSource?.let { put("s", it) }
        epgId?.let { put("e", it) }; if (offsetMin != 0) put("o", offsetMin); if (hidden) put("h", true)
    }

    companion object {
        fun fromJson(o: JSONObject) = ChannelEdit(o.str("n"), o.str("l"), o.str("s"), o.str("e"), o.optInt("o"), o.optBoolean("h"))
    }
}

/** A category you made yourself, holding channels from any playlist in your own order. */
data class CustomGroup(val id: String, val name: String, val keys: List<String>) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("keys", org.json.JSONArray(keys))

    companion object {
        fun fromJson(o: JSONObject): CustomGroup {
            val arr = o.optJSONArray("keys")
            return CustomGroup(o.getString("id"), o.optString("name"), (0 until (arr?.length() ?: 0)).map { arr!!.getString(it) })
        }
    }
}

/** One provider stream behind one of your channels. */
data class StreamRef(
    val pid: String, val sid: String, val name: String, val epg: String?,
    /** Measured by the stream test (kept: a stream's quality and frame rate are assumed not to change). 0 = not measured. */
    val height: Int = 0, val fps: Int = 0,
) {
    /** Best first: measured quality and frame rate if tested, otherwise what the name says. */
    val rank: Int get() = if (height > 0) qualityFromHeight(height) * 1000 + (if (fps > 0) fps else ProviderIndex.fpsOf(name)) else ProviderIndex.rank(name)

    fun toJson(): JSONObject = JSONObject().put("p", pid).put("s", sid).put("n", name).put("e", epg ?: JSONObject.NULL)
        .apply { if (height > 0) put("h", height); if (fps > 0) put("f", fps) }

    companion object {
        fun fromJson(o: JSONObject) = StreamRef(o.optString("p"), o.optString("s"), o.optString("n"), o.str("e"), o.optInt("h"), o.optInt("f"))
        fun qualityFromHeight(h: Int) = when { h >= 2000 -> 4; h >= 1000 -> 3; h >= 700 -> 2; else -> 1 }
    }
}

/** One of your channels: one name and logo, with its streams behind it (main first, then backups). */
data class MyChannel(
    val id: String, val name: String, val logo: String?, val streams: List<StreamRef>, val guide: String? = null,
    /** Minutes added to this channel's guide times, for a provider whose listings are an hour out. */
    val guideShift: Int = 0,
) {
    val key get() = "my:$id"

    fun toJson(): JSONObject = JSONObject().put("id", id).put("n", name).put("l", logo ?: JSONObject.NULL)
        .put("s", org.json.JSONArray(streams.map { it.toJson() })).put("g", guide ?: JSONObject.NULL)
        .apply { if (guideShift != 0) put("gs", guideShift) }

    companion object {
        fun fromJson(o: JSONObject): MyChannel {
            val a = o.optJSONArray("s")
            return MyChannel(o.getString("id"), o.optString("n"), o.str("l"),
                (0 until (a?.length() ?: 0)).map { StreamRef.fromJson(a!!.getJSONObject(it)) }, o.str("g"), o.optInt("gs"))
        }
    }
}
