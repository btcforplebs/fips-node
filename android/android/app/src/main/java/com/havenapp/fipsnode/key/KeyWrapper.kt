package com.havenapp.fipsnode.key

/**
 * Encrypts the node key for storage. The real one ([KeystoreWrapper]) uses a
 * key that never leaves Android Keystore; tests use a stand-in.
 */
interface KeyWrapper {
    fun wrap(plain: ByteArray): ByteArray

    /**
     * Throws when the data was not wrapped by this device's key, or was changed.
     * Throws [WrapKeyGoneException] when the wrapping key itself no longer exists.
     */
    fun unwrap(wrapped: ByteArray): ByteArray
}

/**
 * The wrapping key is gone (Android reset its Keystore, or the user cleared
 * credentials) while the wrapped file stayed. What it wrapped can never be
 * read again: unlike a damaged file, there is nothing left to protect.
 */
class WrapKeyGoneException : Exception("the Keystore key for the node key is gone")
