package com.lagradost.cloudstream3

import android.content.SharedPreferences
import com.mihon.common.preference.AndroidPreferenceStore
import com.mihon.common.preference.InMemoryPreferenceStore
import com.mihon.common.preference.PreferenceStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PreferenceStoreContractTest {
    private enum class Mode { FIRST, SECOND }

    private class FakeSharedPreferences : SharedPreferences {
        val values = linkedMapOf<String, Any?>()
        private val listeners =
            mutableSetOf<SharedPreferences.OnSharedPreferenceChangeListener>()

        override fun getAll(): MutableMap<String, *> = values.toMutableMap()

        override fun getString(key: String?, defValue: String?): String? =
            if (values.containsKey(key)) values[key] as String else defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? =
            if (values.containsKey(key)) (values[key] as Set<String>).toMutableSet() else defValues

        override fun getInt(key: String?, defValue: Int): Int =
            if (values.containsKey(key)) values[key] as Int else defValue

        override fun getLong(key: String?, defValue: Long): Long =
            if (values.containsKey(key)) values[key] as Long else defValue

        override fun getFloat(key: String?, defValue: Float): Float =
            if (values.containsKey(key)) values[key] as Float else defValue

        override fun getBoolean(key: String?, defValue: Boolean): Boolean =
            if (values.containsKey(key)) values[key] as Boolean else defValue

        override fun contains(key: String?): Boolean = values.containsKey(key)

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val removals = mutableSetOf<String>()
            private val updates = mutableMapOf<String, Any?>()
            private var clear = false

            override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            override fun putStringSet(
                key: String?,
                values: MutableSet<String>?,
            ): SharedPreferences.Editor {
                if (key != null) updates[key] = values?.toSet()
                return this
            }

            override fun putInt(key: String?, value: Int): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            override fun putLong(key: String?, value: Long): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            override fun putFloat(key: String?, value: Float): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            override fun putBoolean(key: String?, value: Boolean): SharedPreferences.Editor {
                if (key != null) updates[key] = value
                return this
            }

            override fun remove(key: String?): SharedPreferences.Editor {
                if (key != null) removals += key
                return this
            }

            override fun clear(): SharedPreferences.Editor {
                clear = true
                return this
            }

            override fun commit(): Boolean = applyChanges()

            override fun apply() {
                applyChanges()
            }

            private fun applyChanges(): Boolean {
                if (clear) values.clear()
                removals.forEach { values.remove(it) }
                updates.forEach { (key, value) ->
                    if (value == null) values.remove(key) else values[key] = value
                }
                updates.clear()
                removals.clear()
                clear = false
                listeners.toList().forEach { it.onSharedPreferenceChanged(this@FakeSharedPreferences, null) }
                return true
            }
        }

        override fun registerOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners += listener
        }

        override fun unregisterOnSharedPreferenceChangeListener(
            listener: SharedPreferences.OnSharedPreferenceChangeListener?,
        ) {
            if (listener != null) listeners -= listener
        }
    }

    private fun stores(): List<Pair<String, Pair<PreferenceStore, () -> Map<String, *>>>> {
        val android = FakeSharedPreferences()
        val inMemory = InMemoryPreferenceStore()
        return listOf(
            "in-memory" to (inMemory to { inMemory.getAll() }),
            "android" to (AndroidPreferenceStore(android) to { android.getAll() }),
        )
    }

    @Test
    fun primitivesRoundTripAndExposeRawValuesFromGetAll() {
        for ((name, storeAndAll) in stores()) {
            val (store, getAll) = storeAndAll
            store.getString("string", "default").set("hello")
            store.getLong("long", 0L).set(42L)
            store.getInt("int", 0).set(7)
            store.getFloat("float", 0f).set(1.5f)
            store.getBoolean("bool", false).set(true)
            store.getStringSet("set", emptySet()).set(setOf("a", "b"))

            assertEquals(name, "hello", store.getString("string", "default").get())
            assertEquals(name, 42L, store.getLong("long", 0L).get())
            assertEquals(name, 7, store.getInt("int", 0).get())
            assertEquals(name, 1.5f, store.getFloat("float", 0f).get())
            assertEquals(name, true, store.getBoolean("bool", false).get())
            assertEquals(name, setOf("a", "b"), store.getStringSet("set", emptySet()).get())

            val all = getAll()
            assertEquals(name, "hello", all["string"])
            assertEquals(name, 42L, all["long"])
            assertEquals(name, 7, all["int"])
            assertEquals(name, 1.5f, all["float"])
            assertEquals(name, true, all["bool"])
            assertEquals(name, setOf("a", "b"), all["set"])
            assertTrue(name, store.getString("string", "").isSet())
        }
    }

    @Test
    fun objectPreferencesUseSerializerAndDeserializer() {
        for ((name, storeAndAll) in stores()) {
            val (store, getAll) = storeAndAll

            val mode = store.getObjectFromString(
                key = "mode",
                defaultValue = Mode.FIRST,
                serializer = { it.name },
                deserializer = {
                    try {
                        Mode.valueOf(it)
                    } catch (_: IllegalArgumentException) {
                        Mode.FIRST
                    }
                },
            )
            assertEquals(name, Mode.FIRST, mode.get())
            mode.set(Mode.SECOND)
            val rereadMode = store.getObjectFromString(
                key = "mode",
                defaultValue = Mode.FIRST,
                serializer = { it.name },
                deserializer = {
                    try {
                        Mode.valueOf(it)
                    } catch (_: IllegalArgumentException) {
                        Mode.FIRST
                    }
                },
            )
            assertEquals(name, Mode.SECOND, rereadMode.get())
            assertEquals(name, Mode.SECOND.name, getAll()["mode"])

            val list = store.getObjectFromString(
                key = "list",
                defaultValue = emptyList(),
                serializer = { it.joinToString(",") },
                deserializer = { value -> value.split(",").mapNotNull { it.toIntOrNull() } },
            )
            list.set(listOf(1, 2, 3))
            assertEquals(name, listOf(1, 2, 3), list.get())
            assertEquals(name, "1,2,3", getAll()["list"])
            assertEquals(
                name,
                listOf(1, 2, 3),
                store.getObjectFromString(
                    key = "list",
                    defaultValue = emptyList(),
                    serializer = { it.joinToString(",") },
                    deserializer = { value -> value.split(",").mapNotNull { it.toIntOrNull() } },
                ).get(),
            )

            val intObject = store.getObjectFromInt(
                key = "int-object",
                defaultValue = Mode.FIRST,
                serializer = { it.ordinal },
                deserializer = { Mode.values()[it] },
            )
            intObject.set(Mode.SECOND)
            assertEquals(name, Mode.SECOND, intObject.get())
            assertEquals(name, Mode.SECOND.ordinal, getAll()["int-object"])

            val enumSet = store.getObjectSetFromStringSet(
                key = "enum-set",
                defaultValue = emptySet(),
                serializer = { it.name },
                deserializer = {
                    try {
                        Mode.valueOf(it)
                    } catch (_: IllegalArgumentException) {
                        null
                    }
                },
            )
            enumSet.set(setOf(Mode.FIRST, Mode.SECOND))
            assertEquals(name, setOf(Mode.FIRST, Mode.SECOND), enumSet.get())
            assertEquals(name, setOf("FIRST", "SECOND"), getAll()["enum-set"])
        }
    }

    @Test
    fun sameKeyWithDifferentTypeDoesNotThrowClassCastException() {
        for ((name, storeAndAll) in stores()) {
            val (store, getAll) = storeAndAll
            store.getString("shared", "default").set("stored-as-string")

            val asLong = store.getLong("shared", 99L)
            assertEquals(name, 99L, asLong.get())
            assertFalse(name, asLong.isSet())
            assertFalse(name, store.getString("shared", "").isSet())
            assertFalse(name, getAll().containsKey("shared"))
            assertFalse(name, store.getString("shared", "").isSet())
        }
    }

    @Test
    fun corruptSerializedValueFallsBackToDefaultWithoutCrashing() {
        for ((name, storeAndAll) in stores()) {
            val (store, getAll) = storeAndAll
            // Seed a raw string that is not valid for the requested deserializer.
            store.getString("corrupt", "").set("not-a-number")

            val parsed = store.getObjectFromString(
                key = "corrupt",
                defaultValue = -1,
                serializer = { it.toString() },
                deserializer = { it.toInt() },
            )
            assertEquals(name, -1, parsed.get())
            assertEquals(name, "not-a-number", getAll()["corrupt"])

            val parsedSet = store.getObjectSetFromStringSet(
                key = "corrupt-set",
                defaultValue = emptySet(),
                serializer = { it.toString() },
                deserializer = { null },
            )
            store.getStringSet("corrupt-set", emptySet()).set(setOf("bad"))
            assertEquals(name, emptySet<Int>(), parsedSet.get())
        }
    }

    @Test
    fun deleteAndGetAllRawSemanticsMatch() {
        for ((name, storeAndAll) in stores()) {
            val (store, getAll) = storeAndAll
            store.getBoolean("flag", false).set(true)
            assertTrue(name, store.getBoolean("flag", false).isSet())
            store.getBoolean("flag", false).delete()
            assertFalse(name, store.getBoolean("flag", false).isSet())
            assertEquals(name, false, store.getBoolean("flag", false).get())
            assertFalse(name, getAll().containsKey("flag"))
        }
    }

    @Test
    fun inMemoryStoreSeedsRawValuesFromInitialPreferences() {
        val store = InMemoryPreferenceStore(
            sequenceOf(
                InMemoryPreferenceStore.InMemoryPreference("seeded-int", 42, 0),
                InMemoryPreferenceStore.InMemoryPreference("seeded-string", "value", "default"),
            ),
        )
        assertEquals(42, store.getAll()["seeded-int"])
        assertEquals("value", store.getAll()["seeded-string"])
        assertEquals(42, store.getInt("seeded-int", 0).get())
        assertEquals("value", store.getString("seeded-string", "").get())
    }
}
