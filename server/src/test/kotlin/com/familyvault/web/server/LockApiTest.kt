package com.familyvault.web.server

import io.ktor.http.HttpStatusCode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 9: while locked, the server answers only the lock's own questions. */
class LockApiTest {
    @Test
    fun `a locked app answers 423 until the PIN opens it`() = ExtrasApi.run(41_261) {
        val off = json.decodeFromString<LockDto>(read("/api/lock"))
        assertFalse(off.enabled || off.locked || off.hasPin)
        assertEquals("NOT_ON", json.decodeFromString<OkDto>(post("/api/lock/now")).reason)

        assertEquals("SIMPLE_PIN", json.decodeFromString<OkDto>(post("/api/lock/settings", """{"pin":"123456","enabled":true}""")).reason)
        assertTrue(json.decodeFromString<OkDto>(post("/api/lock/settings", """{"pin":"481937","enabled":true,"minutes":10}""")).ok)
        assertTrue(json.decodeFromString<OkDto>(post("/api/lock/now")).ok)

        assertEquals(HttpStatusCode.Locked, statusOf("/api/sort/setup"))
        assertEquals(HttpStatusCode.Locked, statusOf("/api/recovery"))
        assertTrue(json.decodeFromString<LockDto>(read("/api/lock")).locked)

        assertEquals("WRONG_PIN", json.decodeFromString<OkDto>(post("/api/lock/unlock", """{"pin":"000000"}""")).reason)
        assertTrue(json.decodeFromString<OkDto>(post("/api/lock/unlock", """{"pin":"481937"}""")).ok)
        read("/api/sort/setup")
        assertFalse(json.decodeFromString<LockDto>(read("/api/lock")).locked)

        // A new PIN needs the one in use.
        assertEquals("WRONG_PIN", json.decodeFromString<OkDto>(post("/api/lock/settings", """{"pin":"592837","currentPin":"000000"}""")).reason)
    }
}
