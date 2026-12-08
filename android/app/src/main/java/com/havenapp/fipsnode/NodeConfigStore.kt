package com.havenapp.fipsnode

import java.io.File

/**
 * The node YAML (Advanced). Until the user saves one, [DEFAULT_YAML] is used:
 * one UDP transport, which a node cannot start without ("no operational
 * transports"). fipsnode fills in the rendezvous relays (relay.primal.net +
 * relay.btcforplebs.com) when the YAML names none. Saved changes apply at
 * the next start.
 */
class NodeConfigStore(private val dir: File) {
    private val file get() = File(dir, "node.yaml")

    fun load(): String = file.takeIf { it.exists() }?.readText() ?: DEFAULT_YAML

    companion object {
        /** UDP on FIPS's usual port; Nostr rendezvous on, so peers can find it. */
        const val DEFAULT_YAML = """node:
  rendezvous:
    nostr:
      enabled: true
      advertise: true
transports:
  udp:
    bind_addr: "0.0.0.0:2121"
    advertise_on_nostr: true
"""
    }

    /** Saves only a config that [validate] accepts; returns its message otherwise. */
    fun save(yaml: String, validate: (String) -> String?): String? {
        validate(yaml)?.let { return it }
        file.writeText(yaml)
        return null
    }
}
