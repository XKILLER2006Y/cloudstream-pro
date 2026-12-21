@file:Suppress("DEPRECATION")

package com.lagradost.cloudstream3.ui.player

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.core.net.toUri
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.cronet.CronetDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.exoplayer.trackselection.TrackSelector
import com.lagradost.cloudstream3.AudioFile
import com.lagradost.cloudstream3.MainActivity.Companion.deleteFileOnExit
import com.lagradost.cloudstream3.USER_AGENT
import com.lagradost.cloudstream3.app
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.ui.settings.Globals.EMULATOR
import com.lagradost.cloudstream3.ui.settings.Globals.TV
import com.lagradost.cloudstream3.ui.settings.Globals.isLayout
import com.lagradost.cloudstream3.utils.ExtractorLink
import okhttp3.Interceptor
import org.chromium.net.CronetEngine
import java.io.File
import java.util.concurrent.Executors

/**
 * Shared Cronet engine lifecycle, Media3 DataSource/Cache factories, and track selector builders
 * extracted from [CS3IPlayer].
 */
@OptIn(UnstableApi::class)
internal object PlayerDataSourceFactory {
    private const val CRONET_TIMEOUT_MS = 30_000

    private val cronetLock = Any()
    private val cacheLock = Any()

    /** Single shared Cronet engine reused across sessions to save CPU, memory, and disk cache. */
    private var cronetEngine: CronetEngine? = null
    private var sharedCache: SimpleCache? = null
    private var sharedCacheSize: Long = -1L

    /** Unique monotonically increasing id to keep track of the last release call. */
    private val cronetReleasedId = java.util.concurrent.atomic.AtomicInteger(0)

    private val cronetExecutor by lazy { Executors.newCachedThreadPool() }

    fun releaseCronetEngine(hasActivePlayers: () -> Boolean) {
        val id = synchronized(cronetLock) {
            if (cronetEngine == null) return
            cronetReleasedId.incrementAndGet()
        }

        // Delayed release so reopening trailers/episodes avoids restarting Cronet.
        val posted = Handler(Looper.getMainLooper()).postDelayed({
            releaseCronetEngineInstantly(id, hasActivePlayers)
        }, 60_000)

        if (!posted) {
            releaseCronetEngineInstantly(id, hasActivePlayers)
        }
    }

    private fun releaseCronetEngineInstantly(
        id: Int,
        hasActivePlayers: () -> Boolean,
        retriesRemaining: Int = 2,
    ) {
        var shouldRetry = false
        synchronized(cronetLock) {
            if (!hasActivePlayers() && id == cronetReleasedId.get()) {
                try {
                    cronetEngine?.shutdown()
                    Log.d(TAG, "CronetEngine shutdown")
                    cronetEngine = null
                } catch (t: IllegalStateException) {
                    if (retriesRemaining > 0) {
                        shouldRetry = true
                    } else {
                        Log.d(TAG, "CronetEngine shutdown deferred until GC: ${t.message}")
                        cronetEngine = null
                    }
                } catch (t: Throwable) {
                    logError(t)
                    Log.d(TAG, "CronetEngine shutdown")
                    cronetEngine = null
                }
            }
        }
        if (shouldRetry) {
            val posted = Handler(Looper.getMainLooper()).postDelayed({
                releaseCronetEngineInstantly(id, hasActivePlayers, retriesRemaining - 1)
            }, 5_000)
            if (!posted) {
                synchronized(cronetLock) {
                    if (id == cronetReleasedId.get()) {
                        Log.d(TAG, "CronetEngine shutdown skipped: handler unavailable")
                        cronetEngine = null
                    }
                }
            }
        }
    }

    fun tryCreateEngine(context: Context, diskCacheSize: Long): CronetEngine? {
        // Android TV and Emulators (including x86/x86_64 hosts like BlueStacks spoofing phone models):
        // skip Cronet and fall back to OkHttp instead, since native Cronet can stall or fail on TV/emulators.
        val isX86Emulator = Build.SUPPORTED_ABIS.firstOrNull()?.startsWith("x86", ignoreCase = true) == true
        if (isLayout(TV or EMULATOR) || isX86Emulator) {
            return null
        }

        return synchronized(cronetLock) {
            cronetEngine?.let { return@synchronized it }

            try {
                val cacheDirectory = File(context.cacheDir, "CronetEngine")
                if (!cacheDirectory.exists()) {
                    cacheDirectory.mkdirs()
                }
                CronetEngine.Builder(context)
                    .enableBrotli(true)
                    .enableHttp2(true)
                    .enableQuic(false)
                    .setStoragePath(cacheDirectory.absolutePath)
                    .setLibraryLoader(null)
                    .enableHttpCache(CronetEngine.Builder.HTTP_CACHE_DISK, diskCacheSize)
                    .build().also { buildEngine ->
                        Log.d(TAG, "Created CronetEngine with cache at ${cacheDirectory.absolutePath}")
                        cronetEngine = buildEngine
                    }
            } catch (t: Throwable) {
                logError(t)
                null
            }
        }
    }

    fun createOnlineSource(
        headers: Map<String, String>?,
        interceptor: Interceptor?,
    ): HttpDataSource.Factory {
        val client = if (interceptor == null) {
            app.baseClient
        } else {
            app.baseClient.newBuilder()
                .addInterceptor(interceptor)
                .build()
        }
        val source = OkHttpDataSource.Factory(client).setUserAgent(USER_AGENT)
        if (!headers.isNullOrEmpty()) {
            source.setDefaultRequestProperties(headers)
        }
        return source
    }

    fun createVideoSource(
        link: ExtractorLink,
        engine: CronetEngine?,
        interceptor: Interceptor?,
    ): HttpDataSource.Factory {
        val userAgent = link.headers.entries.find {
            it.key.equals("User-Agent", ignoreCase = true)
        }?.value ?: USER_AGENT

        val source = if (interceptor == null) {
            if (engine == null) {
                Log.d(TAG, "Using DefaultHttpDataSource for ${PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)}")
                OkHttpDataSource.Factory(app.baseClient).setUserAgent(userAgent)
            } else {
                Log.d(TAG, "Using CronetDataSource for ${PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)}")
                CronetDataSource.Factory(engine, cronetExecutor)
                    .setUserAgent(userAgent)
                    .setConnectionTimeoutMs(CRONET_TIMEOUT_MS)
                    .setReadTimeoutMs(CRONET_TIMEOUT_MS)
                    .setResetTimeoutOnRedirects(true)
                    .setHandleSetCookieRequests(true)
            }
        } else {
            Log.d(TAG, "Using OkHttpDataSource for ${PlayerLogRedaction.describeLink(link.source, link.name, link.type.name)}")
            val client = app.baseClient.newBuilder()
                .addInterceptor(interceptor)
                .build()
            OkHttpDataSource.Factory(client).setUserAgent(userAgent)
        }

        val refererMap = if (link.referer.isBlank()) emptyMap() else mapOf("referer" to link.referer)
        val headers = refererMap + link.headers

        return source.apply {
            setDefaultRequestProperties(headers)
        }
    }

    fun createOfflineSource(context: Context): DataSource.Factory {
        return DefaultDataSource.Factory(
            context,
            DefaultHttpDataSource.Factory().setUserAgent(USER_AGENT)
        )
    }

    fun getCache(context: Context, cacheSize: Long): SimpleCache? {
        return synchronized(cacheLock) {
            if (cacheSize <= 0L) {
                releaseSharedCacheLocked()
                return@synchronized null
            }
            if (sharedCache != null && sharedCacheSize == cacheSize) {
                return@synchronized sharedCache
            }
            // The configured size changed (or caching was toggled): release the old cache
            // before opening a new one so the new size takes effect in this process.
            releaseSharedCacheLocked()
            try {
                val databaseProvider = StandaloneDatabaseProvider(context.applicationContext)
                SimpleCache(
                    File(context.cacheDir, "exoplayer").also { deleteFileOnExit(it) },
                    LeastRecentlyUsedCacheEvictor(cacheSize),
                    databaseProvider
                ).also {
                    sharedCache = it
                    sharedCacheSize = cacheSize
                }
            } catch (e: Exception) {
                logError(e)
                null
            }
        }
    }

    private fun releaseSharedCacheLocked() {
        sharedCache?.let { cache ->
            runCatching { cache.release() }.onFailure { logError(it) }
        }
        sharedCache = null
        sharedCacheSize = -1L
    }

    fun getMediaItemBuilder(mimeType: String): MediaItem.Builder {
        return MediaItem.Builder()
            // Replace needed for Android 6.0.0 https://github.com/google/ExoPlayer/issues/5983
            .setMimeType(mimeType)
    }

    fun getMediaItem(
        mimeType: String,
        uri: Uri,
        mediaMetadata: androidx.media3.common.MediaMetadata? = null,
    ): MediaItem {
        return getMediaItemBuilder(mimeType)
            .setUri(uri)
            .apply { if (mediaMetadata != null) setMediaMetadata(mediaMetadata) }
            .build()
    }

    fun getMediaItem(
        mimeType: String,
        url: String,
        mediaMetadata: androidx.media3.common.MediaMetadata? = null,
    ): MediaItem {
        return getMediaItemBuilder(mimeType)
            .setUri(SmartStreamCompatibility.sanitizeStreamUrl(url))
            .apply { if (mediaMetadata != null) setMediaMetadata(mediaMetadata) }
            .build()
    }

    fun getTrackSelector(
        context: Context,
        maxVideoHeight: Int?,
        enableTunneling: Boolean = false,
    ): TrackSelector {
        val trackSelector = DefaultTrackSelector(context)
        trackSelector.parameters = trackSelector.buildUponParameters()
            .setMaxVideoSize(Int.MAX_VALUE, maxVideoHeight ?: Int.MAX_VALUE)
            .setPreferredAudioLanguage(null)
            .setTunnelingEnabled(enableTunneling)
            .build()
        return trackSelector
    }

    fun createSubtitleSources(
        offlineSourceFactory: DataSource.Factory?,
        subHelper: PlayerSubtitleHelper,
        interceptor: Interceptor?,
    ): Pair<List<SingleSampleMediaSource>, List<SubtitleData>> {
        val activeSubtitles = ArrayList<SubtitleData>()
        val subSources = subHelper.getAllSubtitles().mapNotNull { sub ->
            if (sub.origin == SubtitleOrigin.EMBEDDED_IN_VIDEO) {
                return@mapNotNull null
            }
            val subConfig = MediaItem.SubtitleConfiguration.Builder(sub.getFixedUrl().toUri())
                .setMimeType(sub.mimeType)
                .setLanguage(PlayerSubtitleHelper.externalSubtitleLanguage(sub.name))
                .setId(sub.getId())
                .setSelectionFlags(0)
                .build()
            when (sub.origin) {
                SubtitleOrigin.DOWNLOADED_FILE -> {
                    if (offlineSourceFactory != null) {
                        activeSubtitles.add(sub)
                        SingleSampleMediaSource.Factory(offlineSourceFactory)
                            .createMediaSource(subConfig, androidx.media3.common.C.TIME_UNSET)
                    } else {
                        null
                    }
                }

                SubtitleOrigin.EMBEDDED_IN_VIDEO -> null

                SubtitleOrigin.URL -> {
                    val dataSourceFactory = createOnlineSource(sub.headers, interceptor)
                    activeSubtitles.add(sub)
                    SingleSampleMediaSource.Factory(dataSourceFactory)
                        .createMediaSource(subConfig, androidx.media3.common.C.TIME_UNSET)
                }
            }
        }
        return Pair(subSources, activeSubtitles)
    }

    fun createAudioSources(
        audioTracks: List<AudioFile>,
        interceptor: Interceptor?,
    ): List<MediaSource> {
        return audioTracks.mapNotNull { audio ->
            try {
                val mediaItem = getMediaItem(MimeTypes.AUDIO_UNKNOWN, audio.url)
                val dataSourceFactory = createOnlineSource(audio.headers, interceptor)
                DefaultMediaSourceFactory(dataSourceFactory).createMediaSource(mediaItem)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to create audio source for ${PlayerLogRedaction.redactUrl(audio.url)}: ${e.message}")
                null
            }
        }
    }
}
