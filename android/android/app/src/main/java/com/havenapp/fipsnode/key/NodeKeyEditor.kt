package com.havenapp.fipsnode.key

/**
 * What the node key screen does, apart from the screen so it can be tested.
 * Replacing the saved key always takes two steps: ask, then [confirmReplace].
 */
class NodeKeyEditor(private val store: NodeKeyStore, private val onChange: () -> Unit = {}) {
    /** A key change waiting for the user's "Replace". */
    var pending: NodeKey? = null
        private set

    /**
     * True while [pending] would write over a key that can never be read again
     * (its Keystore key is gone), so the confirm says that instead.
     */
    var replacingLostKey = false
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
        replacingLostKey = false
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
        replacingLostKey = false
    }

    private fun propose(key: NodeKey) {
        // A failed read is not "no key": do not write over what may be there.
        // The one exception: the Keystore key that wrapped it is gone, so that
        // key can never be read again. Then a confirmed replace is the only way
        // out short of clearing the app's data (Tron, b81e7e2).
        val saved = try {
            store.load()
        } catch (e: NodeKeyStoreException) {
            if (!e.keyGone) {
                message = e.message
                return
            }
            replacingLostKey = true
            message = null
            pending = key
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
