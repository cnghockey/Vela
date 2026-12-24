package app.vela.core.data

import android.content.Context
import app.vela.core.model.LatLng
import app.vela.core.model.SavedPlace
import app.vela.core.model.ShortcutKind
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton

/** Persisted Home / Work shortcuts (each an optional [SavedPlace]), and the stand-ins that Google
 *  gets in their place ([HomeShield]). A stand-in is never dropped: a Home cleared and set again
 *  with a new one each time would be the middle of them all. */
@Singleton
class PlaceShortcutStore @Inject constructor(
    @ApplicationContext context: Context,
) : HomeShield.Store {
    private val prefs = context.getSharedPreferences("vela_shortcuts", Context.MODE_PRIVATE)

    // ignoreUnknownKeys: a newer build's extra field must not fail the decode here,
    // or the shortcut silently reads as unset (see PlaceListStore for the store rule).
    private val json = Json { ignoreUnknownKeys = true }

    fun get(kind: ShortcutKind): SavedPlace? =
        prefs.getString(kind.name, null)?.let {
            runCatching { json.decodeFromString<SavedPlace>(it) }.getOrNull()
        }

    /** Set (or clear, with null) the place for [kind]. */
    fun set(kind: ShortcutKind, place: SavedPlace?) {
        prefs.edit().apply {
            if (place == null) remove(kind.name) else putString(kind.name, json.encodeToString(place))
        }.apply()
    }

    override fun places(): List<LatLng> = ShortcutKind.entries.mapNotNull { get(it)?.location }

    override fun standIns(): List<HomeShield.StandIn> = runCatching {
        json.decodeFromString<List<List<Double>>>(prefs.getString(STAND_INS, null) ?: "[]")
            .map { (a, b, c, d) -> HomeShield.StandIn(LatLng(a, b), LatLng(c, d)) }
    }.getOrDefault(emptyList())

    override fun keep(all: List<HomeShield.StandIn>) =
        prefs.edit().putString(STAND_INS, json.encodeToString(all.map { listOf(it.place.lat, it.place.lng, it.at.lat, it.at.lng) })).apply()

    private companion object {
        const val STAND_INS = "stand_ins"
    }
}
