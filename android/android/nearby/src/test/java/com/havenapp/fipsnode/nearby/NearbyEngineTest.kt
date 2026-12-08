package com.havenapp.fipsnode.nearby

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NearbyEngineTest {
    private val me = "npub1" + "q".repeat(58)
    private val peer = "npub1" + "z".repeat(58)

    private class Calls {
        val made = ArrayList<Pair<String, String?>>()
        var answer: (String) -> String = { """{"ok":true,"data":{}}""" }
    }

    private fun engine(status: String, calls: Calls = Calls()) =
        FipsControlEngine(
            { status },
            { cmd, params, _ -> calls.made += cmd to params; calls.answer(cmd) },
            { npub, address, _ -> calls.made += "connectLocal" to "$npub $address"; calls.answer("connectLocal") },
        )

    @Test fun npubOnlyWhileRunning() {
        assertEquals(me, engine("""{"running":true,"npub":"$me"}""").meshNpub())
        assertNull(engine("""{"running":false,"npub":"$me"}""").meshNpub())
        assertNull(engine("""{"running":false,"busy":true}""").meshNpub())
        assertNull(engine("""{"running":true,"npub":"npub1short"}""").meshNpub())
        assertNull(engine("not json").meshNpub())
    }

    @Test fun busyKeepsTheLastAnswerSoLanesStayUp() {
        var status = """{"running":true,"npub":"$me"}"""
        val e = FipsControlEngine({ status }, { _, _, _ -> "{}" }, { _, _, _ -> "{}" })
        assertEquals(me, e.meshNpub())
        status = """{"running":false,"busy":true}"""
        assertEquals("a held node lock is not a stop", me, e.meshNpub())
        status = """{"running":false}"""
        assertNull(e.meshNpub())
        status = """{"running":false,"busy":true}"""
        assertNull("busy after a real stop stays stopped", e.meshNpub())
    }

    @Test fun udpPortIsTheUdpRow() {
        val c = Calls().apply {
            answer = { """{"ok":true,"data":{"transports":[{"type":"tcp","local_addr":"0.0.0.0:9"},{"type":"udp","local_addr":"0.0.0.0:51234"}]}}""" }
        }
        assertEquals(51234, engine("{}", c).udpPort())
        assertEquals("show_transports", c.made.single().first)
        c.answer = { """{"ok":true,"data":{"transports":[{"type":"udp","local_addr":"0.0.0.0:0"}]}}""" }
        assertEquals(0, engine("{}", c).udpPort())
        c.answer = { """{"ok":false,"error":"not running"}""" }
        assertEquals(0, engine("{}", c).udpPort())
    }

    @Test fun linkedNpubsFromShowPeers() {
        val c = Calls().apply { answer = { """{"ok":true,"data":{"peers":[{"npub":"$peer","display_name":"x"},{"other":1}]}}""" } }
        assertEquals(setOf(peer), engine("{}", c).linkedNpubs())
        c.answer = { """{"ok":false,"error":"x"}""" }
        assertTrue(engine("{}", c).linkedNpubs().isEmpty())
    }

    @Test fun connectSendsOnlyANearbyAddress() {
        val c = Calls()
        val e = engine("{}", c)
        assertTrue(e.connectLocal(peer, "192.168.49.1:4242"))
        val (cmd, params) = c.made.single()
        assertEquals("connectLocal", cmd)
        assertEquals("$peer 192.168.49.1:4242", params)
        // Refused before the node is asked.
        for (bad in listOf("8.8.8.8:4242", "127.0.0.1:4242", "100.64.0.1:4242", "[fe80::1]:4242", "relay.example:4242", "192.168.49.1:0", "192.168.49.1")) {
            assertFalse(bad, e.connectLocal(peer, bad))
        }
        assertFalse(e.connectLocal("npub1nope", "192.168.49.1:4242"))
        assertEquals(1, c.made.size)
        c.answer = { """{"ok":false,"error":"no route"}""" }
        assertFalse(e.connectLocal(peer, "10.0.0.7:4242"))
    }

    @Test fun nearbyAddressRule() {
        for (ok in listOf("192.168.49.1:4242", "192.168.43.12:9", "10.0.0.7:4242", "172.20.10.1:4242", "172.31.255.1:1", "169.254.3.4:4242")) {
            assertTrue(ok, NearbyAddress.isNearby(ok))
        }
        for (bad in listOf(
            "8.8.8.8:4242", "172.32.0.1:4242", "100.64.0.1:4242", "127.0.0.1:4242", "0.0.0.0:4242", "192.168.49.1:0",
            "192.168.49.1:70000", "192.168.49.1", "[fe80::1%wlan0]:4242", "[fd00::1]:4242", "relay.example:4242",
            "192.168.049.1:4242x", "1.2.3:4242", "", ":4242",
        )) {
            assertFalse(bad, NearbyAddress.isNearby(bad))
        }
    }

    @Test fun statusLine() {
        assertEquals("Turns on with FIPS", nearbyLine(false, NearbySnapshot(NearbyState.LOOKING)))
        assertEquals("Looking for nearby phones", nearbyLine(true, NearbySnapshot(NearbyState.LOOKING, lanes = listOf(NearbyLaneKind.LOCAL_WIFI))))
        val two = listOf(NearbyPeer(peer, NearbyLaneKind.WIFI_DIRECT, true), NearbyPeer(me, NearbyLaneKind.LOCAL_WIFI, false))
        assertEquals("1 of 2 nearby phones linked", nearbyLine(true, NearbySnapshot(NearbyState.LOOKING, two, listOf(NearbyLaneKind.LOCAL_WIFI))))
        assertEquals("Nearby devices can see this device is here.", NEARBY_WARNING)
    }

    @Test fun peersOnePerNpubBestLane() {
        val seen = listOf(
            NearbySighting(NearbyLaneKind.LOCAL_WIFI, peer, "10.0.0.2:1"),
            NearbySighting(NearbyLaneKind.WIFI_DIRECT, peer, null),
        )
        assertEquals(listOf(NearbyPeer(peer, NearbyLaneKind.WIFI_DIRECT, true)), NearbyRunner.peersOf(seen, setOf(peer)))
    }
}
