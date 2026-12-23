package app.vela.media

import android.app.Activity
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.notification.NotificationListenerService
import androidx.compose.runtime.mutableStateOf
import androidx.core.app.NotificationManagerCompat
import app.vela.core.diag.TripLines
import app.vela.core.media.MediaControls
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The drive's media strip (SPEC 10.2, Drive chrome): what another app is playing, read from the
 * media sessions the phone's own media controls show, and the buttons that drive it. Settings >
 * Navigation > "Media controls during a drive", off by default. Android hands an app the media
 * sessions only while it holds notification access, which [MediaListener] is there to receive;
 * Vela reads no notification.
 */
object NowPlaying {
    val on = mutableStateOf(false)

    /** "30-second jumps": the side buttons go 30 seconds back and forward in place of the
     *  previous and next track, where the player takes a jump. Off by default. */
    val jumps = mutableStateOf(false)

    /** What the strip shows: null hides it. Set on the main thread. */
    data class Track(
        val title: String,
        val subtitle: String?,
        val art: Bitmap?,
        val playing: Boolean,
        val buttons: MediaControls.Buttons,
        val speed: Float,
    )

    private val _track = MutableStateFlow<Track?>(null)
    val track: StateFlow<Track?> = _track

    private const val KEY = "media_controls"
    private const val KEY_JUMPS = "media_controls_jumps"
    private const val OPEN_CHECK_MS = 1_500L
    private val main = Handler(Looper.getMainLooper())
    private var manager: MediaSessionManager? = null
    private var component: ComponentName? = null
    private var controllers: List<MediaController> = emptyList()
    private var current: MediaController? = null

    private val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { follow(it.orEmpty()) }

    private val changed = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
        override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
        override fun onSessionDestroyed() = follow(sessions())
    }

    fun init(context: Context) {
        on.value = prefs(context).getBoolean(KEY, false)
        jumps.value = prefs(context).getBoolean(KEY_JUMPS, false)
        refresh(context)
    }

    fun setJumps(context: Context, value: Boolean) {
        jumps.value = value
        prefs(context).edit().putBoolean(KEY_JUMPS, value).apply()
    }

    fun set(context: Context, value: Boolean) {
        on.value = value
        prefs(context).edit().putBoolean(KEY, value).apply()
        // The listener unbinds itself while the strip is off; ask Android to bind it again.
        if (value && hasAccess(context)) runCatching { NotificationListenerService.requestRebind(listener(context)) }
        refresh(context)
    }

    /** Whether the switch was ever set, on or off. */
    fun chosen(context: Context): Boolean = prefs(context).contains(KEY)

    /** Whether the user gave Vela notification access (Android's settings, not Vela's). */
    fun hasAccess(context: Context): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    /** Opens Android's notification access page: Vela's own row where the phone has one, else
     *  the list (some phones have no page for one app). */
    fun openAccessSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= 30) {
            val one = Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
                .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, listener(context).flattenToString())
            if (runCatching { context.startActivity(one) }.isSuccess) return
        }
        runCatching { context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }
    }

    /** Follows the sessions while the switch is on and access is given, and lets go otherwise.
     *  Called at start, on the switch, and when the listener connects or disconnects. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        main.post { if (on.value && hasAccess(app)) attach(app) else detach() }
    }

    fun playPause() {
        val c = current ?: return
        if (MediaControls.isPlaying(c.playbackState?.state ?: PlaybackState.STATE_NONE)) c.transportControls.pause()
        else c.transportControls.play()
    }

    fun skipNext() { current?.transportControls?.skipToNext() }

    fun skipPrevious() { current?.transportControls?.skipToPrevious() }

    /** Jumps [deltaMs] from where the track is now, inside the track (`MediaControls.jumpTarget`). */
    fun jump(deltaMs: Long) {
        val c = current ?: return
        val st = c.playbackState ?: return
        val target = MediaControls.jumpTarget(
            positionMs = st.position,
            updatedAtMs = st.lastPositionUpdateTime,
            nowMs = SystemClock.elapsedRealtime(),
            speed = st.playbackSpeed,
            playing = st.state == PlaybackState.STATE_PLAYING,
            durationMs = c.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L,
            deltaMs = deltaMs,
        ) ?: return
        c.transportControls.seekTo(target)
    }

    fun nextSpeed() {
        val c = current ?: return
        c.transportControls.setPlaybackSpeed(MediaControls.nextSpeed(c.playbackState?.playbackSpeed ?: 1f))
    }

    /**
     * Opens the player's own screen, as a tap on the phone's media controls does: the screen its
     * session names, else its app's start screen. Android can take the first and show nothing, so
     * when Vela is still in front [OPEN_CHECK_MS] later the app is started too. Each step is noted
     * in the recorded drive, without the player's name: a tap that opened nothing (a drive of
     * 2026-12-22) left no trace of why.
     */
    fun open(context: Context) {
        val c = current ?: return note("tap, no player")
        if (!sendSession(context, c)) return startApp(context, c.packageName)
        note("tap, the player's screen asked for")
        main.postDelayed({
            if (inFront(context)) startApp(context, c.packageName, "nothing opened, ")
        }, OPEN_CHECK_MS)
    }

    /** Sends the session's own screen; false when it names none or it has been taken back. */
    @Suppress("DEPRECATION") // MODE_BACKGROUND_ACTIVITY_START_ALLOWED, for Android 14 and 15
    private fun sendSession(context: Context, c: MediaController): Boolean {
        val pi = c.sessionActivity ?: return false
        // From Android 14 a pending intent another app made starts its screen only when the
        // visible app that sends it says so.
        val options = if (Build.VERSION.SDK_INT >= 34) {
            ActivityOptions.makeBasic().setPendingIntentBackgroundActivityStartMode(
                if (Build.VERSION.SDK_INT >= 36) ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE
                else ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED,
            ).toBundle()
        } else null
        return runCatching { pi.send(context, 0, null, null, null, null, options) }.isSuccess
    }

    private fun startApp(context: Context, pkg: String, before: String = "tap, ") {
        val start = context.packageManager.getLaunchIntentForPackage(pkg)
            ?: return note("${before}the player's app shows no start screen")
        val failed = runCatching { context.startActivity(start.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.exceptionOrNull()
        note(before + (failed?.let { "the player's app refused: ${it.javaClass.simpleName}" } ?: "the player's app started"))
        if (failed == null) main.postDelayed({ if (inFront(context)) note("the player's app did not come up") }, OPEN_CHECK_MS)
    }

    /** Whether Vela's own screen still has the focus: false behind the player and in the small window. */
    private fun inFront(context: Context): Boolean {
        var c: Context? = context
        while (c is ContextWrapper && c !is Activity) c = c.baseContext
        return (c as? Activity)?.hasWindowFocus() == true
    }

    private fun note(what: String) = TripLines.add("K", "media strip: $what")

    private fun attach(app: Context) {
        if (manager != null) return
        val m = app.getSystemService(MediaSessionManager::class.java) ?: return
        val c = listener(app)
        try {
            m.addOnActiveSessionsChangedListener(sessionsChanged, c, main)
            manager = m
            component = c
            follow(sessions())
        } catch (_: SecurityException) {
            // Access was taken back between the check and the call.
            detach()
        }
    }

    private fun detach() {
        manager?.removeOnActiveSessionsChangedListener(sessionsChanged)
        manager = null
        component = null
        follow(emptyList())
    }

    private fun sessions(): List<MediaController> {
        val m = manager ?: return emptyList()
        return runCatching { m.getActiveSessions(component) }.getOrDefault(emptyList())
    }

    /** Listens to every active session, so a player that starts takes over from a paused one. */
    private fun follow(list: List<MediaController>) {
        controllers.forEach { it.unregisterCallback(changed) }
        controllers = list
        list.forEach { it.registerCallback(changed, main) }
        publish()
    }

    private fun publish() {
        val i = MediaControls.pick(
            controllers.map { MediaControls.Session(it.playbackState?.state ?: PlaybackState.STATE_NONE, title(it.metadata) != null) },
        )
        val c = i?.let { controllers[it] }
        current = c
        _track.value = c?.let { track(it) }
    }

    private fun track(c: MediaController): Track {
        val md = c.metadata
        val st = c.playbackState
        return Track(
            title = title(md).orEmpty(),
            subtitle = md?.text(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE)
                ?: md?.text(MediaMetadata.METADATA_KEY_ARTIST)
                ?: md?.text(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
            art = md?.getBitmap(MediaMetadata.METADATA_KEY_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
                ?: md?.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON),
            playing = MediaControls.isPlaying(st?.state ?: PlaybackState.STATE_NONE),
            buttons = MediaControls.buttons(st?.actions ?: 0L),
            speed = st?.playbackSpeed?.takeIf { it > 0f } ?: 1f,
        )
    }

    private fun title(md: MediaMetadata?): String? =
        md?.text(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: md?.text(MediaMetadata.METADATA_KEY_TITLE)

    private fun MediaMetadata.text(key: String): String? = getText(key)?.toString()?.trim()?.takeIf { it.isNotEmpty() }

    private fun listener(context: Context) = ComponentName(context, MediaListener::class.java)

    private fun prefs(c: Context) = c.getSharedPreferences("vela_settings", Context.MODE_PRIVATE)
}
