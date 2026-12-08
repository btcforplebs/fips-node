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

    private fun wipe(f: File) {
        runCatching { f.writeBytes(ByteArray(f.length().toInt())) }
        f.delete()
        f.parentFile?.takeIf { it.list()?.isEmpty() == true }?.delete()
    }
}
