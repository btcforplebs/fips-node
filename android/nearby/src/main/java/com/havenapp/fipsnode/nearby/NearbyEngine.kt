package com.havenapp.fipsnode.nearby

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * What the nearby lanes need from the node. The app gives one of these to [NearbyRunner]; nothing else in this module
 * touches the node.
 */
interface NearbyEngine {
    /** The node's mesh npub while it runs, else null. The mesh key only, never a Nostr account key. */
    fun meshNpub(): String?

    /** The port the node's UDP transport is bound to (the one the lanes advertise), or 0 while unknown. */
    fun udpPort(): Int

    /** Npubs the node has a direct link to now. */
    fun linkedNpubs(): Set<String>

    /**
     * Dial [npub] at [address], a nearby phone's `ip:port` on the local link. True if the node took it. Blocks up to
     * 10 s: never on the main thread.
     */
    fun connectLocal(npub: String, address: String): Boolean
}

/**
 * [NearbyEngine] over fipsnode's JNI calls, so the hook is three function references:
 * `FipsControlEngine(FipsNative::statusJson, FipsNative::control, FipsNative::connectLocal)`.
 *
 * - [statusJson]: fipsnode's status JSON (`running`, `npub`).
 * - [control]: `control(command, paramsJson, timeoutMs)`, answering `{"ok":true,"data":…}` or `{"ok":false,…}`.
 *   Uses `show_transports` and `show_peers`.
 * - [connect]: `connectLocal(npub, address, timeoutMs)`, same answer shape. Rust refuses any address but a private or
 *   link-local IPv4 again, so a nearby dial never reaches the plain `connect`.
 *
 * [connectLocal] refuses any address that can leave the local link ([NearbyAddress.isNearby]) before Rust sees it.
 */
class FipsControlEngine(
    private val statusJson: () -> String,
    private val control: (String, String?, Long) -> String,
    private val connect: (String, String, Long) -> String,
) : NearbyEngine {

    /** The npub from the last answer that was not "busy". */
    @Volatile private var lastNpub: String? = null

    /**
     * `{"running":false,"busy":true}` means another call holds the node lock right now (Home's polling, a nearby
     * dial), not that the node stopped: keep the last answer, so a busy tick never tears the lanes down (Tron, b81e7e2).
     */
    override fun meshNpub(): String? {
        val o = obj(statusJson()) ?: return null.also { lastNpub = null }
        if ((o["busy"] as? JsonPrimitive)?.booleanOrNull == true) return lastNpub
        val npub = if ((o["running"] as? JsonPrimitive)?.booleanOrNull != true) null
            else (o["npub"] as? JsonPrimitive)?.contentOrNull?.takeIf { NearbyAdvert.isNpub(it) }
        lastNpub = npub
        return npub
    }

    override fun udpPort(): Int = data(control("show_transports", null, 1_000))?.let(::udpPortIn) ?: 0

    override fun linkedNpubs(): Set<String> = data(control("show_peers", null, 1_000))?.let(::peerNpubsIn) ?: emptySet()

    override fun connectLocal(npub: String, address: String): Boolean {
        if (!NearbyAdvert.isNpub(npub) || !NearbyAddress.isNearby(address)) return false
        return data(connect(npub, address, 10_000)) != null
    }

    companion object {
        private fun obj(s: String): JsonObject? = runCatching { Json.parseToJsonElement(s).jsonObject }.getOrNull()

        /** The `data` of an ok control answer, or null. A successful answer with no data is an empty object. */
        internal fun data(answer: String): JsonObject? {
            val o = obj(answer) ?: return null
            if ((o["ok"] as? JsonPrimitive)?.booleanOrNull != true) return null
            return o["data"] as? JsonObject ?: JsonObject(emptyMap())
        }

        /** The first UDP transport's bound port in `show_transports` data, or 0. */
        internal fun udpPortIn(data: JsonObject): Int {
            val list = data["transports"] as? JsonArray ?: return 0
            for (t in list) {
                val o = t as? JsonObject ?: continue
                if (o["type"]?.jsonPrimitive?.contentOrNull != "udp") continue
                val port = o["local_addr"]?.jsonPrimitive?.contentOrNull?.substringAfterLast(':')?.toIntOrNull() ?: continue
                if (port in 1..65535) return port
            }
            return 0
        }

        /** The npubs in `show_peers` data. */
        internal fun peerNpubsIn(data: JsonObject): Set<String> =
            (data["peers"] as? JsonArray).orEmpty().mapNotNull { p ->
                ((p as? JsonObject)?.get("npub") as? JsonPrimitive)?.contentOrNull
            }.toSet()
    }
}

/** Which addresses a nearby dial may use. Pure. */
object NearbyAddress {
    /**
     * `a.b.c.d:port`: a private (10/8, 172.16/12, 192.168/16) or link-local (169.254/16) IPv4 with a port. Wi-Fi Direct
     * is 192.168.49/24, Android hotspots 192.168.43/24 or other private ranges, iPhone hotspots 172.20.10/28. Never a
     * public, loopback, carrier-grade NAT or IPv6 address, and never a host name. The same rule as Nostr Vault's
     * `connect_local` in Rust.
     */
    fun isNearby(address: String): Boolean {
        val ip = address.substringBeforeLast(':', "")
        val port = address.substringAfterLast(':', "").toIntOrNull() ?: return false
        if (port !in 1..65535 || ip.isEmpty()) return false
        val parts = ip.split('.')
        if (parts.size != 4 || parts.any { it.isEmpty() || it.length > 3 || !it.all(Char::isDigit) }) return false
        return NsdRules.isNearbyV4(ip)
    }
}
