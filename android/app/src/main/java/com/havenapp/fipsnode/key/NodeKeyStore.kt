package com.havenapp.fipsnode.key

import java.io.File
import java.io.IOException

/**
 * The saved node key could not be read. Nothing was changed. [keyGone]: the
 * Keystore key that wrapped it is gone, so it can never be read again.
 */
class NodeKeyStoreException(message: String, cause: Throwable? = null, val keyGone: Boolean = false) : Exception(message, cause)

/**
 * Keeps the node key in [file], encrypted by [wrapper]. The file belongs in
 * the app's no-backup storage.
 *
 * A read that fails is never treated as "no key": [load] throws, and
 * [loadOrGenerate] does not write. Otherwise a bad read would give the node
 * a new key and lose its pairings.
 */
class NodeKeyStore(private val file: File, private val wrapper: KeyWrapper) {
    /** The saved node key, or null when none was ever saved. */
    @Synchronized
    fun load(): NodeKey? {
        if (!file.exists()) return null
        val nsec = try {
            String(wrapper.unwrap(file.readBytes()), Charsets.UTF_8)
        } catch (e: WrapKeyGoneException) {
            throw NodeKeyStoreException(KEY_GONE, e, keyGone = true)
        } catch (e: Exception) {
            throw NodeKeyStoreException("The saved node key cannot be read.", e)
        }
        return try {
            NodeKey.fromNsec(nsec)
        } catch (e: NodeKeyException) {
            throw NodeKeyStoreException("The saved node key cannot be read.", e)
        }
    }

    /** Saves [key], replacing any saved key. The old file stays until the new one is whole. */
    @Synchronized
    fun save(key: NodeKey) {
        try {
            val wrapped = wrapper.wrap(key.nsec.toByteArray(Charsets.UTF_8))
            val tmp = File(file.parentFile, file.name + ".tmp")
            tmp.writeBytes(wrapped)
            if (!tmp.renameTo(file)) throw IOException("could not replace ${file.name}")
        } catch (e: Exception) {
            throw NodeKeyStoreException("The node key could not be saved.", e)
        }
    }

    /**
     * The saved key; a new one is made and saved only when none exists. This
     * is the whole of set-up: it runs silently the first time the node is
     * turned on.
     */
    @Synchronized
    fun loadOrGenerate(): NodeKey {
        load()?.let { return it }
        return NodeKey.generate().also { save(it) }
    }

    companion object {
        const val KEY_GONE = "Android reset the lock on this node's key, so the old node key cannot be read again. Make a new node key under Advanced, Node key."
    }
}
