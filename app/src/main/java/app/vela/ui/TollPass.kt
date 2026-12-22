package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * The E-ZPass the driver has: a key of the toll file's `pass_bands` ([app.vela.core.data.Tolls]),
 * or none of them. New York's toll roads price a car by the state its pass comes from, and charge
 * a pass from another state the price of a car with no pass, so those two are one choice.
 */
object TollPass {
    const val NONE = ""
    const val NEW_YORK = "ny"
    const val NEW_JERSEY = "nj"
    val OPTIONS = listOf(NONE, NEW_YORK, NEW_JERSEY)

    val held = mutableStateOf(NONE)

    fun init(context: Context) {
        held.value = prefs(context).getString(KEY, NONE).takeIf { it in OPTIONS } ?: NONE
    }

    fun set(context: Context, value: String) {
        held.value = value
        prefs(context).edit().putString(KEY, value).apply()
    }

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "toll_ezpass"
}
