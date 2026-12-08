package com.havenapp.fipsnode

/**
 * The node, in Rust (libfipsnode_jni: fipsnode on upstream FIPS). One node
 * per process. The mesh key is the node's own key, never a Nostr account key.
 */
object FipsNative {
    init {
        System.loadLibrary("fipsnode_jni")
    }

    /** A fresh mesh key (nsec1…). */
    @JvmStatic external fun generateNsec(): String?

    /** npub for a key, or null if it is not a valid nsec. */
    @JvmStatic external fun npub(nsec: String): String?

    /** The node's fd… mesh address for a key: the VPN's own address. */
    @JvmStatic external fun address(nsec: String): String?

    /** Null if [yaml] would start, else a message for the user. */
    @JvmStatic external fun validateConfig(yaml: String): String?

    /**
     * Start on a detached VpnService TUN fd (Rust closes it). Null on success,
     * else the error. Blocks until the node is up: not on the main thread.
     * [helpRoute] is the "Help route for others" switch: the only way the
     * node runs with leaf_only off.
     */
    @JvmStatic external fun start(nsec: String, yaml: String, tunFd: Int, helpRoute: Boolean): String?

    /** Stop and close the TUN fd. Idempotent. */
    @JvmStatic external fun stop()

    /** Status JSON; see [NodeStatus.parse]. Never blocks. */
    @JvmStatic external fun statusJson(): String

    /** show_* or connect: {"ok":true,"data":…} or {"ok":false,"error":…}. */
    @JvmStatic external fun control(command: String, paramsJson: String?, timeoutMs: Long): String

    /**
     * Nearby: connect to [npub] at [address] ("a.b.c.d:port") only if Rust agrees it is a private or
     * link-local IPv4. Same answer shape as [control]. A public address gets {"ok":false}.
     */
    @JvmStatic external fun connectLocal(npub: String, address: String, timeoutMs: Long): String

    /** The default network changed. */
    @JvmStatic external fun networkChanged()
}
