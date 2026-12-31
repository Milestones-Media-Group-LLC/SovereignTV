package org.sovereigntv.policy

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AdminPinStoreTest {
    private fun tempPinFile(): File {
        val dir = Files.createTempDirectory("sovereigntv-pin-test").toFile()
        dir.deleteOnExit()
        return File(dir, "admin_pin.pbkdf2")
    }

    @Test
    fun unconfiguredStoreFailsClosed() {
        val store = AdminPinStore(tempPinFile())
        assertFalse(store.isConfigured())
        assertFalse(store.verify("4829"))
        assertFalse(store.verify(""))
    }

    @Test
    fun setPinRejectsMalformedAndWeakPins() {
        val store = AdminPinStore(tempPinFile())

        val tooShort = store.setPin("123")
        assertIs<PinUpdateResult.Rejected>(tooShort)
        assertEquals("invalid_pin", tooShort.reason)
        assertEquals(400, tooShort.httpStatus)

        val nonNumeric = store.setPin("12ab")
        assertIs<PinUpdateResult.Rejected>(nonNumeric)
        assertEquals("invalid_pin", nonNumeric.reason)

        val repeated = store.setPin("777777")
        assertIs<PinUpdateResult.Rejected>(repeated)
        assertEquals("weak_pin", repeated.reason)

        val sequential = store.setPin("23456")
        assertIs<PinUpdateResult.Rejected>(sequential)
        assertEquals("weak_pin", sequential.reason)

        assertFalse(store.isConfigured())
    }

    @Test
    fun setPinStoresSaltedPbkdf2HashNeverPlaintextAndVerifiesAcrossRestart() {
        val file = tempPinFile()
        val store = AdminPinStore(file)

        val result = store.setPin("482917")
        assertIs<PinUpdateResult.Configured>(result)
        assertFalse(result.rotated)
        assertTrue(store.isConfigured())

        val persisted = file.readText()
        assertFalse(persisted.contains("482917"), "Plaintext PIN must never appear on disk")
        assertTrue(persisted.startsWith("v1:${AdminPinStore.DEFAULT_ITERATIONS}:"))

        // Verify across a fresh store instance reading from disk.
        val reopened = AdminPinStore(file)
        assertTrue(reopened.isConfigured())
        assertTrue(reopened.verify("482917"))
        assertFalse(reopened.verify("482918"))
    }

    @Test
    fun rotationRequiresValidCurrentPinAndReSaltsHash() {
        val file = tempPinFile()
        val store = AdminPinStore(file)
        assertIs<PinUpdateResult.Configured>(store.setPin("4829"))
        val firstRecord = file.readText()

        val missingCurrent = store.setPin("7391")
        assertIs<PinUpdateResult.Rejected>(missingCurrent)
        assertEquals("current_pin_required", missingCurrent.reason)
        assertEquals(403, missingCurrent.httpStatus)

        val wrongCurrent = store.setPin("7391", currentPin = "9991")
        assertIs<PinUpdateResult.Rejected>(wrongCurrent)
        assertEquals("invalid_current_pin", wrongCurrent.reason)
        assertEquals(403, wrongCurrent.httpStatus)

        val rotated = store.setPin("7391", currentPin = "4829")
        assertIs<PinUpdateResult.Configured>(rotated)
        assertTrue(rotated.rotated)

        assertFalse(store.verify("4829"))
        assertTrue(store.verify("7391"))
        assertNotEquals(firstRecord, file.readText())
    }
}
