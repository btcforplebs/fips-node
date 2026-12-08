package com.havenapp.fipsnode

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

    @Test fun routingComesFromTheEnginesOwnLeafFlag() {
        val st = """{"running":true}"""
        assertEquals(true, NodeStatus.parse(st, null, """{"ok":true,"data":{"is_leaf_only":false}}""").helpsRoute)
        assertEquals(false, NodeStatus.parse(st, null, """{"ok":true,"data":{"is_leaf_only":true}}""").helpsRoute)
        assertNull(NodeStatus.parse(st, null, """{"ok":false,"error":"x"}""").helpsRoute)
        assertNull(NodeStatus.parse(st).helpsRoute)
    }

    @Test fun short() {
        assertEquals("npub1abcde…uvwxyz", NodeStatus.short("npub1abcdefghijklmnopqrstuvwxyz"))
        assertEquals("npub1short", NodeStatus.short("npub1short"))
    }

    @Test fun linkedPeersBytesAndBestRoundTrip() {
        val s = NodeStatus.parse(
            """{"running":true,"uptime_s":5,"bytes_to_mesh":2048,"bytes_from_mesh":4096}""",
            """{"ok":true,"data":{"peers":[
                {"node_addr":"a","npub":"npub1aaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","connectivity":"connected","mmp":{"srtt_ms":31.5}},
                {"node_addr":"b","display_name":"mac","connectivity":"connected","mmp":{"srtt_ms":4.2}},
                {"node_addr":"c","connectivity":"stale","mmp":{"srtt_ms":1.0}}]}}""",
        )
        assertEquals(3, s.peers)
        assertEquals(2, s.linkedPeers)
        assertEquals(4.2, s.bestRttMs!!, 0.0)
        assertEquals("mac", s.bestRttPeer)
        assertEquals(2048L, s.bytesToMesh)
        assertEquals(4096L, s.bytesFromMesh)
    }

    @Test fun missingNumbersStayMissing() {
        val s = NodeStatus.parse("""{"running":true}""", """{"ok":true,"data":{"peers":[{"connectivity":"connected"}]}}""")
        assertNull(s.bytesToMesh)
        assertNull(s.bestRttMs)
        assertEquals(1, s.linkedPeers)
        assertNull(NodeStatus.parse("""{"running":true}""").linkedPeers)
    }
}
