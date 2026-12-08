package com.havenapp.fipsnode.node

/**
 * What the VPN interface looks like, kept apart from the Android Builder so
 * the rules can be unit tested.
 *
 * - The phone's own mesh address, as a /128.
 * - One route: the mesh range fd00::/8. Everything else stays on the
 *   normal network.
 * - IPv4 is allowed to bypass. A VPN that configures only IPv6 otherwise
 *   blocks IPv4 for every app (A1, seen on the emulator).
 * - This app is left out, so the node's own UDP uses the real network
 *   without protect() on each socket.
 * - MTU 1280, IPv6's minimum: what the node promises to carry.
 */
data class TunnelPlan(
    val address: String,
    val addressPrefix: Int = 128,
    val routes: List<Pair<String, Int>> = listOf(MESH_RANGE),
    val mtu: Int = MTU,
    val ipv4Bypasses: Boolean = true,
    val excludeSelf: Boolean = true,
    val session: String = "FIPS Node",
) {
    init {
        require(address.lowercase().startsWith("fd")) { "the node address must be in the mesh range fd00::/8" }
        require(routes.isNotEmpty() && routes.all { it.first.lowercase().startsWith("fd") && it.second >= 8 }) {
            "the VPN routes only inside fd00::/8"
        }
        require(mtu >= MTU) { "IPv6 needs an MTU of at least $MTU" }
    }

    companion object {
        val MESH_RANGE = "fd00::" to 8
        const val MTU = 1280
    }
}
