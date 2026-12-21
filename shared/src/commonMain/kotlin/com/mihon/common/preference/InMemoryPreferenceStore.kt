package com.mihon.common.preference

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn

/**
 * Local-copy implementation of PreferenceStore mostly for test and preview purposes.
 *
 * Stores raw primitive values (String, Long, Int, Float, Boolean, Set<String>) so that [getAll]
 * has the same shape as [AndroidPreferenceStore], and object preferences are encoded/decoded
 * through their serializer/deserializer instead of unchecked-casting arbitrary values.
 */
class InMemoryPreferenceStore(
    initialPreferences: Sequence<InMemoryPreference<*>> = sequenceOf(),
) : PreferenceStore {

    private val rawValues: MutableMap<String, Any?> = mutableMapOf()
    private val keyFlow = MutableSharedFlow<String?>(
        extraBufferCapacity = 64,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    init {
        for (preference in initialPreferences) {
            if (preference.isSet()) {
                rawValues[preference.key()] = preference.get()
            }
        }
    }

    override fun getString(key: String, defaultValue: String): PreferenceData<String> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is String },
            encode = { it },
            decode = { it as String },
        )
    }

    override fun getLong(key: String, defaultValue: Long): PreferenceData<Long> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is Long },
            encode = { it },
            decode = { it as Long },
        )
    }

    override fun getInt(key: String, defaultValue: Int): PreferenceData<Int> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is Int },
            encode = { it },
            decode = { it as Int },
        )
    }

    override fun getFloat(key: String, defaultValue: Float): PreferenceData<Float> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is Float },
            encode = { it },
            decode = { it as Float },
        )
    }

    override fun getBoolean(key: String, defaultValue: Boolean): PreferenceData<Boolean> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is Boolean },
            encode = { it },
            decode = { it as Boolean },
        )
    }

    override fun getStringSet(key: String, defaultValue: Set<String>): PreferenceData<Set<String>> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = ::isStringSet,
            encode = { it.toSet() },
            decode = { raw -> (raw as Set<*>).filterIsInstance<String>().toSet() },
        )
    }

    override fun <T> getObjectFromString(
        key: String,
        defaultValue: T,
        serializer: (T) -> String,
        deserializer: (String) -> T,
    ): PreferenceData<T> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is String },
            encode = { serializer(it) },
            decode = { raw -> deserializer(raw as String) },
        )
    }

    override fun <T> getObjectFromInt(
        key: String,
        defaultValue: T,
        serializer: (T) -> Int,
        deserializer: (Int) -> T,
    ): PreferenceData<T> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = { it is Int },
            encode = { serializer(it) },
            decode = { raw -> deserializer(raw as Int) },
        )
    }

    override fun <T> getObjectSetFromStringSet(
        key: String,
        defaultValue: Set<T>,
        serializer: (T) -> String,
        deserializer: (String) -> T?,
    ): PreferenceData<Set<T>> {
        return bind(
            key = key,
            defaultValue = defaultValue,
            isCompatible = ::isStringSet,
            encode = { value -> value.map(serializer).toSet() },
            decode = { raw ->
                (raw as Set<*>).mapNotNull { element ->
                    deserializer(element as String)
                }.toSet()
            },
        )
    }

    override fun getAll(): Map<String, *> {
        return rawValues.toMap()
    }

    private fun isStringSet(raw: Any?): Boolean {
        return raw is Set<*> && raw.all { it is String }
    }

    private fun <T> bind(
        key: String,
        defaultValue: T,
        isCompatible: (Any?) -> Boolean,
        encode: (T) -> Any?,
        decode: (Any?) -> T,
    ): PreferenceData<T> {
        return BoundPreference(
            key = key,
            defaultValue = defaultValue,
            isCompatible = isCompatible,
            encode = encode,
            decode = decode,
        )
    }

    private inner class BoundPreference<T>(
        private val key: String,
        private val defaultValue: T,
        private val isCompatible: (Any?) -> Boolean,
        private val encode: (T) -> Any?,
        private val decode: (Any?) -> T,
    ) : PreferenceData<T> {

        override fun key(): String = key

        override fun get(): T {
            if (!rawValues.containsKey(key)) return defaultValue
            val raw = rawValues[key]
            if (!isCompatible(raw)) {
                // Match AndroidPreference: an entry stored under the same key with a different
                // type is dropped instead of throwing ClassCastException.
                rawValues.remove(key)
                return defaultValue
            }
            return try {
                decode(raw)
            } catch (_: Exception) {
                defaultValue
            }
        }

        override fun isSet(): Boolean = rawValues.containsKey(key)

        override fun delete() {
            if (rawValues.containsKey(key)) {
                rawValues.remove(key)
                keyFlow.tryEmit(key)
            }
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> {
            return keyFlow
                .filter { it == key || it == null }
                .onStart { emit(key) }
                .map { get() }
                .conflate()
        }

        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return changes().stateIn(scope, SharingStarted.Eagerly, get())
        }

        override fun set(value: T) {
            rawValues[key] = encode(value)
            keyFlow.tryEmit(key)
        }
    }

    class InMemoryPreference<T>(
        private val key: String,
        private var data: T?,
        private val defaultValue: T,
    ) : PreferenceData<T> {
        private val stateFlow = MutableStateFlow(data ?: defaultValue)

        override fun key(): String = key

        override fun get(): T = data ?: defaultValue()

        override fun isSet(): Boolean = data != null

        override fun delete() {
            data = null
            stateFlow.value = defaultValue
        }

        override fun defaultValue(): T = defaultValue

        override fun changes(): Flow<T> = stateFlow.asStateFlow()

        override fun stateIn(scope: CoroutineScope): StateFlow<T> {
            return stateFlow.asStateFlow()
        }

        override fun set(value: T) {
            data = value
            stateFlow.value = value
        }
    }
}
