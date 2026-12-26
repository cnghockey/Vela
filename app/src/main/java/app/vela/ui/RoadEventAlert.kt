package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.vector.ImageVector
import app.vela.core.data.RoadEventKind
import app.vela.ui.icons.Sym

/**
 * Whether work zones, closures and photo radar sites on the route are announced while navigating
 * in Quebec, from the transport ministry's open data ([app.vela.core.data.QuebecRoadEvents]).
 * Both ask the ministry only when a route enters Quebec, and never send a position.
 *
 * [works] covers work zones, closures and lane restrictions. On by default, like the bridge
 * openings: it is a plain road notice. [radar] covers the photo radar sites. Off by default, like
 * the speed cameras: the audience that wants radar warnings opts in. The card and the spoken line
 * follow the spoken-directions setting like every other prompt.
 */
object RoadEventAlert {
    val works = mutableStateOf(true)
    val radar = mutableStateOf(false)

    /** The picture on the card, the same as for a driver's report of the same thing
     *  ([RoadReport.icon]). */
    fun icon(kind: RoadEventKind): ImageVector = when (kind) {
        RoadEventKind.PHOTO_RADAR -> Sym.SpeedCamera
        RoadEventKind.WORK -> Sym.Construction
        RoadEventKind.CLOSURE -> Sym.DoNotDisturbOn
        RoadEventKind.RESTRICTION, RoadEventKind.INCIDENT -> Sym.Warning
    }

    fun init(context: Context) {
        val p = prefs(context)
        works.value = p.getBoolean(KEY_WORKS, true)
        radar.value = p.getBoolean(KEY_RADAR, false)
    }

    fun setWorks(context: Context, value: Boolean) {
        works.value = value
        prefs(context).edit().putBoolean(KEY_WORKS, value).apply()
    }

    fun setRadar(context: Context, value: Boolean) {
        radar.value = value
        prefs(context).edit().putBoolean(KEY_RADAR, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY_WORKS = "road_event_works"
    private const val KEY_RADAR = "road_event_radar"
}
