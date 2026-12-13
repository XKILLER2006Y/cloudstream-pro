package com.lagradost.cloudstream3.ui.player

import android.content.Intent
import com.lagradost.cloudstream3.actions.temp.CloudStreamPackage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OfflinePlaybackExtrasTest {

    @Test
    fun longPositionExtraIsRead() {
        val intent = Intent().putExtra(CloudStreamPackage.POSITION_EXTRA, 123_456L)
        assertEquals(
            123_456L,
            OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.POSITION_EXTRA)
        )
    }

    @Test
    fun intPositionExtraIsAccepted() {
        val intent = Intent().putExtra(CloudStreamPackage.POSITION_EXTRA_ALT, 42)
        assertEquals(
            42L,
            OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.POSITION_EXTRA_ALT)
        )
    }

    @Test
    fun missingExtraIsNull() {
        assertNull(OfflinePlaybackHelper.getLongExtra(Intent(), CloudStreamPackage.POSITION_EXTRA))
    }

    @Test
    fun positionFallsBackToThirdPartyKey() {
        val intent = Intent().putExtra(CloudStreamPackage.POSITION_EXTRA_ALT, 7_000L)
        val pos = OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.POSITION_EXTRA)
            ?: OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.POSITION_EXTRA_ALT)
        assertEquals(7_000L, pos)
    }

    @Test
    fun durationFallsBackToThirdPartyKey() {
        val intent = Intent().putExtra(CloudStreamPackage.DURATION_EXTRA_ALT, 9_999L)
        val dur = OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.DURATION_EXTRA)
            ?: OfflinePlaybackHelper.getLongExtra(intent, CloudStreamPackage.DURATION_EXTRA_ALT)
        assertEquals(9_999L, dur)
    }

    @Test
    fun intentContractKeysStayStable() {
        assertEquals("pos", CloudStreamPackage.POSITION_EXTRA)
        assertEquals("dur", CloudStreamPackage.DURATION_EXTRA)
        assertEquals("position", CloudStreamPackage.POSITION_EXTRA_ALT)
        assertEquals("duration", CloudStreamPackage.DURATION_EXTRA_ALT)
        assertEquals("links", CloudStreamPackage.LINKS_EXTRA)
        assertEquals("subs", CloudStreamPackage.SUBTITLE_EXTRA)
        assertEquals("id", CloudStreamPackage.ID_EXTRA)
    }
}
