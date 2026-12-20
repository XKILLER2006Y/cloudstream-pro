package com.lagradost.cloudstream3.ui.player

import kotlin.jvm.functions.Function1
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the StreamBoost-style legacy IPlayer crash:
 * AbstractMethodError on setPreferredAudioTrack(String, String, Integer, Integer).
 */
class IPlayerCompatTest {
    private class LegacyThreeArgPlayer {
        var language: String? = null
        var id: String? = null
        var formatIndex: Int? = null

        fun setPreferredAudioTrack(
            trackLanguage: String?,
            id: String? = null,
            formatIndex: Int? = null,
        ) {
            this.language = trackLanguage
            this.id = id
            this.formatIndex = formatIndex
        }
    }

    private class LegacyTwoArgPlayer {
        var language: String? = null
        var id: String? = null

        fun setPreferredAudioTrack(trackLanguage: String?, id: String? = null) {
            this.language = trackLanguage
            this.id = id
        }
    }

    private class LegacyOneArgPlayer {
        var language: String? = null

        fun setPreferredAudioTrack(trackLanguage: String?) {
            this.language = trackLanguage
        }
    }

    private class LegacyOtherPlayer {
        var maxWidth: Int? = null
        var maxHeight: Int? = null
        var seekedToTime: Long? = null
        var seekedByTime: Long? = null
        var handledEvent: CSPlayerEvent? = null
        var callbacksAttached = false

        fun setMaxVideoSize(width: Int, height: Int) {
            maxWidth = width
            maxHeight = height
        }

        fun seekTime(time: Long) {
            seekedByTime = time
        }

        fun seekTo(time: Long) {
            seekedToTime = time
        }

        fun handleEvent(event: CSPlayerEvent) {
            handledEvent = event
        }

        fun initCallbacks(eventHandler: (PlayerEvent) -> Unit) {
            callbacksAttached = eventHandler is Function1<*, *>
        }
    }

    private class ThrowingLegacyPlayer {
        fun setPreferredAudioTrack(trackLanguage: String?, id: String? = null, formatIndex: Int? = null): Nothing {
            throw IllegalStateException("legacy failure")
        }
    }

    @Test
    fun `legacy three argument implementation receives full audio selection`() {
        val legacy = LegacyThreeArgPlayer()

        val handled = IPlayerCompat.setPreferredAudioTrack(legacy, "jpn", "track-7", 2)

        assertTrue(handled)
        assertEquals("jpn", legacy.language)
        assertEquals("track-7", legacy.id)
        assertEquals(2, legacy.formatIndex)
    }

    @Test
    fun `legacy two and one argument implementations remain selectable`() {
        val twoArg = LegacyTwoArgPlayer()
        assertTrue(IPlayerCompat.setPreferredAudioTrack(twoArg, "eng", "track-2", 1))
        assertEquals("eng", twoArg.language)
        assertEquals("track-2", twoArg.id)

        val oneArg = LegacyOneArgPlayer()
        assertTrue(IPlayerCompat.setPreferredAudioTrack(oneArg, "hin", "track-1", 0))
        assertEquals("hin", oneArg.language)
    }

    @Test
    fun `legacy failures and missing methods never escape the bridge`() {
        assertFalse(IPlayerCompat.setPreferredAudioTrack(LegacyOtherPlayer(), "eng", "id", 0))
        assertFalse(IPlayerCompat.setPreferredAudioTrack(ThrowingLegacyPlayer(), "eng", "id", 0))
    }

    @Test
    fun `other evolved interface methods forward to legacy overloads`() {
        val legacy = LegacyOtherPlayer()

        assertTrue(IPlayerCompat.setMaxVideoSize(legacy, 1920, 1080))
        assertEquals(1920, legacy.maxWidth)
        assertEquals(1080, legacy.maxHeight)

        assertTrue(IPlayerCompat.seekTime(legacy, -5000L))
        assertEquals(-5000L, legacy.seekedByTime)

        assertTrue(IPlayerCompat.seekTo(legacy, 42_000L))
        assertEquals(42_000L, legacy.seekedToTime)

        assertTrue(IPlayerCompat.handleEvent(legacy, CSPlayerEvent.Pause))
        assertEquals(CSPlayerEvent.Pause, legacy.handledEvent)

        assertTrue(IPlayerCompat.initCallbacks(legacy) {})
        assertTrue(legacy.callbacksAttached)
    }

    @Test
    fun `interface provides JVM default methods and legacy descriptors`() {
        val fourArg = IPlayer::class.java.getMethod(
            "setPreferredAudioTrack",
            String::class.java,
            String::class.java,
            Int::class.javaObjectType,
            Int::class.javaObjectType,
        )
        assertTrue(fourArg.isDefault)

        val threeArg = IPlayer::class.java.getMethod(
            "setPreferredAudioTrack",
            String::class.java,
            String::class.java,
            Int::class.javaObjectType,
        )
        assertTrue(threeArg.isDefault)

        listOf(
            IPlayer::class.java.getMethod(
                "setMaxVideoSize",
                Int::class.javaPrimitiveType!!,
                Int::class.javaPrimitiveType!!,
                String::class.java,
            ),
            IPlayer::class.java.getMethod("seekTime", Long::class.javaPrimitiveType!!, PlayerEventSource::class.java),
            IPlayer::class.java.getMethod("seekTo", Long::class.javaPrimitiveType!!, PlayerEventSource::class.java),
            IPlayer::class.java.getMethod("handleEvent", CSPlayerEvent::class.java, PlayerEventSource::class.java),
            IPlayer::class.java.getMethod("initCallbacks", Function1::class.java, List::class.java),
        ).forEach { assertTrue("${it.name} must be a JVM default method", it.isDefault) }

        val defaultImpls = Class.forName("${IPlayer::class.java.name}\$DefaultImpls")
        assertNotNull(
            defaultImpls.getMethod(
                "setPreferredAudioTrack\$default",
                IPlayer::class.java,
                String::class.java,
                String::class.java,
                Int::class.javaObjectType,
                Int::class.javaPrimitiveType!!,
                Any::class.java,
            )
        )
    }

    @Test
    fun `audio track keeps the legacy six argument constructor`() {
        val legacyConstructor = AudioTrack::class.java.getConstructor(
            String::class.java,
            String::class.java,
            String::class.java,
            String::class.java,
            Int::class.javaObjectType,
            Int::class.javaObjectType,
        )
        val track = legacyConstructor.newInstance("id", "English", "en", "audio/mp4", 2, 0) as AudioTrack
        assertEquals(null, track.groupIndex)
    }
}
