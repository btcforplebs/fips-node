package com.havenapp.fipsnode.key

/**
 * Encrypts the node key for storage. The real one ([KeystoreWrapper]) uses a
 * key that never leaves Android Keystore; tests use a stand-in.
 */
interface KeyWrapper {
    fun wrap(plain: ByteArray): ByteArray

    /** Throws when the data was not wrapped by this device's key, or was changed. */
    fun unwrap(wrapped: ByteArray): ByteArray
}
