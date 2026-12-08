package com.havenapp.fipsnode.key

import java.security.SecureRandom

/** Why a pasted text is not a node key. The messages are for the user. */
class NodeKeyException(val reason: Reason) : Exception(reason.message) {
    enum class Reason(val message: String) {
        EMPTY("Nothing to import."),
        PUBLIC_KEY("That is a public key (npub). A node key starts with nsec1."),
        NOT_NSEC("That is not a node key. A node key starts with nsec1."),
        MISTYPED("That key has a typo or is cut off. Copy it again."),
        WRONG_LENGTH("That key is the wrong length. Copy it again."),
        NOT_A_VALID_KEY("That key cannot be used."),
    }
}

/**
 * The node's own mesh key: 32 secret bytes, written as `nsec1…`.
 *
 * This is the FIPS node key. It is never a Nostr account key, and nothing
 * here asks for one.
 */
class NodeKey private constructor(private val secret: ByteArray) {
    /** The key as `nsec1…`: the form shown on export and handed to the node. */
    val nsec: String get() = Bech32.encode("nsec", secret)

    override fun equals(other: Any?) = other is NodeKey && secret.contentEquals(other.secret)
    override fun hashCode() = secret.contentHashCode()

    /** Keeps the secret out of logs. */
    override fun toString() = "NodeKey(hidden)"

    companion object {
        // A secp256k1 secret key is a number from 1 to n-1.
        private val ORDER = intArrayOf(
            0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFE,
            0xBA, 0xAE, 0xDC, 0xE6, 0xAF, 0x48, 0xA0, 0x3B, 0xBF, 0xD2, 0x5E, 0x8C, 0xD0, 0x36, 0x41, 0x41,
        )

        /** A new random node key. [random] returns 32 bytes; it is asked again until they are a valid key. */
        fun generate(random: () -> ByteArray = { ByteArray(32).also { SecureRandom().nextBytes(it) } }): NodeKey {
            while (true) {
                try {
                    return fromSecret(random())
                } catch (_: NodeKeyException) {
                }
            }
        }

        fun fromSecret(secret: ByteArray): NodeKey {
            if (secret.size != 32) throw NodeKeyException(NodeKeyException.Reason.WRONG_LENGTH)
            if (!isValidScalar(secret)) throw NodeKeyException(NodeKeyException.Reason.NOT_A_VALID_KEY)
            return NodeKey(secret.copyOf())
        }

        /**
         * Reads a pasted `nsec1…`. Spaces, line breaks and a leading `nostr:`
         * are ignored. Anything else is refused with a reason.
         */
        fun fromNsec(text: String): NodeKey {
            var s = text.trim()
            if (s.lowercase().startsWith("nostr:")) s = s.substring(6)
            if (s.isEmpty()) throw NodeKeyException(NodeKeyException.Reason.EMPTY)
            val lower = s.lowercase()
            if (lower.startsWith("npub1")) throw NodeKeyException(NodeKeyException.Reason.PUBLIC_KEY)
            if (!lower.startsWith("nsec1")) throw NodeKeyException(NodeKeyException.Reason.NOT_NSEC)
            val (hrp, data) = try {
                Bech32.decode(s)
            } catch (_: Bech32.Failure) {
                throw NodeKeyException(NodeKeyException.Reason.MISTYPED)
            }
            if (hrp != "nsec") throw NodeKeyException(NodeKeyException.Reason.NOT_NSEC)
            return fromSecret(data)
        }

        private fun isValidScalar(bytes: ByteArray): Boolean {
            if (bytes.all { it.toInt() == 0 }) return false
            for (i in bytes.indices) {
                val b = bytes[i].toInt() and 0xff
                if (b < ORDER[i]) return true
                if (b > ORDER[i]) return false
            }
            return false // equal to n
        }
    }
}
