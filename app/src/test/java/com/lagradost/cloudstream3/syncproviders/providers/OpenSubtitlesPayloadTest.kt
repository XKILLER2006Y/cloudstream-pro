package com.lagradost.cloudstream3.syncproviders.providers

import com.lagradost.cloudstream3.syncproviders.AuthLoginResponse
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenSubtitlesPayloadTest {

    @Test
    fun storedLoginPayloadKeepsOnlyTheUsername() {
        val form = AuthLoginResponse(
            password = "super-secret-password",
            username = "alice",
            email = "alice@example.com",
            server = "private-server",
        )

        val payload = OpenSubtitlesApi.storedLoginPayload(form)
        assertFalse(payload.contains("super-secret-password"))
        assertFalse(payload.contains("password"))
        assertFalse(payload.contains("alice@example.com"))
        assertFalse(payload.contains("private-server"))

        val objectValue = Json.parseToJsonElement(payload).jsonObject
        assertEquals(setOf("username"), objectValue.keys)
        assertEquals("alice", objectValue["username"]?.toString()?.trim('"'))
        assertTrue(payload.contains("alice"))
    }
}
