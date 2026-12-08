package com.havenapp.fipsnode.config

/** The node's config: the starter YAML and the rules a saved one must keep. */
object NodeConfig {
    /** The only starter relays. Never damus or nos.lol. */
    val STARTER_RELAYS = listOf("wss://relay.primal.net", "wss://relay.btcforplebs.com")

    /** Relay hosts a config may not name. */
    val BANNED_RELAY_HOSTS = listOf("damus.io", "nos.lol")

    /**
     * What a new node runs. Leaf only, UDP on a random port (never an open
     * fixed port on a phone), Nostr rendezvous on the starter relays, and
     * `policy: open`: the node finds other FIPS nodes advertising on those
     * relays by itself, so it has peers with zero setup and no seed address
     * baked in. LAN addresses are not shared (`share_local_candidates:
     * false`): with `policy: open` they would go to any advertiser. The node key is never in here; it goes beside the config.
     */
    val STARTER_YAML: String = """
        |node:
        |  leaf_only: true
        |  bloom:
        |    max_inbound_fpr: 0.30
        |  rendezvous:
        |    nostr:
        |      enabled: true
        |      advertise: true
        |      policy: open
        |      share_local_candidates: false
        |      advert_relays: [${STARTER_RELAYS.joinToString(", ") { "\"$it\"" }}]
        |      dm_relays: [${STARTER_RELAYS.joinToString(", ") { "\"$it\"" }}]
        |dns:
        |  enabled: false
        |transports:
        |  udp:
        |    bind_addr: "0.0.0.0:0"
        |    advertise_on_nostr: true
        |    public: false
        |peers: []
        |""".trimMargin()

    /**
     * Why [yaml] may not be saved, or null. These are the checks that need no
     * engine; the engine's own check (`Native.validateConfig`) runs after.
     */
    fun problem(yaml: String): String? {
        val lower = yaml.lowercase()
        BANNED_RELAY_HOSTS.firstOrNull { lower.contains(it) }?.let {
            return "This app does not use $it. Remove it from the config."
        }
        if (Regex("nsec1[a-z0-9]{20,}").containsMatchIn(lower)) {
            return "A key does not belong in the config. The node key is set under Advanced, Node key."
        }
        return null
    }
}
