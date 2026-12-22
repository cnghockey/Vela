package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * The E-ZPass the driver has: a key of the toll file's `pass_bands` ([app.vela.core.data.Tolls]),
 * [OTHER] for one from another state, [NONE], or null until the driver has said. New York's toll
 * roads price a car by the state its pass comes from, and charge a pass from another state the price
 * of a car with no pass. The route chooser asks the first time a route needs the answer
 * ([app.vela.ui.place.TollQuestionGate]).
 */
object TollPass {
    const val NONE = "none"
    const val NEW_YORK = "ny"
    const val NEW_JERSEY = "nj"
    const val OTHER = "other"
    val OPTIONS = listOf(NONE, NEW_YORK, NEW_JERSEY, OTHER)

    val held = mutableStateOf<String?>(null)

    fun init(context: Context) {
        held.value = prefs(context).getString(KEY, null).takeIf { it in OPTIONS }
    }

    fun set(context: Context, value: String) {
        held.value = value
        prefs(context).edit().putString(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "toll_ezpass"
}
