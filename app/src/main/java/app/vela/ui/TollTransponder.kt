package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf

/**
 * The toll roads the driver has a transponder for, by the road's id in the toll file
 * ([app.vela.core.data.Tolls]). Each operator has its own, so one road's answer says nothing about
 * another. Without one, a toll shown on a route has the fee a vehicle with no transponder is billed
 * for the crossing or the trip. The route chooser asks the first time a route needs the answer
 * ([app.vela.ui.place.TollQuestionGate]).
 */
object TollTransponder {
    private val answers = mutableStateOf<Map<String, Boolean>>(emptyMap())

    /** Whether the driver has one for the road [id], or null when they have not said. */
    fun has(id: String): Boolean? = answers.value[id]

    fun init(context: Context) {
        val all = prefs(context).all
        // One switch for every road, in the versions before this one. Only its yes is an answer.
        val before = if (all[KEY] == true) ROADS.associateWith { true } else emptyMap()
        answers.value = before + all.filterKeys { it.startsWith("${KEY}_") }
            .mapNotNull { (k, v) -> (v as? Boolean)?.let { k.removePrefix("${KEY}_") to it } }
    }

    fun set(context: Context, id: String, value: Boolean) {
        answers.value = answers.value + (id to value)
        prefs(context).edit().putBoolean("${KEY}_$id", value).apply()
    }

    /** The roads that bill a fee to a vehicle with no transponder, with the names on their signs. */
    val NAMES = mapOf("a25" to "A-25", "407etr" to "407 ETR")
    private val ROADS = NAMES.keys

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
    private const val KEY = "toll_transponder"
}
