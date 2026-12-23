package com.lagradost.cloudstream3.utils

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import com.lagradost.cloudstream3.CloudStreamApp
import com.lagradost.cloudstream3.CloudStreamApp.Companion.getKeyClass
import com.lagradost.cloudstream3.CloudStreamApp.Companion.removeKeyForResult
import com.lagradost.cloudstream3.CloudStreamApp.Companion.setKeyClassForResult
import com.lagradost.cloudstream3.cloudsync.CloudSyncLocalWriteLock
import com.lagradost.cloudstream3.mvvm.logError
import com.lagradost.cloudstream3.utils.AppUtils.parseJson
import com.lagradost.cloudstream3.utils.AppUtils.toJsonLiteral
import kotlin.reflect.KClass
import kotlin.reflect.KProperty

/** Used to display metadata about downloads and resume watching */
const val DOWNLOAD_HEADER_CACHE = "download_header_cache"
const val DOWNLOAD_HEADER_CACHE_BACKUP = "BACKUP_download_header_cache"

//const val WATCH_HEADER_CACHE = "watch_header_cache"
const val DOWNLOAD_EPISODE_CACHE = "download_episode_cache"
const val DOWNLOAD_EPISODE_CACHE_BACKUP = "BACKUP_download_episode_cache"
const val VIDEO_PLAYER_BRIGHTNESS = "video_player_alpha_key"
const val USER_SELECTED_HOMEPAGE_API = "home_api_used"
const val USER_PROVIDER_API = "user_custom_sites"
const val PREFERENCES_NAME = "rebuild_preference"

// TODO degelgate by value for get & set

class PreferenceDelegate<T : Any> internal constructor(
    val key: String,
    val default: T,
    private val load: (String) -> T?,
    private val store: (String, T?) -> Boolean,
) {
    constructor(key: String, default: T) : this(
        key = key,
        default = default,
        load = { path -> CloudStreamApp.getKeyClass(path, default::class.java) },
        store = { path, value ->
            if (value == null) CloudStreamApp.removeKeyForResult(path)
            else CloudStreamApp.setKeyClassForResult(path, value)
        },
    )

    private val lock = Any()
    @Volatile
    private var cache: T? = null
    @Volatile
    private var cachedGen: Long = -1L

    operator fun getValue(self: Any?, property: KProperty<*>) = synchronized(lock) {
        val gen = DataStore.cacheGeneration.get()
        val activeCache = if (cachedGen == gen) cache else null
        activeCache ?: load(key).also { newCache ->
            cache = newCache
            cachedGen = gen
        } ?: default
    }

    operator fun setValue(
        self: Any?,
        property: KProperty<*>,
        t: T?
    ) = synchronized(lock) {
        val persisted = runCatching { store(key, t) }.getOrDefault(false)
        if (persisted) {
            cache = t
            cachedGen = DataStore.cacheGeneration.get()
        }
    }
}

/** When inserting many keys use this function, this is because apply for every key is very expensive on memory */
data class Editor(
    val editor: SharedPreferences.Editor
) {
    /** Always remember to call apply after */
    fun <T> setKeyRaw(path: String, value: T) {
        @Suppress("UNCHECKED_CAST")
        when {
            value is Set<*> -> {
                editor.putStringSet(path, value.filterIsInstance<String>().toSet())
            }
            value is Collection<*> && value.all { it is String } -> {
                editor.putStringSet(path, value.filterIsInstance<String>().toSet())
            }
            value is Array<*> && value.all { it is String } -> {
                editor.putStringSet(path, value.filterIsInstance<String>().toSet())
            }
            value is Boolean -> editor.putBoolean(path, value)
            value is Int -> editor.putInt(path, value)
            value is String -> editor.putString(path, value)
            value is Float -> editor.putFloat(path, value)
            value is Long -> editor.putLong(path, value)
            value is Double -> editor.putFloat(path, value.toFloat())
            value is Number -> editor.putLong(path, value.toLong())
        }
    }

    /** Always remember to call apply after */
    fun removeKeyRaw(path: String) {
        editor.remove(path)
    }

    fun apply() {
        // Share the cloud-sync apply lock so a normal bulk write cannot interleave
        // with the sync snapshot/re-read/commit sequence.
        CloudSyncLocalWriteLock.withLock {
            editor.apply()
            DataStore.invalidateKeyCache()
        }
    }
}

object DataStore {
    // Extensions shouldn't have really been using this version of it, but it seems
    // some have. Since there has always been a very easy alternative, we won't
    // need to deprecate it that long, and should be able to fully remove it
    // once extensions at least use the other version.
    @Deprecated(
        "Please do not use the mapper version from DataStore. Preferably use methods from AppUtils " +
            "to parse JSON. However, you can use the stable-API version of the mapper at " +
            "com.lagradost.cloudstream3.mapper to access the mapper directly if necessary.",
        level = DeprecationLevel.ERROR,
        replaceWith = ReplaceWith("com.lagradost.cloudstream3.mapper"),
    )
    val mapper = com.lagradost.cloudstream3.mapper

    private fun getPreferences(context: Context): SharedPreferences {
        return context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    }

    fun Context.getSharedPrefs(): SharedPreferences {
        return getPreferences(this)
    }

    fun getFolderName(folder: String, path: String): String {
        return "${folder}/${path}"
    }

    fun editor(context: Context, isEditingAppSettings: Boolean = false): Editor {
        val editor: SharedPreferences.Editor =
            if (isEditingAppSettings) context.getDefaultSharedPrefs()
                .edit() else context.getSharedPrefs().edit()
        return Editor(editor)
    }

    fun Context.getDefaultSharedPrefs(): SharedPreferences {
        return PreferenceManager.getDefaultSharedPreferences(this)
    }

    @Volatile
    private var cachedKeys: Set<String>? = null
    internal val cacheGeneration = java.util.concurrent.atomic.AtomicLong(0L)
    private val keyCacheLock = Any()

    fun invalidateKeyCache() {
        cacheGeneration.incrementAndGet()
        synchronized(keyCacheLock) {
            cachedKeys = null
        }
    }

    fun Context.getKeys(folder: String): List<String> {
        // Ensure that the folder ends with "/" to prevent matching with other folders
        val fixedFolder = folder.trimEnd('/') + "/"
        val allKeys = synchronized(keyCacheLock) {
            cachedKeys ?: this.getSharedPrefs().all.keys.toSet().also { cachedKeys = it }
        }
        return allKeys.filter { it.startsWith(fixedFolder) }
    }

    /**
     * Efficiently scans and deserializes all entities stored under a folder key in a single
     * SharedPreferences pass, avoiding repeated map clones and redundant lock acquisitions.
     */
    inline fun <reified T : Any> Context.getAllInFolder(folder: String): List<T> {
        return getAllInFolderEntries<T>(folder).values.toList()
    }

    /**
     * Same single-pass folder scan as [getAllInFolder], keyed by the path below [folder].
     * Useful when the stored value does not contain its key (for example episode view positions).
     */
    inline fun <reified T : Any> Context.getAllInFolderEntries(folder: String): Map<String, T> {
        val fixedFolder = folder.trimEnd('/') + "/"
        val allEntries = this.getSharedPrefs().all
        val entries = LinkedHashMap<String, T>()
        for ((key, value) in allEntries) {
            if (!key.startsWith(fixedFolder)) continue
            try {
                val raw = value as? String ?: continue
                val json = if (isSensitivePath(key)) {
                    // Corrupt ciphertext must not be parsed as if it were JSON.
                    SecureStore.decryptOrNull(raw) ?: continue
                } else raw
                entries[key.removePrefix(fixedFolder)] = parseJson<T>(json)
            } catch (_: Exception) {
            }
        }
        return entries
    }

    fun Context.removeKey(folder: String, path: String) {
        removeKey(getFolderName(folder, path))
    }

    fun Context.containsKey(folder: String, path: String): Boolean {
        return containsKey(getFolderName(folder, path))
    }

    fun Context.containsKey(path: String): Boolean {
        val prefs = getSharedPrefs()
        return prefs.contains(path)
    }

    fun Context.removeKey(path: String) {
        removeKeyForResult(path)
    }

    internal fun Context.removeKeyForResult(path: String): Boolean {
        return CloudSyncLocalWriteLock.withLock {
            try {
                val prefs = getSharedPrefs()
                if (prefs.contains(path)) {
                    prefs.edit {
                        remove(path)
                    }
                    invalidateKeyCache()
                }
                true
            } catch (e: Exception) {
                logError(e)
                false
            }
        }
    }

    fun Context.removeKeys(folder: String): Int {
        return CloudSyncLocalWriteLock.withLock {
            val keys = getKeys("$folder/")
            try {
                getSharedPrefs().edit {
                    keys.forEach { value ->
                        remove(value)
                    }
                }
                invalidateKeyCache()
                keys.size
            } catch (e: Exception) {
                logError(e)
                0
            }
        }
    }

    fun isSensitivePath(path: String): Boolean {
        return path.startsWith("auth_tokens", ignoreCase = true) ||
               path.startsWith("auth_ids", ignoreCase = true) ||
               path.contains("token", ignoreCase = true) ||
               path.contains("password", ignoreCase = true)
    }

    fun <T> Context.setKey(path: String, value: T) {
        setKeyForResult(path, value)
    }

    internal fun <T> Context.setKeyForResult(path: String, value: T): Boolean {
        return CloudSyncLocalWriteLock.withLock {
            try {
                val raw = value?.toJsonLiteral()
                val serialized = if (isSensitivePath(path) && raw != null) {
                    // Fail closed: never fall back to persisting a secret in plaintext.
                    SecureStore.encryptOrNull(raw) ?: run {
                        logError(IllegalStateException("Refusing to store sensitive value without encryption: $path"))
                        return@withLock false
                    }
                } else raw
                getSharedPrefs().edit {
                    putString(path, serialized)
                }
                invalidateKeyCache()
                true
            } catch (e: Exception) {
                logError(e)
                false
            }
        }
    }

    fun <T : Any> Context.getKey(path: String, valueType: Class<T>): T? {
        return try {
            val raw: String = getSharedPrefs().getString(path, null) ?: return null
            val json = if (isSensitivePath(path)) SecureStore.decryptOrNull(raw) ?: return null else raw
            parseJson(json, valueType.kotlin)
        } catch (_: Exception) {
            null
        }
    }

    fun <T> Context.setKey(folder: String, path: String, value: T) {
        setKey(getFolderName(folder, path), value)
    }

    @Deprecated(
        message = "Use parseJson<T>(this) directly instead.",
        level = DeprecationLevel.WARNING,
        replaceWith = ReplaceWith(
            expression = "parseJson<T>(this)",
            imports = ["com.lagradost.cloudstream3.utils.AppUtils.parseJson"],
        ),
    )
    inline fun <reified T : Any> String.toKotlinObject(): T {
        return parseJson(this)
    }

    @Deprecated(
        message = "Use parseJson<T>(this) directly instead.",
        level = DeprecationLevel.WARNING,
        replaceWith = ReplaceWith(
            expression = "parseJson<T>(this)",
            imports = ["com.lagradost.cloudstream3.utils.AppUtils.parseJson"],
        ),
    )
    fun <T : Any> String.toKotlinObject(valueType: Class<T>): T {
        return parseJson(this, valueType.kotlin)
    }

    // GET KEY GIVEN PATH AND DEFAULT VALUE, NULL IF ERROR
    inline fun <reified T : Any> Context.getKey(path: String, defVal: T?): T? {
        return try {
            val raw: String = getSharedPrefs().getString(path, null) ?: return defVal
            val json = if (isSensitivePath(path)) SecureStore.decryptOrNull(raw) ?: return defVal else raw
            parseJson<T>(json)
        } catch (_: Exception) {
            defVal
        }
    }

    inline fun <reified T : Any> Context.getKey(path: String): T? {
        return getKey(path, null)
    }

    inline fun <reified T : Any> Context.getKey(folder: String, path: String): T? {
        return getKey(getFolderName(folder, path), null)
    }

    inline fun <reified T : Any> Context.getKey(folder: String, path: String, defVal: T?): T? {
        return getKey(getFolderName(folder, path), defVal) ?: defVal
    }
}
