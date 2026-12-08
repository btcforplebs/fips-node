package com.havenapp.fipsnode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

class NodeStatusTest {
    @Test fun running() {
        val s = NodeStatus.parse(
            """{"running":true,"npub":"npub1xyz","address":"fd00::1","mtu":1280,"uptime_s":75,"packets_to_mesh":3,"bytes_to_mesh":9,"dropped_to_mesh":0,"rejected_to_mesh":0,"packets_from_mesh":4,"bytes_from_mesh":9,"tun_write_errors":0}""",
            """{"ok":true,"data":{"peers":[{"npub":"a"},{"npub":"b"}]}}""",
        )
        assertTrue(s.running)
        assertEquals("npub1xyz", s.npub)
        assertEquals("fd00::1", s.address)
        assertEquals(75, s.uptimeS)
        assertEquals(3, s.packetsToMesh)
        assertEquals(4, s.packetsFromMesh)
        assertEquals(2, s.peers)
    }

    @Test fun stoppedBusyAndJunk() {
        assertFalse(NodeStatus.parse("""{"running":false}""").running)
        assertTrue(NodeStatus.parse("""{"running":false,"busy":true}""").busy)
        assertEquals(NodeStatus.STOPPED, NodeStatus.parse("not json"))
    }

    @Test fun peerCountOnlyFromASuccessfulAnswer() {
        assertNull(NodeStatus.peerCount("""{"ok":false,"error":"not running"}"""))
        assertNull(NodeStatus.peerCount("garbage"))
        assertEquals(0, NodeStatus.peerCount("""{"ok":true,"data":{"peers":[]}}"""))
    }

    @Test fun short() {
        assertEquals("npub1abcde…uvwxyz", NodeStatus.short("npub1abcdefghijklmnopqrstuvwxyz"))
        assertEquals("npub1short", NodeStatus.short("npub1short"))
    }

    @Test fun configSavesOnlyWhatValidates() {
        val d = Files.createTempDirectory("cfg").toFile()
        val store = NodeConfigStore(d)
        assertEquals(NodeConfigStore.DEFAULT_YAML, store.load())
        assertEquals("bad", store.save("x: [", validate = { "bad" }))
        assertEquals(NodeConfigStore.DEFAULT_YAML, store.load())
        assertNull(store.save("node: {}\n", validate = { null }))
        assertEquals("node: {}\n", store.load())
    }

    @Test fun defaultConfigHasATransport() {
        assertTrue(NodeConfigStore.DEFAULT_YAML.contains("transports:\n  udp:"))
    }
}
