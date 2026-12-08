package com.havenapp.fipsnode.key

import java.io.File

/**
 * The first build (A1) kept the node key as plain text in
 * `filesDir/mesh/nsec`. This moves it into [NodeKeyStore] (Keystore-wrapped,
 * no-backup storage) once, so a node that already ran keeps its npub.
 *
 * The plain file is wiped only after the wrapped copy reads back as the same
 * key. A damaged plain file, or one that disagrees with a wrapped key already
 * saved, is left exactly where it is and reported: neither is a reason to
 * lose a key.
 */
object LegacyKeyMigration {
    enum class Result { NOTHING_TO_DO, MOVED, ALREADY_MOVED, KEPT_BOTH }

    fun run(legacy: File, store: NodeKeyStore): Result {
        // A1 wrote through mesh/nsec.tmp; a leftover one is a plain copy too.
        tmpOf(legacy).takeIf { it.exists() }?.let(::wipe)
        if (!legacy.exists()) return Result.NOTHING_TO_DO
        val old = try {
            NodeKey.fromNsec(legacy.readText())
        } catch (e: NodeKeyException) {
            throw NodeKeyStoreException("The old node key file is damaged; it was left in place.", e)
        }
        val saved = store.load()
        val result = when {
            saved == null -> {
                store.save(old)
                if (store.load() != old) throw NodeKeyStoreException("The moved node key did not read back; the old file was kept.")
                Result.MOVED
            }
            saved == old -> Result.ALREADY_MOVED
            else -> return Result.KEPT_BOTH
        }
        wipe(legacy)
        return result
    }

    /** The old key, when [run] returned [Result.KEPT_BOTH]; null otherwise. */
    fun oldKey(legacy: File): NodeKey? =
        if (legacy.exists()) runCatching { NodeKey.fromNsec(legacy.readText()) }.getOrNull() else null

    /** The user chose the old key (KEPT_BOTH): it replaces the saved one, then the plain file goes. */
    fun useOld(legacy: File, store: NodeKeyStore) {
        val old = oldKey(legacy) ?: throw NodeKeyStoreException("The old node key is gone or damaged.")
        store.save(old)
        if (store.load() != old) throw NodeKeyStoreException("The old node key did not read back; nothing was removed.")
        wipe(legacy)
    }

    /** The user chose the current key (KEPT_BOTH): the plain old file goes. */
    fun dropOld(legacy: File) {
        if (legacy.exists()) wipe(legacy)
    }

    private fun tmpOf(legacy: File) = File(legacy.parentFile, legacy.name + ".tmp")

    private fun wipe(f: File) {
        runCatching { f.writeBytes(ByteArray(f.length().toInt())) }
        f.delete()
        f.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
    }
}
