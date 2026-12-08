package com.havenapp.fipsnode.config

/** The node's config: the starter YAML and the rules a saved one must keep. */
object NodeConfig {
    /** The only starter relays. Never damus or nos.lol. */
    val STARTER_RELAYS = listOf("wss://relay.primal.net", "wss://relay.btcforplebs.com")

    /** Relay hosts a config may not name. */
    val BANNED_RELAY_HOSTS = listOf("damus.io", "nos.lol")

    /**
     * What a new node runs. Leaf only, UDP on a random port (never an open
     * fixed port on a phone), and Nostr rendezvous on the starter relays as
     * `policy: configured_only` with nothing advertised: the phone never posts
     * its address on public relays (Logen: his home IP is never published),
     * so it starts with no peers and the user adds one under Advanced. A
     * configured peer marked `via_nostr` is still reached through the relays,
     * by encrypted messages to that peer only. LAN addresses are not shared
     * (`share_local_candidates: false`). The node key is never in here; it goes beside the config.
     */
    val STARTER_YAML: String = """
        |node:
        |  leaf_only: true
        |  bloom:
        |    max_inbound_fpr: 0.30
        |  rendezvous:
        |    nostr:
        |      enabled: true
        |      advertise: false
        |      policy: configured_only
        |      share_local_candidates: false
        |      advert_relays: [${STARTER_RELAYS.joinToString(", ") { "\"$it\"" }}]
        |      dm_relays: [${STARTER_RELAYS.joinToString(", ") { "\"$it\"" }}]
        |dns:
        |  enabled: false
        |transports:
        |  udp:
        |    bind_addr: "0.0.0.0:0"
        |    advertise_on_nostr: false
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
        // The engine check (Rust rules) is the real gate, on the parsed YAML;
        // this catches the plain spellings before a round trip.
        ADVERTISES.firstOrNull { it.containsMatchIn(lower) }?.let {
            return "This app never posts the phone's address on relays. Use policy: configured_only, advertise: false, and add peers under Advanced."
        }
        return null
    }

    /** Settings that would post this phone's address on relays. */
    private val ADVERTISES = listOf(
        Regex("""(?m)^\s*policy:\s*["']?open\b"""),
        Regex("""(?m)^\s*(advertise|advertise_on_nostr|public):\s*["']?(true|yes|on)\b"""),
        Regex("""(?m)^\s*external_addr:"""),
    )
}
