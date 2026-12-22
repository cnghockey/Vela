package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.RoadEventSources
import java.io.File

/**
 * The driver's own keys for the two agencies that give their road events only to people who signed
 * up: 511 Ontario and New York State. No key ships with the app. Each is kept in the app's
 * no-backup folder, so it goes into no device backup, and it is sent to its own agency only.
 */
object RoadFeedKeys {
    /** Whether a key is kept. The key itself is read only when a drive or a check needs it. */
    val ontario = mutableStateOf(false)
    val newYork = mutableStateOf(false)

    sealed interface Key {
        /** The source this key opens, or null when it cannot be one. */
        fun source(): RoadEventSources.Source?

        data class Ontario(val key: String) : Key {
            override fun source() = if (VALID.matches(key)) RoadEventSources.ontario(key) else null
        }

        data class NewYork(val name: String, val password: String) : Key {
            override fun source() =
                if (name.isBlank() || password.isBlank() || ':' in name || '\n' in name + password) null else RoadEventSources.newYork(name, password)
        }
    }

    /** What a developer key looks like. Anything else on the clipboard is not sent anywhere. */
    private val VALID = Regex("[A-Za-z0-9_-]{16,64}")

    fun init(context: Context) {
        ontario.value = file(context, ONTARIO).exists()
        newYork.value = file(context, NEW_YORK).exists()
    }

    /** Blocking: the keys kept, for the sources of a drive. */
    fun keys(context: Context): RoadEventSources.Keys {
        val ny = read(context, NEW_YORK)?.split('\n')
        return RoadEventSources.Keys(read(context, ONTARIO), ny?.getOrNull(0), ny?.getOrNull(1))
    }

    /** Blocking. */
    fun save(context: Context, key: Key) = when (key) {
        is Key.Ontario -> { file(context, ONTARIO).writeText(key.key); ontario.value = true }
        is Key.NewYork -> { file(context, NEW_YORK).writeText(key.name + "\n" + key.password); newYork.value = true }
    }

    fun removeOntario(context: Context) { file(context, ONTARIO).delete(); ontario.value = false }

    fun removeNewYork(context: Context) { file(context, NEW_YORK).delete(); newYork.value = false }

    private fun read(c: Context, name: String): String? = runCatching { file(c, name).takeIf { it.exists() }?.readText() }.getOrNull()
    private fun file(c: Context, name: String) = File(c.noBackupFilesDir, name)
    private const val ONTARIO = "road_feed_key_ontario"
    private const val NEW_YORK = "road_feed_key_new_york"
}
