package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * How far off the route, in minutes, a place found along it may be before the list hides it
 * ([app.vela.core.data.AlongRouteDetour.within]). 15 by default; [OFF] shows every place. Only
 * places the open router priced are cut: when it does not answer, the list stays whole.
 */
object MaxDetour {
    const val OFF = 0

    val OPTIONS = listOf(10, 15, 20, 30, OFF)

    val minutes = mutableStateOf(15)

    fun init(context: Context) {
        minutes.value = prefs(context).getInt(KEY, 15)
    }

    fun set(context: Context, value: Int) {
        minutes.value = value
        prefs(context).edit().putInt(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "max_detour_min"
}
