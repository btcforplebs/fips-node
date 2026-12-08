package com.havenapp.fipsnode.key

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class NodeKeyTest {
    // The NIP-19 example pair.
    private val hex = "67dea2ed018072d675f5415ecfaed7d2597555e202d85b3d65ea4e58d2d92ffa"
    private val nsec = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5"
    private val npub = "npub10elfcs4fr0l0r8af98jlmgdh9c8tcxjvz9qkw038js35mp4dma8qzvjptg"

    private fun bytes(hex: String) = ByteArray(hex.length / 2) { hex.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    private fun assertRejects(text: String, want: NodeKeyException.Reason) {
        try {
            NodeKey.fromNsec(text)
            fail("accepted: $text")
        } catch (e: NodeKeyException) {
            assertEquals(text, want, e.reason)
        }
    }

    @Test
    fun knownVectorBothWays() {
        assertEquals(NodeKey.fromSecret(bytes(hex)), NodeKey.fromNsec(nsec))
        assertEquals(nsec, NodeKey.fromSecret(bytes(hex)).nsec)
    }

    @Test
    fun generatedKeysRoundTrip() {
        repeat(200) {
            val key = NodeKey.generate()
            assertTrue(key.nsec.startsWith("nsec1"))
            assertEquals(63, key.nsec.length)
            assertEquals(key, NodeKey.fromNsec(key.nsec))
        }
        assertNotEquals(NodeKey.generate(), NodeKey.generate())
    }

    @Test
    fun generateSkipsUnusableBytes() {
        val draws = ArrayDeque(listOf(ByteArray(32), ByteArray(32) { 0xFF.toByte() }, bytes(hex)))
        assertEquals(nsec, NodeKey.generate { draws.removeFirst() }.nsec)
        assertTrue(draws.isEmpty())
    }

    @Test
    fun acceptsSpacesUpperCaseAndNostrPrefix() {
        val want = NodeKey.fromNsec(nsec)
        assertEquals(want, NodeKey.fromNsec("  $nsec\n"))
        assertEquals(want, NodeKey.fromNsec(nsec.uppercase()))
        assertEquals(want, NodeKey.fromNsec("nostr:$nsec"))
    }

    @Test
    fun rejectsBadInput() {
        assertRejects("", NodeKeyException.Reason.EMPTY)
        assertRejects("  \n", NodeKeyException.Reason.EMPTY)
        assertRejects(npub, NodeKeyException.Reason.PUBLIC_KEY)
        assertRejects(hex, NodeKeyException.Reason.NOT_NSEC)
        assertRejects("hello", NodeKeyException.Reason.NOT_NSEC)
        assertRejects(nsec.dropLast(1) + "6", NodeKeyException.Reason.MISTYPED)
        assertRejects(nsec.dropLast(4), NodeKeyException.Reason.MISTYPED)
        assertRejects("nsec1" + nsec.drop(5).uppercase(), NodeKeyException.Reason.MISTYPED)
        assertRejects(nsec.replace('v', 'b'), NodeKeyException.Reason.MISTYPED)
        assertRejects("nsec1", NodeKeyException.Reason.MISTYPED)
    }

    @Test
    fun rejectsEveryOneCharacterTypo() {
        for (i in 5 until nsec.length) {
            val typo = StringBuilder(nsec).also { it[i] = if (nsec[i] == 'q') 'p' else 'q' }.toString()
            try {
                NodeKey.fromNsec(typo)
                fail("accepted a typo at $i")
            } catch (_: NodeKeyException) {
            }
        }
    }

    @Test
    fun rejectsWrongLengthAndNumbersThatAreNotKeys() {
        assertRejects(Bech32.encode("nsec", ByteArray(31) { 1 }), NodeKeyException.Reason.WRONG_LENGTH)
        assertRejects(Bech32.encode("nsec", ByteArray(33) { 1 }), NodeKeyException.Reason.WRONG_LENGTH)
        val order = bytes("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364141")
        val orderMinusOne = bytes("fffffffffffffffffffffffffffffffebaaedce6af48a03bbfd25e8cd0364140")
        assertRejects(Bech32.encode("nsec", ByteArray(32)), NodeKeyException.Reason.NOT_A_VALID_KEY)
        assertRejects(Bech32.encode("nsec", order), NodeKeyException.Reason.NOT_A_VALID_KEY)
        assertRejects(Bech32.encode("nsec", ByteArray(32) { 0xFF.toByte() }), NodeKeyException.Reason.NOT_A_VALID_KEY)
        NodeKey.fromSecret(orderMinusOne)
        NodeKey.fromSecret(ByteArray(32).also { it[31] = 1 })
    }

    @Test
    fun otherPrefixWithAGoodChecksumIsRefused() {
        assertRejects(Bech32.encode("nsecx", bytes(hex)), NodeKeyException.Reason.NOT_NSEC)
        assertRejects(Bech32.encode("note", bytes(hex)), NodeKeyException.Reason.NOT_NSEC)
    }

    @Test
    fun theSecretStaysOutOfToString() {
        assertFalse(NodeKey.fromNsec(nsec).toString().contains("nsec1"))
    }

    @Test
    fun bech32NpubVector() {
        val (hrp, data) = Bech32.decode(npub)
        assertEquals("npub", hrp)
        assertArrayEquals(bytes("7e7e9c42a91bfef19fa929e5fda1b72e0ebc1a4c1141673e2794234d86addf4e"), data)
        assertEquals(npub, Bech32.encode("npub", data))
    }
}
