package com.havenapp.fipsnode

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull

/** What the switch screen shows. Parsed from fipsnode's status JSON. */
data class NodeStatus(
    val running: Boolean,
    val busy: Boolean = false,
    val npub: String? = null,
    val address: String? = null,
    val uptimeS: Long = 0,
    val packetsToMesh: Long = 0,
    val packetsFromMesh: Long = 0,
    val peers: Int? = null,
    /** From the engine's own show_status (is_leaf_only), null if unknown. */
    val helpsRoute: Boolean? = null,
) {
    companion object {
        val STOPPED = NodeStatus(running = false)

        fun parse(statusJson: String, showPeersJson: String? = null, showStatusJson: String? = null): NodeStatus {
            val o = runCatching { Json.parseToJsonElement(statusJson).jsonObject }.getOrNull() ?: return STOPPED
            fun str(k: String) = o[k]?.jsonPrimitive?.contentOrNull
            fun num(k: String) = o[k]?.jsonPrimitive?.longOrNull ?: 0
            return NodeStatus(
                running = o["running"]?.jsonPrimitive?.booleanOrNull ?: false,
                busy = o["busy"]?.jsonPrimitive?.booleanOrNull ?: false,
                npub = str("npub"),
                address = str("address"),
                uptimeS = num("uptime_s"),
                packetsToMesh = num("packets_to_mesh"),
                packetsFromMesh = num("packets_from_mesh"),
                peers = showPeersJson?.let(::peerCount),
                helpsRoute = showStatusJson?.let(::leafOnly)?.not(),
            )
        }

        /** Peers in a control("show_peers") answer, or null if it failed. */
        fun peerCount(controlJson: String): Int? {
            val o = runCatching { Json.parseToJsonElement(controlJson).jsonObject }.getOrNull() ?: return null
            if (o["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
            val data = o["data"] as? JsonObject ?: return null
            return (data["peers"] as? JsonArray)?.size
        }

        /** is_leaf_only in a control("show_status") answer, or null if it failed. */
        fun leafOnly(controlJson: String): Boolean? {
            val o = runCatching { Json.parseToJsonElement(controlJson).jsonObject }.getOrNull() ?: return null
            if (o["ok"]?.jsonPrimitive?.booleanOrNull != true) return null
            return (o["data"] as? JsonObject)?.get("is_leaf_only")?.jsonPrimitive?.booleanOrNull
        }

        /** "npub1abcd…wxyz" for a narrow screen. */
        fun short(npub: String): String = if (npub.length <= 20) npub else npub.take(10) + "…" + npub.takeLast(6)
    }
}
