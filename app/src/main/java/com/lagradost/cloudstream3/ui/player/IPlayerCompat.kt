package com.lagradost.cloudstream3.ui.player

import java.lang.reflect.Method
import kotlin.jvm.functions.Function1

/**
 * Binary compatibility bridge for third-party [IPlayer] implementations (for
 * example player wrapper modules) compiled against older CloudStream builds.
 *
 * The JVM throws [AbstractMethodError] when an interface method is added or its
 * parameter list changes and an implementation built against the old interface
 * is invoked. The delegated methods on [IPlayer] keep [java.lang.reflect.Method]
 * lookups small and reflection failures are treated as a no-op so a legacy
 * implementation can never take down the main thread.
 */
internal object IPlayerCompat {
    private fun legacyMethod(
        receiver: Any,
        name: String,
        vararg parameterTypes: Class<*>,
    ): Method? {
        return runCatching {
            receiver.javaClass.getMethod(name, *parameterTypes)
        }.getOrNull()?.takeIf { it.declaringClass != IPlayer::class.java }
    }

    private fun invoke(receiver: Any, method: Method?, vararg args: Any?): Boolean {
        if (method == null) return false
        return runCatching {
            method.invoke(receiver, *args)
            true
        }.getOrDefault(false)
    }

    fun setPreferredAudioTrack(
        receiver: Any,
        trackLanguage: String?,
        id: String?,
        formatIndex: Int?,
    ): Boolean {
        val stringClass = String::class.java
        val integerClass = Int::class.javaObjectType

        // Prefer the richest legacy overload so format/group selection still works.
        legacyMethod(receiver, "setPreferredAudioTrack", stringClass, stringClass, integerClass)
            ?.let { return invoke(receiver, it, trackLanguage, id, formatIndex) }
        legacyMethod(receiver, "setPreferredAudioTrack", stringClass, stringClass)
            ?.let { return invoke(receiver, it, trackLanguage, id) }
        legacyMethod(receiver, "setPreferredAudioTrack", stringClass)
            ?.let { return invoke(receiver, it, trackLanguage) }
        return false
    }

    fun setMaxVideoSize(receiver: Any, width: Int, height: Int): Boolean {
        val intClass = Int::class.javaPrimitiveType ?: return false
        val method = legacyMethod(receiver, "setMaxVideoSize", intClass, intClass)
        return invoke(receiver, method, width, height)
    }

    fun seekTime(receiver: Any, time: Long): Boolean {
        val longClass = Long::class.javaPrimitiveType ?: return false
        return invoke(receiver, legacyMethod(receiver, "seekTime", longClass), time)
    }

    fun seekTo(receiver: Any, time: Long): Boolean {
        val longClass = Long::class.javaPrimitiveType ?: return false
        return invoke(receiver, legacyMethod(receiver, "seekTo", longClass), time)
    }

    fun handleEvent(receiver: Any, event: CSPlayerEvent): Boolean {
        return invoke(receiver, legacyMethod(receiver, "handleEvent", CSPlayerEvent::class.java), event)
    }

    fun initCallbacks(receiver: Any, eventHandler: (PlayerEvent) -> Unit): Boolean {
        return invoke(receiver, legacyMethod(receiver, "initCallbacks", Function1::class.java), eventHandler)
    }
}
