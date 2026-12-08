package com.havenapp.fipsnode.key

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NodeKeyStoreTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val wrapper = FakeWrapper()
    private fun file() = File(dir.root, "node-key.bin")
    private fun store() = NodeKeyStore(file(), wrapper)

    @Test
    fun emptyStoreHasNoKey() {
        assertNull(store().load())
    }

    @Test
    fun saveLoadReplace() {
        val a = NodeKey.generate()
        val b = NodeKey.generate()
        store().save(a)
        assertEquals(a, store().load())
        store().save(b)
        assertEquals(b, store().load())
        assertFalse(File(dir.root, "node-key.bin.tmp").exists())
    }

    @Test
    fun theFileNeverHoldsTheKeyInTheClear() {
        val key = NodeKey.generate()
        store().save(key)
        val onDisk = String(file().readBytes(), Charsets.ISO_8859_1)
        assertFalse(onDisk.contains("nsec1"))
        assertFalse(onDisk.contains(key.nsec))
    }

    @Test
    fun firstRunMakesOneKeySilentlyAndKeepsIt() {
        val first = store().loadOrGenerate()
        assertTrue(file().exists())
        assertEquals(first, store().loadOrGenerate())
        assertEquals(first, store().load())
    }

    @Test
    fun aKeystoreThatFailsIsAnErrorNotAMissingKey() {
        val key = NodeKey.generate()
        store().save(key)
        val before = file().readBytes()

        wrapper.broken = true
        assertThrows(NodeKeyStoreException::class.java) { store().load() }
        assertThrows(NodeKeyStoreException::class.java) { store().loadOrGenerate() }
        assertThrows(NodeKeyStoreException::class.java) { store().save(NodeKey.generate()) }
        assertArrayEquals("the saved key was not touched", before, file().readBytes())

        wrapper.broken = false
        assertEquals(key, store().load())
    }

    @Test
    fun aDamagedFileIsNotReplaced() {
        for (garbage in listOf("not a key".toByteArray(), wrapper.wrap("nsec1notakey".toByteArray()), ByteArray(0))) {
            file().writeBytes(garbage)
            assertThrows(NodeKeyStoreException::class.java) { store().load() }
            assertThrows(NodeKeyStoreException::class.java) { store().loadOrGenerate() }
            assertArrayEquals(garbage, file().readBytes())
        }
    }
}
