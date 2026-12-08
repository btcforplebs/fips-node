package com.havenapp.fipsnode.key

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NodeKeyEditorTest {
    @get:Rule
    val dir = TemporaryFolder()

    private val wrapper = FakeWrapper()
    private var changes = 0
    private fun store() = NodeKeyStore(File(dir.root, "node-key.bin"), wrapper)
    private fun editor() = NodeKeyEditor(store()) { changes++ }

    @Test
    fun firstKeyIsMadeSilently() {
        val editor = editor()
        val key = editor.current()
        assertNotNull(key)
        assertEquals(key, store().load())
        assertNull(editor.pending)
        assertNull(editor.message)
        assertEquals(0, changes)
    }

    @Test
    fun aNewKeyWaitsForConfirm() {
        val editor = editor()
        val old = editor.current()
        editor.generate()
        assertNotNull(editor.pending)
        assertEquals("nothing saved before the confirm", old, store().load())
        editor.cancelReplace()
        assertNull(editor.pending)
        assertEquals(old, store().load())
        assertEquals(0, changes)

        editor.generate()
        editor.confirmReplace()
        assertNotEquals(old, store().load())
        assertEquals(1, changes)
    }

    @Test
    fun anImportWaitsForConfirm() {
        val editor = editor()
        val old = editor.current()
        val other = NodeKey.generate()
        editor.import(" ${other.nsec}\n")
        assertEquals(other, editor.pending)
        assertEquals(old, store().load())
        editor.confirmReplace()
        assertEquals(other, store().load())
        assertEquals(other, editor.current())
        assertEquals(1, changes)
    }

    @Test
    fun aBadImportChangesNothingAndSaysWhy() {
        val editor = editor()
        val old = editor.current()
        editor.import("npub10elfcs4fr0l0r8af98jlmgdh9c8tcxjvz9qkw038js35mp4dma8qzvjptg")
        assertEquals(NodeKeyException.Reason.PUBLIC_KEY.message, editor.message)
        assertNull(editor.pending)
        assertEquals(old, store().load())
        assertEquals(0, changes)
    }

    @Test
    fun importingTheSameKeyAsksNothing() {
        val editor = editor()
        editor.import(editor.current()!!.nsec)
        assertNull(editor.pending)
        assertEquals(0, changes)
    }

    @Test
    fun aKeystoreThatFailsNeverMakesOrReplacesAKey() {
        val saved = NodeKey.generate()
        store().save(saved)
        wrapper.broken = true
        val editor = editor()
        assertNull(editor.current())
        assertNotNull(editor.message)
        editor.generate()
        editor.import(NodeKey.generate().nsec)
        assertNull(editor.pending)
        editor.confirmReplace()
        assertEquals(0, changes)
        wrapper.broken = false
        assertEquals(saved, store().load())
    }

    @Test
    fun aDamagedKeyStillRefusesEveryReplace() {
        val editor = editor()
        editor.current()
        wrapper.broken = true
        editor.generate()
        assertNull("a read that may recover is never written over", editor.pending)
        assertNotNull(editor.message)
    }

    @Test
    fun aKeyWhoseLockIsGoneCanBeReplacedAfterAConfirm() {
        val editor = editor()
        val old = editor.current()
        wrapper.keyGone = true
        assertNull("still no silent new key", editor.current())
        assertEquals(NodeKeyStore.KEY_GONE, editor.message)
        editor.generate()
        assertNotNull(editor.pending)
        assertEquals(true, editor.replacingLostKey)
        editor.confirmReplace()
        val now = store().load()
        assertNotNull(now)
        assertNotEquals(old, now)
        assertEquals(false, editor.replacingLostKey)
        assertEquals(1, changes)
    }
}
