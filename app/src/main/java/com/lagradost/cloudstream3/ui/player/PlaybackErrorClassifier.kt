package com.lagradost.cloudstream3.ui.player

import androidx.media3.common.PlaybackException

/**
 * Device-side playback failures (decoder, audio sink, DRM) are not the provider's fault. They
 * must not mark the mirror dead or penalize provider health.
 */
internal object PlaybackErrorClassifier {
    // Media3 error code ranges: 4xxx renderer/decoder, 5xxx audio sink, 6xxx DRM.
    private val DECODER_AND_AUDIO_CODES = 4000..5999
    private val DRM_CODES = 6000..6999
    private val DEVICE_CAUSE_TOKENS = listOf("drm", "mediacodec", "decoder", "audiotrack", "audiosink")

    fun isDeviceSideErrorCode(errorCode: Int, causeClassName: String? = null): Boolean {
        if (errorCode in DECODER_AND_AUDIO_CODES || errorCode in DRM_CODES) return true
        val cause = causeClassName.orEmpty().lowercase()
        return DEVICE_CAUSE_TOKENS.any { cause.contains(it) }
    }

    fun isDeviceSideError(exception: Throwable): Boolean {
        val playback = exception as? PlaybackException ?: return false
        return isDeviceSideErrorCode(playback.errorCode, playback.cause?.javaClass?.name)
    }
}
