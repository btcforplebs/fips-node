package com.havenapp.fipsnode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/**
 * What Home shows, parsed from fipsnode's status JSON and the show_peers
 * answer. A number the engine has not given is null and is hidden on screen,
 * never shown as 0.
 */
data class NodeStatus(
    val running: Boolean,
    val busy: Boolean = false,
    val npub: String? = null,
    val address: String? = null,
    val uptimeS: Long = 0,
    val packetsToMesh: Long = 0,
    val packetsFromMesh: Long = 0,
    val bytesToMesh: Long? = null,
    val bytesFromMesh: Long? = null,
    /** Every peer the node knows; null when show_peers failed or was not asked. */
    val peers: Int? = null,
    /** Peers with a live link ("connected"); null with [peers]. */
    val linkedPeers: Int? = null,
    /** The lowest measured round trip to a linked peer, and who; null until measured. */
    val bestRttMs: Double? = null,
    val bestRttPeer: String? = null,
    /** From the engine's own show_status (is_leaf_only), null if unknown (A4). */
    val helpsRoute: Boolean? = null,
) {
    companion object {
        val STOPPED = NodeStatus(running = false)
        private val json = Json { ignoreUnknownKeys = true }

        fun parse(statusJson: String, showPeersJson: String? = null, showStatusJson: String? = null): NodeStatus {
            val o = runCatching { json.parseToJsonElement(statusJson).jsonObject }.getOrNull() ?: return STOPPED
            fun str(k: String) = o[k]?.jsonPrimitive?.contentOrNull
            fun num(k: String) = o[k]?.jsonPrimitive?.longOrNull
            val peerList = showPeersJson?.let(::peerList)
            val linked = peerList?.filter { it.str("connectivity") == "connected" }
            val best = linked
                ?.mapNotNull { p -> (p["mmp"] as? JsonObject)?.get("srtt_ms")?.jsonPrimitive?.doubleOrNull?.let { it to p } }
                ?.minByOrNull { it.first }
            return NodeStatus(
                running = o["running"]?.jsonPrimitive?.booleanOrNull ?: false,
                busy = o["busy"]?.jsonPrimitive?.booleanOrNull ?: false,
                npub = str("npub"),
                address = str("address"),
                uptimeS = num("uptime_s") ?: 0,
                packetsToMesh = num("packets_to_mesh") ?: 0,
                packetsFromMesh = num("packets_from_mesh") ?: 0,
                bytesToMesh = num("bytes_to_mesh"),
                bytesFromMesh = num("bytes_from_mesh"),
                peers = peerList?.size,
                linkedPeers = linked?.size,
                bestRttMs = best?.first,
                bestRttPeer = best?.second?.let { it.str("display_name") ?: it.str("npub")?.let(::short) ?: it.str("node_addr") },
                helpsRoute = showStatusJson?.let(::leafOnly)?.not(),
            )
        }

        /** Peers in a control("show_peers") answer, or null if it failed. */
        fun peerCount(controlJson: String): Int? = peerList(controlJson)?.size

        /** is_leaf_only in a control("show_status") answer, or null if it failed. */
        fun leafOnly(controlJson: String): Boolean? {
            val o = runCatching { json.parseToJsonElement(controlJson).jsonObject }.getOrNull() ?: return null
            if (o["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
            return (o["data"] as? JsonObject)?.get("is_leaf_only")?.jsonPrimitive?.booleanOrNull
        }

        private fun peerList(controlJson: String): List<JsonObject>? {
            val o = runCatching { json.parseToJsonElement(controlJson).jsonObject }.getOrNull() ?: return null
            if (o["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
            val data = o["data"] as? JsonObject ?: return null
            return (data["peers"] as? JsonArray)?.mapNotNull { it as? JsonObject }
        }

        private fun JsonObject.str(k: String) = this[k]?.jsonPrimitive?.contentOrNull

        /** "npub1abcd…wxyz" for a narrow screen. */
        fun short(npub: String): String = if (npub.length <= 20) npub else npub.take(10) + "…" + npub.takeLast(6)
    }
}
