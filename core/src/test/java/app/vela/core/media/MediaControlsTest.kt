package app.vela.core.media

import android.media.session.PlaybackState
import app.vela.core.media.MediaControls.Session
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The media strip's rules ([MediaControls]): which player it follows and what it offers. */
class MediaControlsTest {

    private val playing = Session(PlaybackState.STATE_PLAYING, titled = true)
    private val paused = Session(PlaybackState.STATE_PAUSED, titled = true)
    private val stopped = Session(PlaybackState.STATE_STOPPED, titled = true)

    @Test
    fun aPlayingSessionWinsOverOneAndroidRanksHigher() {
        assertEquals(1, MediaControls.pick(listOf(paused, playing)))
    }

    @Test
    fun withNothingPlayingTheFirstTitledSessionStays() {
        // A paused player keeps the strip, so a tap resumes it, as the phone's own controls do.
        assertEquals(0, MediaControls.pick(listOf(paused, stopped)))
        assertEquals(0, MediaControls.pick(listOf(stopped)))
    }

    @Test
    fun aSessionWithNoTrackOrAFailedOneIsNotShown() {
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_PLAYING, titled = false))))
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_ERROR, titled = true))))
        assertNull(MediaControls.pick(listOf(Session(PlaybackState.STATE_NONE, titled = true))))
        assertNull(MediaControls.pick(emptyList()))
        assertEquals(1, MediaControls.pick(listOf(Session(PlaybackState.STATE_ERROR, titled = true), paused)))
    }

    @Test
    fun bufferingAndSkippingCountAsPlaying() {
        // Between two tracks the button keeps showing Pause instead of flicking to Play.
        assertTrue(MediaControls.isPlaying(PlaybackState.STATE_BUFFERING))
        assertTrue(MediaControls.isPlaying(PlaybackState.STATE_SKIPPING_TO_NEXT))
        assertFalse(MediaControls.isPlaying(PlaybackState.STATE_PAUSED))
        assertFalse(MediaControls.isPlaying(PlaybackState.STATE_STOPPED))
    }

    @Test
    fun eachButtonNeedsItsAction() {
        val all = MediaControls.buttons(
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SET_PLAYBACK_SPEED,
        )
        assertEquals(MediaControls.Buttons(previous = true, next = true, speed = true), all)
        // A player that takes no speed change, the usual music app: no speed button.
        val music = MediaControls.buttons(
            PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SKIP_TO_NEXT,
        )
        assertEquals(MediaControls.Buttons(previous = true, next = true, speed = false), music)
        assertEquals(MediaControls.Buttons(previous = false, next = false, speed = false), MediaControls.buttons(0L))
        // The 30-second buttons need a player that takes a jump to a position.
        assertTrue(MediaControls.buttons(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_SEEK_TO).seek)
        assertFalse(MediaControls.buttons(PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_FAST_FORWARD).seek)
    }

    @Test
    fun aJumpCountsTheTimePlayedSinceThePlayerLastSaidWhereItWas() {
        // Reported at 60 s, 4 s ago, playing at 1.5x: the track is at 66 s now.
        assertEquals(96_000L, MediaControls.jumpTarget(60_000, 10_000, 14_000, 1.5f, true, 0, 30_000))
        assertEquals(36_000L, MediaControls.jumpTarget(60_000, 10_000, 14_000, 1.5f, true, 0, -30_000))
        // Paused, the reported position is where it is.
        assertEquals(90_000L, MediaControls.jumpTarget(60_000, 10_000, 14_000, 1.5f, false, 0, 30_000))
    }

    @Test
    fun aJumpStaysInsideTheTrackAndNeedsAPosition() {
        assertEquals(0L, MediaControls.jumpTarget(12_000, 10_000, 10_000, 1f, false, 300_000, -30_000))
        assertEquals(300_000L, MediaControls.jumpTarget(290_000, 10_000, 10_000, 1f, false, 300_000, 30_000))
        // No duration (a stream): only the start bounds it.
        assertEquals(320_000L, MediaControls.jumpTarget(290_000, 10_000, 10_000, 1f, false, 0, 30_000))
        assertNull(MediaControls.jumpTarget(PlaybackState.PLAYBACK_POSITION_UNKNOWN, 10_000, 10_000, 1f, false, 0, 30_000))
    }

    @Test
    fun theSpeedButtonStepsUpAndWrapsToNormal() {
        assertEquals(1.25f, MediaControls.nextSpeed(1f), 0f)
        assertEquals(1.5f, MediaControls.nextSpeed(1.25f), 0f)
        assertEquals(2f, MediaControls.nextSpeed(1.75f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(2f), 0f)
        // A speed set in the player itself goes to the step above it.
        assertEquals(1.75f, MediaControls.nextSpeed(1.65f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(3f), 0f)
        assertEquals(1f, MediaControls.nextSpeed(0.8f), 0f)
    }
}
