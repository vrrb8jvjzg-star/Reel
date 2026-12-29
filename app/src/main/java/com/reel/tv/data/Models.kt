package com.reel.tv.data

import org.json.JSONArray
import org.json.JSONObject

enum class MediaType(val tmdb: String, val stremio: String) {
    MOVIE("movie", "movie"), TV("tv", "series")
}

data class Title(
    val tmdbId: Int,
    val type: MediaType,
    val name: String,
    val poster: String?,
    val backdrop: String?,
    val overview: String,
    val year: String,
    val rating: Double,
) {
    val key get() = "${type.tmdb}:$tmdbId"

    fun toJson(): JSONObject = JSONObject()
        .put("id", tmdbId).put("type", type.name).put("name", name)
        .put("poster", poster ?: JSONObject.NULL).put("backdrop", backdrop ?: JSONObject.NULL)
        .put("overview", overview).put("year", year).put("rating", rating)

    companion object {
        fun fromJson(o: JSONObject) = Title(
            tmdbId = o.getInt("id"),
            type = MediaType.valueOf(o.getString("type")),
            name = o.optString("name"),
            poster = o.str("poster"),
            backdrop = o.str("backdrop"),
            overview = o.optString("overview"),
            year = o.optString("year"),
            rating = o.optDouble("rating", 0.0),
        )
    }
}

data class SeasonInfo(val number: Int, val name: String, val episodeCount: Int)

data class Episode(
    val season: Int,
    val number: Int,
    val name: String,
    val overview: String,
    val still: String?,
    val runtime: Int?,
    val airDate: String?,
)

data class Person(val name: String, val role: String, val photo: String?)

data class TitleDetails(
    val title: Title,
    val imdbId: String?,
    val logo: String?,
    val genres: List<String>,
    val runtime: Int?,
    val certification: String?,
    val seasons: List<SeasonInfo>,
    val trailerKeys: List<String>,
    val cast: List<Person> = emptyList(),
    /** A film out in cinemas but not yet released digitally / on disc / on TV anywhere. */
    val cinemaOnly: Boolean = false,
    val isAnime: Boolean = false,
    /** Only in cinemas, and either not out yet or out for under ~2 months: nothing genuine can exist yet. */
    val cinemaFresh: Boolean = false,
    /** First release / first air date (yyyy-MM-dd), if known. */
    val firstAir: String? = null,
    /** A show with nothing aired yet (premiere in the future, or no date at all while it's still being made). */
    val notOut: Boolean = false,
)

/** One playable option returned by an addon. */
data class Source(
    val addon: String,
    val name: String,
    val title: String,
    val url: String?,
    val infoHash: String?,
    val fileIdx: Int?,
    val filename: String?,
    val bingeGroup: String?,
    val sizeBytes: Long,
    val resolution: Int,
    val tags: List<String>,
    val cached: Boolean?,
) {
    /** First line of the description, usually the release name. */
    val release: String get() = filename ?: title.lineSequence().firstOrNull()?.trim().orEmpty()

    val sizeText: String
        get() = when {
            sizeBytes <= 0 -> ""
            sizeBytes >= 1_000_000_000 -> String.format("%.1f GB", sizeBytes / 1e9)
            else -> String.format("%.0f MB", sizeBytes / 1e6)
        }

    fun toJson(): JSONObject = JSONObject()
        .put("addon", addon).put("name", name).put("title", title)
        .put("url", url ?: JSONObject.NULL).put("infoHash", infoHash ?: JSONObject.NULL)
        .put("fileIdx", fileIdx ?: JSONObject.NULL).put("filename", filename ?: JSONObject.NULL)
        .put("bingeGroup", bingeGroup ?: JSONObject.NULL).put("size", sizeBytes)
        .put("res", resolution).put("tags", JSONArray(tags))
        .put("cached", cached ?: JSONObject.NULL)

    companion object {
        fun fromJson(o: JSONObject) = Source(
            addon = o.optString("addon"),
            name = o.optString("name"),
            title = o.optString("title"),
            url = o.str("url"),
            infoHash = o.str("infoHash"),
            fileIdx = if (o.isNull("fileIdx")) null else o.optInt("fileIdx"),
            filename = o.str("filename"),
            bingeGroup = o.str("bingeGroup"),
            sizeBytes = o.optLong("size"),
            resolution = o.optInt("res"),
            tags = o.optJSONArray("tags")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList(),
            cached = if (o.isNull("cached") || !o.has("cached")) null else o.optBoolean("cached"),
        )
    }
}

/** [forced]: its name says it holds only the foreign parts. */
data class Sub(
    val url: String, val lang: String, val forced: Boolean = false,
    /** The copy it was made for, as its maker named it. */
    val name: String = "",
    /** Recognised by the video's own fingerprint: made for this very file. */
    val exact: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject().put("url", url).put("lang", lang).put("forced", forced).put("name", name).put("exact", exact)
    companion object { fun fromJson(o: JSONObject) = Sub(o.getString("url"), o.optString("lang"), o.optBoolean("forced"), o.optString("name"), o.optBoolean("exact")) }
}

/** Everything the player needs, passed as JSON in the Intent. */
data class PlayRequest(
    val title: Title,
    val imdbId: String,
    val season: Int?,
    val episode: Int?,
    val episodeName: String?,
    val sources: List<Source>,
    val startIndex: Int,
    val subs: List<Sub>,
    val resumeMs: Long,
    /** Used when [resumeMs] is 0 but Trakt knows how far through you were (0..1). */
    val resumeFraction: Float = 0f,
    /** Opened with just the link you were on: the other links are looked up once it's playing. */
    val fill: Boolean = false,
) {
    val isEpisode get() = season != null && episode != null

    val displayTitle: String
        get() = if (isEpisode) "${title.name} · S${season}:E${episode}" + (episodeName?.let { " · $it" } ?: "") else title.name

    fun toJson(): String = JSONObject()
        .put("title", title.toJson()).put("imdb", imdbId)
        .put("season", season ?: JSONObject.NULL).put("episode", episode ?: JSONObject.NULL)
        .put("episodeName", episodeName ?: JSONObject.NULL)
        .put("sources", JSONArray(sources.map { it.toJson() }))
        .put("index", startIndex)
        .put("subs", JSONArray(subs.map { it.toJson() }))
        .put("resume", resumeMs)
        .put("resumeFraction", resumeFraction.toDouble())
        .put("fill", fill)
        .toString()

    companion object {
        fun fromJson(s: String): PlayRequest {
            val o = JSONObject(s)
            return PlayRequest(
                title = Title.fromJson(o.getJSONObject("title")),
                imdbId = o.getString("imdb"),
                season = if (o.isNull("season")) null else o.getInt("season"),
                episode = if (o.isNull("episode")) null else o.getInt("episode"),
                episodeName = o.str("episodeName"),
                sources = o.getJSONArray("sources").objects().map { Source.fromJson(it) },
                startIndex = o.optInt("index"),
                subs = o.optJSONArray("subs")?.objects()?.map { Sub.fromJson(it) } ?: emptyList(),
                resumeMs = o.optLong("resume"),
                resumeFraction = o.optDouble("resumeFraction", 0.0).toFloat(),
                fill = o.optBoolean("fill"),
            )
        }
    }
}
