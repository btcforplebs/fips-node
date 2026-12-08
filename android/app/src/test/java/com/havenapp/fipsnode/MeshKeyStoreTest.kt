package com.havenapp.fipsnode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

class MeshKeyStoreTest {
    private fun dir(): File = Files.createTempDirectory("meshkey").toFile()
    private val valid = { s: String -> s.startsWith("nsec1") && s.length > 10 }

    @Test fun makesOnceThenReuses() {
        var made = 0
        val d = dir()
        val store = MeshKeyStore(d, { made++; "nsec1first$made" }, valid)
        assertFalse(store.exists())
        val a = store.loadOrCreate()
        val b = MeshKeyStore(d, { made++; "nsec1second$made" }, valid).loadOrCreate()
        assertEquals(a, b)
        assertEquals(1, made)
        assertTrue(store.exists())
    }

    @Test fun keyFileIsPrivate() {
        val d = dir()
        MeshKeyStore(d, { "nsec1abcdefghijk" }, valid).loadOrCreate()
        val f = File(d, "mesh/nsec")
        assertTrue(f.canRead())
        // Owner-only: the "others" bits are cleared (checked through POSIX perms).
        val perms = Files.getPosixFilePermissions(f.toPath()).map { it.name }
        assertFalse(perms.toString(), perms.any { it.startsWith("OTHERS") || it.startsWith("GROUP") })
    }

    @Test fun aDamagedKeyIsAnErrorNotANewKey() {
        val d = dir()
        File(d, "mesh").mkdirs()
        File(d, "mesh/nsec").writeText("garbage")
        var made = 0
        try {
            MeshKeyStore(d, { made++; "nsec1new12345" }, valid).loadOrCreate()
            fail("replaced a damaged key")
        } catch (e: IllegalStateException) {
            assertTrue(e.message!!.contains("damaged"))
        }
        assertEquals(0, made)
        assertEquals("garbage", File(d, "mesh/nsec").readText())
    }

    @Test fun anInvalidGeneratedKeyIsNotSaved() {
        val d = dir()
        try {
            MeshKeyStore(d, { "npub1notakey" }, valid).loadOrCreate()
            fail("saved an invalid key")
        } catch (_: IllegalStateException) {}
        assertFalse(File(d, "mesh/nsec").exists())
    }
}
