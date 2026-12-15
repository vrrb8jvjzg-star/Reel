package com.reel.tv.data

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Who's watching. Each profile on this TV has its own Trakt account (or none: local only), watchlist, Continue
 * Watching and resume points. Settings, debrid, TMDB and Live TV are shared by everyone on the TV.
 *
 * The first profile ("p0") uses the storage the app had before profiles, so nothing already set up is lost.
 */
object Profiles {
    data class Profile(val id: String, val name: String, val icon: String) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("icon", icon)
        companion object {
            fun fromJson(o: JSONObject) = Profile(o.getString("id"), o.optString("name"), o.optString("icon", "orange1"))
        }
    }

    private lateinit var sp: SharedPreferences
    private lateinit var appCtx: Context

    val list = MutableStateFlow<List<Profile>>(emptyList())

    /** The profile whose data is loaded (the one picked, or the one highlighted on the picker). */
    var currentId: String = "p0"
        private set

    val current: Profile? get() = list.value.firstOrNull { it.id == currentId }
    val lastId: String? get() = sp.getString("last", null)

    /** Bumped when the profile changes, so screens re-read their lists. */
    val version = MutableStateFlow(0)

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        sp = ctx.getSharedPreferences("reel_profiles", Context.MODE_PRIVATE)
        list.value = runCatching {
            val a = JSONArray(sp.getString("list", "[]"))
            (0 until a.length()).map { Profile.fromJson(a.getJSONObject(it)) }
        }.getOrDefault(emptyList())
        if (list.value.isEmpty()) {
            // Already set up before profiles existed: that becomes the first profile, Trakt and all.
            val had = Prefs.traktLinked || ctx.getSharedPreferences("reel_library", Context.MODE_PRIVATE).contains("watchlist")
            if (had) { list.value = listOf(Profile("p0", "Coleton", "orange1")); saveList() }
        }
        currentId = lastId?.takeIf { id -> list.value.any { it.id == id } } ?: list.value.firstOrNull()?.id ?: "p0"
        // Library.init loads this profile and the app's start syncs Trakt, so picking it again changes nothing.
        activated = true
    }

    /** Storage key for something that belongs to a profile (p0 keeps the original names). */
    fun key(base: String, id: String = currentId) = if (id == "p0") base else "$base@$id"
    fun libraryName(id: String) = if (id == "p0") "reel_library" else "reel_library_$id"

    /** Loads a profile's watchlist, Continue Watching and Trakt account. Cheap enough to do as you move along the picker. */
    fun activate(id: String) {
        if (id == currentId && activated) return
        activated = true
        currentId = id
        Library.load(appCtx, libraryName(id))
        Prefs.version.value++
        version.value++
        Trakt.syncNow()
    }
    private var activated = false

    /** Picked on Who's Watching: remembered for next time. */
    fun choose(id: String) {
        activate(id)
        sp.edit().putString("last", id).apply()
    }

    fun newId(): String = if (list.value.none { it.id == "p0" }) "p0" else "p" + System.currentTimeMillis().toString(36)

    fun save(p: Profile) {
        list.value = if (list.value.any { it.id == p.id }) list.value.map { if (it.id == p.id) p else it } else list.value + p
        saveList()
    }

    fun delete(id: String) {
        list.value = list.value.filterNot { it.id == id }
        saveList()
        appCtx.getSharedPreferences(libraryName(id), Context.MODE_PRIVATE).edit().clear().apply()
        Prefs.forgetTrakt(id)
        if (lastId == id) sp.edit().remove("last").apply()
    }

    fun traktUserOf(id: String): String? = Prefs.traktUserFor(id).takeIf { it.isNotBlank() && Prefs.traktAccessFor(id).isNotBlank() }

    private fun saveList() {
        sp.edit().putString("list", JSONArray(list.value.map { it.toJson() }).toString()).apply()
    }
}
