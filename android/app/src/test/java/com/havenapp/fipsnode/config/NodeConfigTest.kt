package com.havenapp.fipsnode.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class NodeConfigTest {
    @get:Rule
    val dir = TemporaryFolder()

    private fun store() = ConfigStore(File(dir.root, "node.yaml"))

    @Test
    fun starterRelaysArePrimalAndBtcforplebsOnly() {
        assertEquals(listOf("wss://relay.primal.net", "wss://relay.btcforplebs.com"), NodeConfig.STARTER_RELAYS)
        val relays = Regex("wss://[a-z0-9.\\-]+").findAll(NodeConfig.STARTER_YAML).map { it.value }.toSet()
        assertEquals(NodeConfig.STARTER_RELAYS.toSet(), relays)
        // Both lists are written out, so the engine never falls back to its own.
        assertTrue(NodeConfig.STARTER_YAML.contains("advert_relays: [\"wss://relay.primal.net\", \"wss://relay.btcforplebs.com\"]"))
        assertTrue(NodeConfig.STARTER_YAML.contains("dm_relays: [\"wss://relay.primal.net\", \"wss://relay.btcforplebs.com\"]"))
    }

    @Test
    fun starterConfigPassesItsOwnRules() {
        assertNull(NodeConfig.problem(NodeConfig.STARTER_YAML))
        assertFalse(NodeConfig.STARTER_YAML.contains("nsec"))
        assertFalse(NodeConfig.STARTER_YAML.contains("identity"))
        assertFalse(NodeConfig.STARTER_YAML.contains("\t"))
        assertTrue(NodeConfig.STARTER_YAML.startsWith("node:\n  leaf_only: true\n"))
        assertTrue(NodeConfig.STARTER_YAML.endsWith("peers: []\n"))
    }

    @Test
    fun starterDoesNotShareLocalAddresses() {
        // Tron's review: a phone should not publish its LAN addresses to public relays.
        assertTrue(NodeConfig.STARTER_YAML.contains("share_local_candidates: false"))
        assertFalse(NodeConfig.STARTER_YAML.contains("share_local_candidates: true"))
    }

    @Test
    fun starterIsLeafOnlyRandomPortAndFindsPeersByItself() {
        val y = NodeConfig.STARTER_YAML
        assertTrue(y.contains("  leaf_only: true\n"))
        assertTrue(y.contains("bind_addr: \"0.0.0.0:0\""))
        assertFalse(y.contains("2121"))
        assertTrue(y.contains("      enabled: true\n      advertise: true\n      policy: open\n"))
        // No peer address baked in: discovery is through the relays only.
        assertTrue(y.endsWith("peers: []\n"))
        assertFalse(Regex("\\d+\\.\\d+\\.\\d+\\.\\d+:[1-9]").containsMatchIn(y))
    }

    @Test
    fun bannedRelaysAreRefused() {
        for (relay in listOf("wss://relay.damus.io", "wss://nos.lol", "WSS://NOS.LOL/", "wss://Relay.Damus.io")) {
            val yaml = NodeConfig.STARTER_YAML.replace("wss://relay.primal.net", relay)
            assertNotNull(relay, NodeConfig.problem(yaml))
        }
    }

    @Test
    fun aKeyInTheConfigIsRefused() {
        val nsec = "nsec1vl029mgpspedva04g90vltkh6fvh240zqtv9k0t9af8935ke9laqsnlfe5"
        val problem = NodeConfig.problem(NodeConfig.STARTER_YAML + "  identity:\n    nsec: $nsec\n")
        assertTrue(problem!!.contains("node key", ignoreCase = true))
        assertNotNull(NodeConfig.problem("x: ${nsec.uppercase()}"))
    }

    @Test
    fun untilSavedTheConfigIsTheStarter() {
        assertEquals(NodeConfig.STARTER_YAML, store().load())
        assertFalse(store().isCustom())
    }

    @Test
    fun saveKeepsWhatPassesAndRefusesTheRest() {
        val mine = NodeConfig.STARTER_YAML.replace("leaf_only: true", "leaf_only: false")
        assertNull(store().save(mine) { null })
        assertEquals(mine, store().load())
        assertTrue(store().isCustom())

        // Our rules run before the engine's, and a refusal changes nothing.
        var engineAsked = false
        val banned = mine.replace("wss://relay.primal.net", "wss://nos.lol")
        assertNotNull(store().save(banned) { engineAsked = true; null })
        assertFalse(engineAsked)
        assertEquals(mine, store().load())

        assertEquals("bad yaml", store().save("node: [unclosed") { "bad yaml" })
        assertEquals(mine, store().load())

        store().reset()
        assertEquals(NodeConfig.STARTER_YAML, store().load())
    }
}
