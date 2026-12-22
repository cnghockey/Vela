package app.vela.ui

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import app.vela.core.data.RoadEventSources
import java.io.File

/**
 * The driver's own access to New York State's road works, which its DOT gives only to people who
 * asked. None ships with the app. It is kept in the app's no-backup folder, so it goes into no
 * device backup, and it is sent to that agency only.
 */
object RoadFeedKeys {
    /** Whether one is kept. The name and the password are read only when a drive needs them. */
    val newYork = mutableStateOf(false)

    fun init(context: Context) {
        newYork.value = file(context).exists()
        // 0.5.50014 kept a key for Ontario, whose events now come from a shared copy.
        File(context.noBackupFilesDir, "road_feed_key_ontario").delete()
    }

    /** The source [name] and [password] open, or null when they cannot be a login. */
    fun source(name: String, password: String): RoadEventSources.Source? =
        if (name.isBlank() || password.isBlank() || ':' in name || '\n' in name + password) null else RoadEventSources.newYork(name, password)

    /** Blocking: the source of the login kept, for a drive. */
    fun kept(context: Context): RoadEventSources.Source? =
        runCatching { file(context).takeIf { it.exists() }?.readText()?.split('\n') }.getOrNull()?.takeIf { it.size == 2 }?.let { source(it[0], it[1]) }

    /** Blocking. */
    fun save(context: Context, name: String, password: String) { file(context).writeText(name + "\n" + password); newYork.value = true }

    fun remove(context: Context) { file(context).delete(); newYork.value = false }

    private fun file(c: Context) = File(c.noBackupFilesDir, "road_feed_key_new_york")
}
