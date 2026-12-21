package com.lagradost.cloudstream3.cloudsync

import com.fasterxml.jackson.annotation.JsonProperty
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

const val CLOUD_SYNC_SCHEMA_VERSION = 1

internal val CloudSyncJson = Json {
    ignoreUnknownKeys = true
    encodeDefaults = true
}

/**
 * One datastore entry, normalized so that entries can be compared and merged as strings.
 *
 * [value] is a canonical encoding of the preference:
 * - STRING: the raw preference string, unchanged
 * - BOOLEAN: `true` or `false`
 * - INT / LONG: decimal representation
 * - FLOAT: raw IEEE-754 bits as a decimal integer, so no precision is lost
 * - STRING_SET: canonical JSON array with sorted entries
 */
@Serializable
data class CloudSyncValue(
    @SerialName("type") val type: CloudSyncValueType,
    @SerialName("value") val value: String,
) {
    fun decode(): Any? = when (type) {
        CloudSyncValueType.STRING -> value
        CloudSyncValueType.BOOLEAN -> when (value) {
            "true" -> true
            "false" -> false
            else -> null
        }
        CloudSyncValueType.INT -> value.toIntOrNull()
        CloudSyncValueType.LONG -> value.toLongOrNull()
        CloudSyncValueType.FLOAT -> value.toIntOrNull()?.let { Float.fromBits(it) }
        CloudSyncValueType.STRING_SET -> runCatching {
            CloudSyncJson.decodeFromString(ListSerializer(String.serializer()), value).toSet()
        }.getOrNull()
    }

    companion object {
        /** Returns null for preference types the sync does not understand. */
        fun fromPreference(raw: Any?): CloudSyncValue? {
            return when (raw) {
                is String -> CloudSyncValue(CloudSyncValueType.STRING, raw)
                is Boolean -> CloudSyncValue(CloudSyncValueType.BOOLEAN, if (raw) "true" else "false")
                is Int -> CloudSyncValue(CloudSyncValueType.INT, raw.toString())
                is Long -> CloudSyncValue(CloudSyncValueType.LONG, raw.toString())
                is Float -> CloudSyncValue(CloudSyncValueType.FLOAT, raw.toRawBits().toString())
                is Double -> CloudSyncValue(
                    CloudSyncValueType.FLOAT,
                    raw.toFloat().toRawBits().toString(),
                )

                is Set<*> -> {
                    if (!raw.all { it is String }) return null
                    val sorted = raw.filterIsInstance<String>().sorted()
                    CloudSyncValue(
                        CloudSyncValueType.STRING_SET,
                        CloudSyncJson.encodeToString(ListSerializer(String.serializer()), sorted),
                    )
                }

                else -> null
            }
        }
    }
}

@Serializable
enum class CloudSyncValueType {
    @JsonProperty("string")
    @SerialName("string")
    STRING,

    @JsonProperty("boolean")
    @SerialName("boolean")
    BOOLEAN,

    @JsonProperty("int")
    @SerialName("int")
    INT,

    @JsonProperty("long")
    @SerialName("long")
    LONG,

    @JsonProperty("float")
    @SerialName("float")
    FLOAT,

    @JsonProperty("string_set")
    @SerialName("string_set")
    STRING_SET,
}

/** A null [value] is a tombstone: the key was deleted on the device that wrote the record. */
@Serializable
data class CloudSyncRecord(
    @SerialName("value") val value: CloudSyncValue? = null,
    @SerialName("updatedAt") val updatedAt: Long = 0L,
    @SerialName("deviceId") val deviceId: String = "",
)

@Serializable
data class CloudSyncDocument(
    @SerialName("schemaVersion") val schemaVersion: Int = CLOUD_SYNC_SCHEMA_VERSION,
    @SerialName("initialized") val initialized: Boolean = false,
    @SerialName("records") val records: Map<String, CloudSyncRecord> = emptyMap(),
)

/** A remote document together with the information needed for an optimistic write. */
data class RemoteCloudSyncDocument(
    val document: CloudSyncDocument,
    val version: String?,
    val exists: Boolean,
    val recoveredBackupName: String? = null,
)

interface CloudSyncLocalStore {
    suspend fun readCurrentValues(): Map<String, CloudSyncValue>

    suspend fun readJournal(): CloudSyncDocument

    suspend fun saveJournal(document: CloudSyncDocument)

    /**
     * Applies [document] to the local store, but only to keys whose current value still equals
     * [expectedCurrentValues]. That keeps edits made while the network call was in flight.
     *
     * @return the number of keys that were written or removed.
     */
    suspend fun apply(
        document: CloudSyncDocument,
        expectedCurrentValues: Map<String, CloudSyncValue>,
    ): Int
}

interface CloudSyncRemoteStore {
    suspend fun read(): RemoteCloudSyncDocument?

    suspend fun write(
        document: CloudSyncDocument,
        expectedVersion: String?,
        exists: Boolean,
    ): String?
}

class CloudSyncConflictException : Exception("The sync file changed on another device")

class CloudSyncAuthorizationException(message: String) : Exception(message)

sealed class CloudSyncResult {
    data object Disabled : CloudSyncResult()

    data class Success(val changedKeys: Int) : CloudSyncResult()

    data class Unavailable(val message: String) : CloudSyncResult()

    data object AuthorizationRequired : CloudSyncResult()
}
