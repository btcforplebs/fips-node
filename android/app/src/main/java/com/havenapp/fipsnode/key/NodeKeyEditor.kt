package com.havenapp.fipsnode.key

/**
 * What the node key screen does, apart from the screen so it can be tested.
 * Replacing the saved key always takes two steps: ask, then [confirmReplace].
 */
class NodeKeyEditor(private val store: NodeKeyStore, private val onChange: () -> Unit = {}) {
    /** A key change waiting for the user's "Replace". */
    var pending: NodeKey? = null
        private set

    /** The last thing to tell the user, or null. */
    var message: String? = null
        private set

    /** The saved key; the first one is made silently. Null (with a [message]) when it cannot be read. */
    fun current(): NodeKey? = try {
        store.loadOrGenerate()
    } catch (e: NodeKeyStoreException) {
        message = e.message
        null
    }

    /** Proposes a new random key. */
    fun generate() = propose(NodeKey.generate())

    /** Proposes a pasted `nsec1…`. */
    fun import(text: String) {
        val key = try {
            NodeKey.fromNsec(text)
        } catch (e: NodeKeyException) {
            message = e.message
            return
        }
        propose(key)
    }

    fun confirmReplace() {
        val key = pending ?: return
        pending = null
        try {
            store.save(key)
            message = null
            onChange()
        } catch (e: NodeKeyStoreException) {
            message = e.message
        }
    }

    fun cancelReplace() {
        pending = null
    }

    private fun propose(key: NodeKey) {
        // A failed read is not "no key": do not write over what may be there.
        val saved = try {
            store.load()
        } catch (e: NodeKeyStoreException) {
            message = e.message
            return
        }
        if (key == saved) {
            message = "That is already this node's key."
            return
        }
        message = null
        pending = key
    }
}
